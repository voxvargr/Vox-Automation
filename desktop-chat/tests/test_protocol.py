from __future__ import annotations

import asyncio
import base64
import hashlib
import io
import json
from pathlib import Path

import pytest
from aiohttp.test_utils import TestClient, TestServer
from PIL import Image

from vox_chat.common import PREFIX
from vox_chat.server import ENGINE, STORE, create_app

from conftest import run_body, uid


class Identity:
    peer = "phone-a"

    async def __call__(self, address):
        return self.peer


class FakeLM:
    inference_uncertain = False

    def __init__(self):
        self.calls = []
        self.metadata_calls = 0
        self.entered = asyncio.Event()
        self.block = False

    async def models(self):
        self.metadata_calls += 1
        return [{"id": "text-model", "vision": False}, {"id": "vision-model", "vision": True}]

    def context_tokens(self, model):
        return 65536

    async def generate(self, model, messages, callback, **kwargs):
        self.calls.append((model, messages))
        self.inference_uncertain = True
        self.entered.set()
        if self.block:
            await asyncio.Event().wait()
        answer = "A local image of a red box; label unclear." if model == "vision-model" else "Verified answer [S1]."
        if model != "vision-model" and "D&D library request" in str(messages[0]["content"]):
            evidence = str(messages[-1]["content"])
            answer = "Verified answer" + (" [L1]." if "[L1]" in evidence else " [W1]." if "[W1]" in evidence else ".")
        await callback(answer[:8])
        await callback(answer)
        self.inference_uncertain = False
        return answer


class FakeResearch:
    def __init__(self):
        self.calls = []

    async def gather(self, message, description, *, context=None, evidence_budget=None):
        self.calls.append((message, description))
        return [{"id": "S1", "title": "Source", "url": "https://example.org/evidence"}], "[S1] Bounded evidence."


async def client_for(config, *, worker=True, lm=None, researcher=None):
    identity = Identity()
    app = create_app(config, verifier=identity, lm=lm or FakeLM(), research=researcher or FakeResearch(), start_worker=worker)
    client = TestClient(TestServer(app))
    await client.start_server()
    client.session.headers["Authorization"] = "Bearer " + config["token"]
    return client, app, identity


async def session(client, sid=None):
    sid = sid or uid()
    response = await client.post(PREFIX + "/sessions", json={"id": sid, "title": "Chat"})
    assert response.status == 200
    return sid


async def wait_status(client, rid, expected):
    for _ in range(150):
        response = await client.get(PREFIX + "/runs/" + rid)
        value = (await response.json())["run"]
        if value["status"] in expected:
            return value
        await asyncio.sleep(0.02)
    raise AssertionError(value)


async def upload(client, sid, raw, mime="text/plain", name="note.txt", aid=None):
    meta = {"id": aid or uid(), "session_id": sid, "name": name, "mime": mime,
            "size": len(raw), "sha256": hashlib.sha256(raw).hexdigest()}
    header = base64.urlsafe_b64encode(json.dumps(meta).encode()).decode().rstrip("=")
    response = await client.post(PREFIX + "/uploads", data=raw, headers={"X-Vox-Metadata": header})
    return response, meta


async def test_auth_covers_health_and_ignores_claimed_peer(config):
    client, app, identity = await client_for(config, worker=False)
    try:
        client.session.headers.pop("Authorization")
        assert (await client.get(PREFIX + "/health")).status == 401
        client.session.headers["Authorization"] = "Bearer " + config["token"]
        sid = await session(client)
        identity.peer = "phone-b"
        reply = await client.get(PREFIX + "/sessions/" + sid, headers={"X-Peer-ID": "phone-a"})
        assert reply.status == 404
        assert (await client.get(PREFIX + "/sessions")).status == 200
        assert (await (await client.get(PREFIX + "/sessions")).json())["sessions"] == []
    finally:
        await client.close()


async def test_production_verifier_cannot_be_injected(config):
    production = {**config, "local_only": False, "listen": "100.64.0.2", "allowed_peer_ids": ["phone"],
                  "desktop_peer_id": "desktop", "busy_retry_seconds": 30}
    with pytest.raises(ValueError, match="cannot be replaced"):
        create_app(production, verifier=Identity())


async def test_session_and_run_idempotency_and_phone_ownership(config):
    client, app, identity = await client_for(config, worker=False)
    try:
        sid = await session(client)
        assert await session(client, sid) == sid
        assert (await client.post(PREFIX + "/sessions", json={"id": sid, "title": "Other"})).status == 409
        body = run_body(sid)
        first = await (await client.post(PREFIX + "/runs", json=body)).json()
        second = await (await client.post(PREFIX + "/runs", json=body)).json()
        assert first == second
        assert len(app[STORE].history("phone-a", sid)) == 1
        assert (await client.post(PREFIX + "/runs", json={**body, "message": "changed"})).status == 409
        identity.peer = "phone-b"
        assert (await client.get(PREFIX + "/runs/" + body["id"])).status == 404
        assert (await client.post(PREFIX + "/runs/" + body["id"] + "/stop", json={})).status == 404
        assert (await client.get(PREFIX + "/runs/" + body["id"] + "/events")).status == 404
    finally:
        await client.close()


