"""Catalogue and immutable-history regression tests; fixture services only."""
import json
import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer
from vox_chat.lm import LMClient
from vox_chat.model_catalog import public_models
from vox_chat.common import PREFIX
from vox_chat.server import STORE
from test_protocol import FakeLM, client_for, session
from conftest import run_body

def test_public_catalog_excludes_internal_embedding_and_duplicate_contexts():
    ids = ["gpt-oss-20b", "gpt-oss-20b-96k", "gpt-oss-20b-64k", "gpt-oss-20b-128k",
           "qwen3-coder-30b-a3b-instruct", "qwen3-coder-30b-a3b-instruct-64k",
           "text-embedding-qwen3-embedding-0.6b", "email", "reasoning", "vision",
           "qwen3-4b-instruct-2507", "downloaded-uncensored"]
    result = public_models([{"id": name, "size_bytes": 42} for name in ids])
    assert [x["id"] for x in result] == ["gpt-oss-20b-64k", "downloaded-uncensored", "qwen3-coder-30b-a3b-instruct-64k"]
    assert all(x["size_bytes"] == 42 for x in result)
    assert public_models([{"id": "private", "user_visible": False}]) == []

async def test_managed_aliases_are_merged_and_keep_native_metadata(config):
    async def native(request):
        return web.json_response({"models": [{"key": "gpt-oss-20b", "type": "llm", "size_bytes": 1234}]})
    async def managed(request):
        return web.json_response({"data": [{"id": "gpt-oss-20b-64k", "context_length": 65536},
            {"id": "gpt-oss-20b-128k", "context_length": 131072}, {"id": "email"}]})
    app = web.Application(); app.router.add_get("/api/v1/models", native); app.router.add_get("/v1/models", managed)
    server = TestServer(app); await server.start_server()
    try:
        lm = LMClient({**config, "lmstudio_url": str(server.make_url("/v1"))})
        catalog = await lm.models(); values = {x["id"]: x for x in catalog}
        assert values["gpt-oss-20b-64k"]["context_tokens"] == 65536
        assert values["gpt-oss-20b-64k"]["size_bytes"] == 1234
        assert "gpt-oss-20b-128k" in values  # internal admission retains legacy IDs
        assert [x["id"] for x in public_models(catalog)] == ["gpt-oss-20b-64k"]
    finally:
        await server.close()

async def test_public_routes_and_legacy_history_do_not_rewrite_accepted_runs(config):
    class CatalogLM(FakeLM):
        async def models(self):
            return [{"id": name} for name in ("gpt-oss-20b", "gpt-oss-20b-64k", "email")]
    client, app, _ = await client_for(config, worker=False, lm=CatalogLM())
    try:
        sid = await session(client)
        body = run_body(sid, preset="research")
        assert (await client.post(PREFIX+"/runs", json=body)).status == 202
        db = app[STORE].db
        frozen = tuple(db.execute("SELECT body,body_hash,resolved_prompt FROM runs WHERE id=?", (body["id"],)).fetchone())
        info = await (await client.get(PREFIX+"/sessions")).json()
        assert info["sessions"][0]["preset"] == "general"
        assert tuple(db.execute("SELECT body,body_hash,resolved_prompt FROM runs WHERE id=?", (body["id"],)).fetchone()) == frozen
        assert (await client.post(PREFIX+"/runs", json=body)).status == 202
        assert [x["id"] for x in (await (await client.get(PREFIX+"/models")).json())["models"]] == ["gpt-oss-20b-64k"]
        assert [x["id"] for x in (await (await client.get(PREFIX+"/presets")).json())["presets"]] == ["general", "dnd"]
    finally:
        await client.close()
