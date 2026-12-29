from __future__ import annotations

import copy
import json
from types import SimpleNamespace

import pytest

from vox_chat.tailnet import private_peer


def identity_fixture():
    config = {"local_only": False, "auth_mode": "tailnet", "listen": "100.64.0.1",
              "desktop_peer_id": "desktop", "tailscale_exe": "tailscale", "allowed_peer_ids": []}
    node = {"StableID": "phone-a", "Name": "phone.private.ts.net.", "User": 22}
    status = {"BackendState": "Running", "CurrentTailnet": {"MagicDNSSuffix": "private.ts.net"},
              "Self": {"ID": "desktop", "DNSName": "pc.private.ts.net.",
                       "TailscaleIPs": ["100.64.0.1"], "UserID": 11},
              "Peer": {"key": {"ID": "phone-a", "DNSName": "phone.private.ts.net.",
                               "TailscaleIPs": ["100.64.0.2"], "UserID": 22, "InNetworkMap": True}}}
    return node, status, config


def test_private_tailnet_allows_members_and_tags_without_same_user_requirement():
    node, status, config = identity_fixture()
    assert private_peer(node, status, config, "100.64.0.2") == "phone-a"
    node["Tags"] = status["Peer"]["key"]["Tags"] = ["tag:phone"]
    assert private_peer(node, status, config, "100.64.0.2") == "phone-a"


@pytest.mark.parametrize("change", [
    lambda n, s: n.update(Sharer=42),
    lambda n, s: s["Peer"]["key"].update(AltSharerUserID=42),
    lambda n, s: n.update(Name="phone.external.ts.net."),
    lambda n, s: n.update(Name="phone.private.ts.net.attacker.example."),
    lambda n, s: n.update(Name="nested.phone.private.ts.net."),
    lambda n, s: s["Peer"]["key"].update(DNSName="other.private.ts.net."),
    lambda n, s: s["Peer"]["key"].update(ID="other"),
    lambda n, s: s["Peer"]["key"].update(TailscaleIPs=["100.64.0.3"]),
    lambda n, s: s["Peer"]["key"].update(TailscaleIPs="100.64.0.20"),
    lambda n, s: s["Peer"]["key"].update(TailscaleIPs=[123]),
    lambda n, s: s["Peer"]["key"].update(TailscaleIPs=["invalid"]),
    lambda n, s: s["Peer"]["key"].update(InNetworkMap=False),
    lambda n, s: s["Peer"]["key"].pop("InNetworkMap"),
    lambda n, s: s["Peer"].update(duplicate=copy.deepcopy(s["Peer"]["key"])),
    lambda n, s: s.update(CurrentTailnet=None),
    lambda n, s: s["CurrentTailnet"].update(MagicDNSSuffix=""),
    lambda n, s: s["Self"].update(ID="different-desktop"),
    lambda n, s: s["Self"].update(TailscaleIPs=["100.64.0.3"]),
    lambda n, s: s["Self"].update(TailscaleIPs="100.64.0.10"),
    lambda n, s: s["Self"].update(TailscaleIPs=[123]),
    lambda n, s: s["Self"].update(DNSName="pc.external.ts.net."),
    lambda n, s: s.update(BackendState="Stopped"),
    lambda n, s: n.update(StableID=""),
    lambda n, s: n.update(IsJailed=True),
    lambda n, s: n.update(Sharer="0"),
])
def test_private_tailnet_rejects_external_shared_ambiguous_or_missing_evidence(change):
    node, status, config = identity_fixture()
    change(node, status)
    with pytest.raises(ValueError):
        private_peer(node, status, config, "100.64.0.2")


async def test_whois_and_current_netmap_checked_on_each_socket(monkeypatch):
    from vox_chat.common import ChatError
    from vox_chat.server import PeerVerifier
    node, status, config = identity_fixture()
    calls = []
    def run(args, **kwargs):
        calls.append(args)
        return SimpleNamespace(stdout=json.dumps({"Node": node} if args[1] == "whois" else status).encode())
    monkeypatch.setattr("vox_chat.server.subprocess.run", run)
    verifier = PeerVerifier(config)
    assert await verifier(("100.64.0.2", 1234)) == "phone-a"
    assert [call[1] for call in calls] == ["whois", "status"]
    status["Peer"]["key"]["AltSharerUserID"] = 55
    with pytest.raises(ChatError) as error:
        await verifier(("100.64.0.2", 1234))
    assert error.value.status == 403
    calls.clear()
    with pytest.raises(ChatError):
        await verifier(("192.168.1.2", 1234))
    assert calls == []