async def test_upload_integrity_idempotency_and_session_binding(config):
    client, app, identity = await client_for(config, worker=False)
    try:
        sid, sid2 = await session(client), await session(client)
        reply, meta = await upload(client, sid, b"document content")
        assert reply.status == 201
        assert (await reply.json())["attachment"]["sha256"] == meta["sha256"]
        reply2, _ = await upload(client, sid, b"document content", aid=meta["id"])
        assert reply2.status == 200
        assert len(list(app[STORE].upload_dir.iterdir())) == 1
        assert (await client.post(PREFIX + "/runs", json=run_body(sid2, attachments=[meta["id"]]))).status == 404
        header = base64.urlsafe_b64encode(json.dumps(meta).encode()).decode().rstrip("=")
        bad = await client.post(PREFIX + "/uploads", data=b"wrong data bytes", headers={"X-Vox-Metadata": header})
        assert bad.status == 400
        identity.peer = "phone-b"
        sid_b = await session(client)
        assert (await client.post(PREFIX + "/runs", json=run_body(sid_b, attachments=[meta["id"]]))).status == 404
        assert len(list(app[STORE].upload_dir.iterdir())) == 1
    finally:
        await client.close()


async def test_foreign_reservation_waits_without_model_and_pending_stop(config):
    lock = Path(config["coordination_lock"])
    raw = b'{"owner":"other-agent","purpose":"AutoDev"}'
    lock.write_bytes(raw)
    lm = FakeLM()
    client, app, identity = await client_for(config, lm=lm)
    try:
        sid = await session(client)
        body = run_body(sid)
        assert (await client.post(PREFIX + "/runs", json=body)).status == 202
        state = await wait_status(client, body["id"], {"resource_busy"})
        assert state["error"] == "resource_busy"
        assert lm.calls == [] and lm.metadata_calls == 0
        stopped = await (await client.post(PREFIX + "/runs/" + body["id"] + "/stop", json={})).json()
        assert stopped["run"]["status"] == "cancelled"
        assert lock.read_bytes() == raw
    finally:
        await client.close()


async def test_screen_disconnect_does_not_stop_and_snapshot_reconnect(config):
    lm = FakeLM()
    client, app, identity = await client_for(config, lm=lm)
    try:
        sid = await session(client)
        body = run_body(sid)
        post = await client.post(PREFIX + "/runs", json=body)
        post.close()
        result = await wait_status(client, body["id"], {"completed"})
        assert result["text"] == "Verified answer [S1]."
        assert not Path(config["coordination_lock"]).exists()
        stream = await client.get(PREFIX + "/runs/" + body["id"] + "/events?after=999999")
        wire = await stream.text()
        assert "event: snapshot" in wire and '"status":"completed"' in wire
        saved = await (await client.get(PREFIX + "/sessions/" + sid)).json()
        assert [m["role"] for m in saved["messages"]] == ["user", "assistant"]
    finally:
        await client.close()


async def test_photo_local_vision_then_search_then_answer_and_memory(config):
    lm, research = FakeLM(), FakeResearch()
    client, app, identity = await client_for(config, lm=lm, researcher=research)
    try:
        sid = await session(client)
        image = io.BytesIO()
        Image.new("RGB", (30, 20), "red").save(image, "PNG")
        reply, meta = await upload(client, sid, image.getvalue(), "image/png", "photo.png")
        assert reply.status == 201
        body = run_body(sid, preset="photo", web=True, attachments=[meta["id"]])
        await client.post(PREFIX + "/runs", json=body)
        result = await wait_status(client, body["id"], {"completed", "failed"})
        assert result["status"] == "completed", result
        assert [call[0] for call in lm.calls] == ["vision-model", "text-model"]
        assert "image/jpeg;base64," in lm.calls[0][1][0]["content"][1]["image_url"]["url"]
        assert "red box" in research.calls[0][1]
        assert result["sources"][0]["id"] == "S1"
        second = run_body(sid, message="What did the image show?")
        await client.post(PREFIX + "/runs", json=second)
        await wait_status(client, second["id"], {"completed"})
        assert meta["sha256"] in str(lm.calls[-1][1])
        assert "Lossy interpretation" in str(lm.calls[-1][1])
        assert [call[0] for call in lm.calls] == ["vision-model", "text-model", "vision-model", "text-model"]
        assert "What did the image show?" in lm.calls[-2][1][0]["content"][0]["text"]
        assert lm.calls[-2][1][0]["content"][1] == lm.calls[0][1][0]["content"][1]
    finally:
        await client.close()


