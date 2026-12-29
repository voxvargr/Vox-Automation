"""Real local HTTP fixtures for runtime reports; never use the installed LM server."""
from __future__ import annotations

import asyncio
from datetime import datetime
import json
from pathlib import Path

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from vox_chat.common import ChatError, PREFIX
from vox_chat.lm import LMClient
from vox_chat.diagnostics import diagnostic
from vox_chat.server import STORE
from vox_chat.store import Store
from conftest import run_body, uid
from test_protocol import client_for, session, wait_status


async def ignore(_):
    pass


async def model_catalog(request):
    return web.json_response({"models": [{"key": "text-model", "type": "llm"}]})


async def test_request_rejection_reports_memory_problem_and_releases_only_own_lease(config):
    secret = "PRIVATE_PROMPT C:/private/token.txt bearer-secret"
    async def reject(request):
        return web.json_response({"error": {"message": "CUDA out of memory " + secret}}, status=500)
    app = web.Application();app.router.add_post("/v1/chat/completions", reject)
    app.router.add_get("/api/v1/models", model_catalog)
    server = TestServer(app);await server.start_server()
    lm = LMClient({**config, "lmstudio_url": str(server.make_url("/v1"))})
    client, helper, identity = await client_for(config, lm=lm)
    try:
        sid = await session(client);body = run_body(sid)
        await client.post(PREFIX + "/runs", json=body)
        value = await wait_status(client, body["id"], {"failed"})
        assert value["error"] == "lmstudio_request_failed"
        assert value["diagnostic"]["code"] == "model_out_of_memory"
        assert value["diagnostic"]["runtime_state"] == "rejected"
        assert value["diagnostic"]["model"] == body["model"]
        assert "PRIVATE" not in json.dumps(value) and "token.txt" not in json.dumps(value)
        assert not lm.inference_uncertain and not Path(config["coordination_lock"]).exists()
        # A different phone cannot retrieve either the run or its diagnostic.
        identity.peer = "other-phone"
        assert (await client.get(PREFIX + "/runs/" + body["id"])).status == 404
    finally:
        await client.close();await server.close()


async def test_stream_error_remains_uncertain_but_keeps_actionable_cause(config):
    async def error(request):
        return web.Response(text='data: {"error":{"message":"Failed to load model"}}\n\n',
                            content_type="text/event-stream")
    app=web.Application();app.router.add_post("/v1/chat/completions",error)
    app.router.add_get("/api/v1/models",model_catalog)
    server=TestServer(app);await server.start_server()
    lm=LMClient({**config,"lmstudio_url":str(server.make_url("/v1"))})
    client, helper, _ = await client_for(config,lm=lm)
    try:
        sid=await session(client);body=run_body(sid)
        await client.post(PREFIX+"/runs",json=body)
        value=await wait_status(client,body["id"],{"interrupted"})
        assert value["error"] == "cancellation_unconfirmed"
        assert value["diagnostic"]["code"] == "model_load_failed"
        assert value["diagnostic"]["runtime_state"] == "unconfirmed"
        assert Path(config["coordination_lock"]).exists()
        assert lm.inference_uncertain
    finally:
        await client.close();await server.close()


@pytest.mark.parametrize("bad", [True, -10, 0, 1.5, "1024", 2**53])
async def test_model_sizes_are_validated_and_local_size_survives_old_server(config,tmp_path,bad):
    index=Path(config["model_index_path"])
    index.write_text(json.dumps({"models":[{"domain":"llm","defaultIdentifier":"fixture",
        "sizeBytes":2_147_483_648,"entryPoint":{"absPath":str(tmp_path/"model.gguf")}}]}),encoding="utf-8")
    async def models(request):
        return web.json_response({"models":[{"key":"fixture","type":"llm","size_bytes":bad},
            {"key":"second","type":"llm","size_bytes":3_000_000_000},
            {"key":"unknown","type":"llm"}]})
    app=web.Application();app.router.add_get("/api/v1/models",models)
    server=TestServer(app);await server.start_server()
    try:
        lm=LMClient({**config,"lmstudio_url":str(server.make_url("/v1"))})
        values={m["id"]:m for m in await lm.models()}
        assert values["fixture"]["size_bytes"]==2_147_483_648
        assert values["second"]["size_bytes"]==3_000_000_000
        assert values["unknown"]["size_bytes"] is None
        assert "absPath" not in json.dumps(values)
        assert lm.model_paths["fixture"]==[str(tmp_path/"model.gguf")]
    finally:await server.close()