async def test_tailnet_http_no_token_legacy_rollout_and_peer_ownership(config, monkeypatch):
    from aiohttp.test_utils import TestClient, TestServer
    from vox_chat.common import PREFIX
    from vox_chat.server import PeerVerifier, create_app
    from conftest import uid
    config = {**config, "auth_mode": "tailnet", "local_only": False, "listen": "100.64.0.1",
              "desktop_peer_id": "desktop", "allowed_peer_ids": ["phone-a"], "busy_retry_seconds": 30}
    calls = []
    async def current(self, address):
        calls.append("tailnet")
        return "phone-a"
    async def legacy(self, address):
        calls.append("legacy")
        return "phone-a"
    monkeypatch.setattr(PeerVerifier, "__call__", current)
    monkeypatch.setattr(PeerVerifier, "verify_legacy", legacy)
    client = TestClient(TestServer(create_app(config, start_worker=False)))
    await client.start_server()
    try:
        assert (await client.get(PREFIX + "/health")).status == 200
        sid = uid()
        assert (await client.post(PREFIX + "/sessions", json={"id": sid, "title": "Private"})).status == 200
        bearer = {"Authorization": "Bearer " + config["token"]}
        assert (await client.get(PREFIX + "/sessions/" + sid, headers=bearer)).status == 200
        assert calls == ["tailnet", "tailnet", "legacy"]
        for bad in ["", "Bearer wrong", "Basic garbage", "Bearer é"]:
            assert (await client.get(PREFIX + "/health", headers={"Authorization": bad})).status == 401
        assert (await client.get(PREFIX + "/health", headers=[
            ("Authorization", bearer["Authorization"]), ("Authorization", bearer["Authorization"])])).status == 401
        assert calls == ["tailnet", "tailnet", "legacy"]
        async def other(self, address):
            return "phone-b"
        monkeypatch.setattr(PeerVerifier, "__call__", other)
        assert (await client.get(PREFIX + "/sessions/" + sid)).status == 404
    finally:
        await client.close()


def test_tailnet_config_does_not_need_token_but_cannot_be_loopback(config):
    from vox_chat.common import ChatError
    from vox_chat.config import validate_config
    value = {**config, "auth_mode": "tailnet", "local_only": False, "listen": "100.64.0.1",
             "desktop_peer_id": "desktop", "busy_retry_seconds": 30}
    value.pop("token")
    assert validate_config(value)["auth_mode"] == "tailnet"
    for update in [{"local_only": True, "listen": "127.0.0.1"}, {"auth_mode": "unknown"},
                   {"auth_mode": "bearer"}]:
        with pytest.raises(ChatError):
            validate_config({**value, **update})