async def test_ambiguous_cancel_retains_own_marker(config):
    lm = FakeLM()
    lm.block = True
    client, app, identity = await client_for(config, lm=lm)
    try:
        sid = await session(client)
        body = run_body(sid)
        await client.post(PREFIX + "/runs", json=body)
        await asyncio.wait_for(lm.entered.wait(), 2)
        await client.post(PREFIX + "/runs/" + body["id"] + "/stop", json={})
        result = await wait_status(client, body["id"], {"interrupted"})
        assert result["error"] == "cancellation_unconfirmed"
        marker = json.loads(Path(config["coordination_lock"]).read_text())
        assert marker["owner"].startswith("vox-chat:")
        assert marker["run_id"] == body["id"]
    finally:
        await client.close()


async def test_valid_fragmented_json_and_noncanonical_ids(config):
    client, app, identity = await client_for(config, worker=False)
    try:
        sid = uid()
        payload = json.dumps({"id": sid, "title": "Split request"}).encode()

        async def fragmented():
            yield payload[:4]
            await asyncio.sleep(0.02)
            yield payload[4:]

        response = await client.post(PREFIX + "/sessions", data=fragmented(),
                                     headers={"Content-Type": "application/json", "Content-Length": str(len(payload))})
        assert response.status == 200
        assert (await client.post(PREFIX + "/sessions", json={"id": sid.upper(), "title": "Upper"})).status == 400
        assert (await client.post(PREFIX + "/sessions", json={"id": "00000000-0000-0000-0000-000000000000", "title": "Zero"})).status == 400
    finally:
        await client.close()


async def test_upload_quota_and_disk_reserve_reject_before_staging(config, monkeypatch):
    import shutil
    client, app, identity = await client_for(config, worker=False)
    try:
        sid = await session(client)
        monkeypatch.setattr(app[STORE], "upload_bytes", lambda peer: 1024 * 1024 * 1024)
        reply, _ = await upload(client, sid, b"content")
        assert reply.status == 413
        assert (await reply.json())["error"] == "upload_storage_quota"
        assert list(app[STORE].upload_dir.iterdir()) == []
        monkeypatch.setattr(app[STORE], "upload_bytes", lambda peer: 0)
        monkeypatch.setattr(shutil, "disk_usage", lambda path: shutil._ntuple_diskusage(1000, 900, 100))
        reply, _ = await upload(client, sid, b"content")
        assert reply.status == 507
        assert list(app[STORE].upload_dir.iterdir()) == []
    finally:
        await client.close()


async def test_document_context_failure_is_visible_and_own_lock_released(config):
    class TinyLM(FakeLM):
        def context_tokens(self, model):
            return 10000
    lm = TinyLM()
    client, app, identity = await client_for(config, lm=lm)
    try:
        sid = await session(client)
        reply, meta = await upload(client, sid, b"document text " * 1000)
        assert reply.status == 201
        body = run_body(sid, attachments=[meta["id"]])
        await client.post(PREFIX + "/runs", json=body)
        result = await wait_status(client, body["id"], {"failed"})
        assert result["error"] == "context_too_large"
        assert lm.calls == []
        assert not Path(config["coordination_lock"]).exists()
        assert app[STORE].upload("phone-a", meta["id"])["attachment"]["sha256"] == meta["sha256"]
    finally:
        await client.close()


async def test_document_followup_reuses_latest_owned_file_with_new_question(config):
    lm = FakeLM()
    client, app, identity = await client_for(config, lm=lm)
    try:
        sid = await session(client)
        reply, old = await upload(client, sid, b"OLD CONTENT", name="old.txt")
        first = run_body(sid, attachments=[old["id"]])
        await client.post(PREFIX + "/runs", json=first)
        await wait_status(client, first["id"], {"completed"})
        reply, latest = await upload(client, sid, b"First line\nThe answer is 42.\n", name="latest.txt")
        second = run_body(sid, attachments=[latest["id"]])
        await client.post(PREFIX + "/runs", json=second)
        await wait_status(client, second["id"], {"completed"})
        followup = run_body(sid, message="What does line two of that document say?")
        await client.post(PREFIX + "/runs", json=followup)
        stored_before = app[STORE].db.execute("SELECT body,body_hash FROM runs WHERE peer=? AND id=?",
                                            ("phone-a", followup["id"])).fetchone()
        await wait_status(client, followup["id"], {"completed"})
        current = lm.calls[-1][1][-1]["content"]
        assert "What does line two" in current
        assert "latest.txt" in current and "[L2] The answer is 42." in current
        assert "OLD CONTENT" not in current
        stored_after = app[STORE].db.execute("SELECT body,body_hash FROM runs WHERE peer=? AND id=?",
                                           ("phone-a", followup["id"])).fetchone()
        assert tuple(stored_before) == tuple(stored_after)
        assert json.loads(stored_after["body"])["attachments"] == []
    finally:
        await client.close()