@pytest.mark.parametrize("load_seconds", [0, 1.1])
async def test_warning_is_published_while_loading_and_survives_completed_run(config,tmp_path,load_seconds):
    root=tmp_path/"logs";directory=root/datetime.now().strftime("%Y-%m");directory.mkdir(parents=True)
    log=directory/(datetime.now().strftime("%Y-%m-%d")+".1.log");log.write_text("",encoding="utf-8")
    model_path=str(tmp_path/"fixture.gguf")
    async def chat(request):
        with log.open("a",encoding="utf-8") as f:
            stamp=datetime.now().strftime("[%Y-%m-%d %H:%M:%S][DEBUG] ")
            f.write(stamp+"Received request: POST to /v1/chat/completions with body [Sensitive]\n")
            f.write(stamp+"srv load_model: loading model '"+model_path+"'\n")
            f.write(stamp+"W common_fit_params: failed to fit params to free device memory: n_gpu_layers already set by user to 18, abort\n")
        await asyncio.sleep(load_seconds)
        return web.Response(text='data: {"choices":[{"delta":{"content":"Answer"},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n',
                            content_type="text/event-stream")
    app=web.Application();app.router.add_post("/v1/chat/completions",chat)
    server=TestServer(app);await server.start_server()
    lm=LMClient({**config,"lmstudio_url":str(server.make_url("/v1")),"lmstudio_log_dir":str(root)})
    lm.model_paths["fixture"]=[model_path]
    reports=[]
    async def report(value):reports.append(value)
    lm.diagnostic_callback=report
    try:
        assert await lm.generate("fixture",[],ignore)=="Answer"
        assert reports[0]["code"]=="model_memory_fit_failed"
        assert reports[0]["runtime_state"]=="unconfirmed"
        assert reports[-1]["runtime_state"]=="completed"
        assert not lm.inference_uncertain
    finally:await server.close()


async def test_late_load_failure_adds_cause_without_unlocking_timed_out_runtime(config,tmp_path,monkeypatch):
    import aiohttp
    original_timeout=aiohttp.ClientTimeout
    def short_timeout(**options):
        if options.get("sock_read")==180:options["sock_read"]=0.05
        return original_timeout(**options)
    monkeypatch.setattr("vox_chat.lm.aiohttp.ClientTimeout",short_timeout)
    root=tmp_path/"logs";directory=root/datetime.now().strftime("%Y-%m");directory.mkdir(parents=True)
    log=directory/(datetime.now().strftime("%Y-%m-%d")+".1.log");log.touch()
    late_events=[]
    async def delayed_log():
        await asyncio.sleep(0.2)
        with log.open("a",encoding="utf-8") as f:
            f.write(datetime.now().strftime("[%Y-%m-%d %H:%M:%S][ERROR] ")+
                'Failed to load model "text-model". Error: Engine protocol startup was aborted.\n')
    async def stalled(request):
        # The LM server logs asynchronously after the client disconnects. Keep
        # that event independent of this fixture HTTP handler's cancellation.
        late_events.append(asyncio.create_task(delayed_log()))
        await asyncio.sleep(0.3)
        return web.Response(text="",content_type="text/event-stream")
    app=web.Application();app.router.add_post("/v1/chat/completions",stalled)
    app.router.add_get("/api/v1/models",model_catalog)
    server=TestServer(app);await server.start_server()
    lm=LMClient({**config,"lmstudio_url":str(server.make_url("/v1")),"lmstudio_log_dir":str(root)})
    client,helper,_=await client_for(config,lm=lm)
    try:
        sid=await session(client);body=run_body(sid)
        await client.post(PREFIX+"/runs",json=body)
        value=await wait_status(client,body["id"],{"interrupted"})
        assert value["diagnostic"]["code"]=="model_load_failed"
        assert value["diagnostic"]["runtime_state"]=="unconfirmed"
        assert value["error"]=="cancellation_unconfirmed" and lm.inference_uncertain
        assert Path(config["coordination_lock"]).exists()
    finally:
        await client.close();await server.close()
        await asyncio.gather(*late_events)


async def test_specific_request_error_is_not_hidden_by_later_log_warning(config):
    lm=LMClient(config)
    direct=diagnostic("model_out_of_memory","fixture",runtime_state="rejected")
    await lm._report(direct)
    await lm._report(diagnostic("model_memory_fit_failed","fixture",source="runtime_log"))
    assert lm.last_diagnostic==direct
    await lm._report(diagnostic("model_out_of_memory","fixture",source="runtime_log"))
    assert lm.last_diagnostic==direct
    lm.last_diagnostic=None
    warning=diagnostic("model_memory_fit_failed","fixture",source="runtime_log")
    await lm._report(warning)
    await lm._report(diagnostic("model_timeout","fixture"))
    assert lm.last_diagnostic==warning


def test_diagnostic_migration_preserves_raw_request_hash_and_history(config):
    root=Path(config["data_dir"]);store=Store(root);sid=uid();body=run_body(sid)
    store.create_session("phone",sid,"Chat");store.create_run("phone",body)
    original=store.db.execute("SELECT body,body_hash FROM runs").fetchone()
    store.db.execute("ALTER TABLE runs DROP COLUMN diagnostic");store.db.commit();store.close()
    store=Store(root)
    try:
        assert tuple(store.db.execute("SELECT body,body_hash FROM runs").fetchone())==tuple(original)
        assert "diagnostic" not in store.snapshot("phone",body["id"])
        value={"schema":1,"source":"lmstudio","code":"model_load_failed","model":body["model"],
            "message":"LM Studio could not load this model.","severity":"error","runtime_state":"rejected"}
        store.update("phone",body["id"],status="failed",diagnostic=value)
    finally:store.close()
    store=Store(root)
    try:assert store.snapshot("phone",body["id"])["diagnostic"]==value
    finally:store.close()