async def test_two_tailnet_phones_keep_sessions_uploads_runs_and_results_separate(config, monkeypatch):
    from aiohttp.test_utils import TestClient, TestServer
    from vox_chat.common import PREFIX
    from vox_chat.server import PeerVerifier, create_app
    from test_protocol import FakeLM, FakeResearch, upload, wait_status
    from conftest import uid, run_body
    config = {**config, "auth_mode": "tailnet", "local_only": False, "listen": "100.64.0.1",
              "desktop_peer_id": "desktop", "allowed_peer_ids": ["phone-a"], "busy_retry_seconds": 30}
    current = ["phone-a"]
    async def identity(self, address):
        return current[0]
    async def legacy(self, address):
        return "phone-a"
    async def parsed(*args):
        return "Fixture attachment content"
    monkeypatch.setattr(PeerVerifier, "__call__", identity)
    monkeypatch.setattr(PeerVerifier, "verify_legacy", legacy)
    monkeypatch.setattr("vox_chat.server.validate_media", parsed)
    client = TestClient(TestServer(create_app(config, lm=FakeLM(), research=FakeResearch())))
    await client.start_server()
    try:
        sid = uid()
        assert (await client.post(PREFIX + "/sessions", json={"id": sid, "title": "Phone A"})).status == 200
        reply, metadata = await upload(client, sid, b"Private fixture")
        assert reply.status == 201
        body = run_body(sid, attachments=[metadata["id"]])
        assert (await client.post(PREFIX + "/runs", json=body)).status == 202
        assert (await wait_status(client, body["id"], {"completed"}))["status"] == "completed"
        current[0] = "phone-b"
        claimed = {"X-Peer-ID": "phone-a"}
        for path in ["/sessions/" + sid, "/runs/" + body["id"], "/runs/" + body["id"] + "/events"]:
            assert (await client.get(PREFIX + path, headers=claimed)).status == 404
        assert (await client.post(PREFIX + "/runs/" + body["id"] + "/stop", json={}, headers=claimed)).status == 404
        assert (await client.post(PREFIX + "/runs", json=run_body(sid), headers=claimed)).status == 404
        reply, _ = await upload(client, sid, b"Cannot target another phone")
        assert reply.status == 404
        assert (await (await client.get(PREFIX + "/sessions")).json())["sessions"] == []
        sid_b = uid()
        assert (await client.post(PREFIX + "/sessions", json={"id": sid_b, "title": "Phone B"})).status == 200
        assert (await client.post(PREFIX + "/runs", json=run_body(sid_b, attachments=[metadata["id"]]))).status == 404
        bearer = {"Authorization": "Bearer " + config["token"]}
        saved = await client.get(PREFIX + "/runs/" + body["id"], headers=bearer)
        assert saved.status == 200 and (await saved.json())["run"]["status"] == "completed"
        assert (await client.get(PREFIX + "/sessions/" + sid, headers=bearer)).status == 200
        # A newly admitted private-tailnet member executes without a legacy allowlist entry.
        reply, owned_b = await upload(client, sid_b, b"Phone B own fixture")
        assert reply.status == 201
        body_b = run_body(sid_b, attachments=[owned_b["id"]])
        assert (await client.post(PREFIX + "/runs", json=body_b)).status == 202
        assert (await wait_status(client, body_b["id"], {"completed"}))["status"] == "completed"
        current[0] = "phone-a"
        assert (await client.get(PREFIX + "/runs/" + body_b["id"])).status == 404
        assert (await client.get(PREFIX + "/runs/" + body["id"])).status == 200
    finally:
        await client.close()


def test_auth_configuration_preserves_legacy_credentials_and_rejects_invalid_change(config, tmp_path, monkeypatch):
    from vox_chat.config import configure_auth, load_config
    from vox_chat.common import ChatError
    path = tmp_path / "chat-config.json"
    original = {**config, "local_only": False, "listen": "100.64.0.1", "desktop_peer_id": "desktop",
                "allowed_peer_ids": ["phone-a", "phone-b"], "busy_retry_seconds": 30}
    path.write_text(json.dumps(original), encoding="utf-8")
    monkeypatch.setattr("vox_chat.config.protect", lambda path: None)
    configure_auth(path, "tailnet")
    result = load_config(path)
    assert result["auth_mode"] == "tailnet"
    assert result["token"] == original["token"] and result["allowed_peer_ids"] == original["allowed_peer_ids"]
    before = path.read_bytes()
    with pytest.raises(ChatError):
        configure_auth(path, "invalid")
    assert path.read_bytes() == before


def test_new_production_init_defaults_to_token_free_without_phone_ids(tmp_path, monkeypatch):
    from vox_chat.cli import main
    from vox_chat.config import load_config
    monkeypatch.setattr("vox_chat.cli.protect", lambda path: None)
    monkeypatch.setattr("vox_chat.prompts.protect", lambda path: None)
    path = tmp_path / "private" / "chat-config.json"
    assert main(["--config", str(path), "init", "--listen", "100.64.0.1",
                 "--desktop-peer-id", "desktop", "--coordination-lock", str(tmp_path / "inference.lock")]) == 0
    value = load_config(path)
    assert value["auth_mode"] == "tailnet" and "token" not in value and value["allowed_peer_ids"] == []
