from __future__ import annotations

import copy
import contextlib
import hashlib
import http.client
import io
import json
import tempfile
import threading
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from vox_call_worker.common import WorkerError, atomic_write, encode_metadata, job_id, json_bytes
from vox_call_worker.config import validate_config
from vox_call_worker.cli import main
from vox_call_worker.server import PeerVerifier, WorkerServer
from vox_call_worker.store import Store
from vox_call_worker.tailnet import private_peer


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


class TailnetIdentityTests(unittest.TestCase):
    def test_members_and_tags_do_not_require_same_user(self):
        node, status, config = identity_fixture()
        self.assertEqual("phone-a", private_peer(node, status, config, "100.64.0.2"))
        node["Tags"] = status["Peer"]["key"]["Tags"] = ["tag:phone"]
        self.assertEqual("phone-a", private_peer(node, status, config, "100.64.0.2"))

    def test_shared_external_ambiguous_or_missing_evidence_rejected(self):
        changes = [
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
        ]
        for index, change in enumerate(changes):
            with self.subTest(index=index):
                node, status, config = identity_fixture()
                change(node, status)
                with self.assertRaises(ValueError):
                    private_peer(node, status, config, "100.64.0.2")

    def test_whois_and_fresh_status_required_for_every_socket(self):
        node, status, config = identity_fixture()
        calls = []
        def run(args, **kwargs):
            calls.append(args)
            return SimpleNamespace(stdout=json.dumps({"Node": node} if args[1] == "whois" else status).encode())
        verifier = PeerVerifier(config)
        with patch("vox_call_worker.server.subprocess.run", side_effect=run):
            self.assertEqual("phone-a", verifier(("100.64.0.2", 1234)))
            self.assertEqual(["whois", "status"], [call[1] for call in calls])
            status["Peer"]["key"]["AltSharerUserID"] = 42
            with self.assertRaises(WorkerError) as error:
                verifier(("100.64.0.2", 1234))
            self.assertEqual(403, error.exception.status)
            calls.clear()
            with self.assertRaises(WorkerError):
                verifier(("192.168.1.2", 1234))
            self.assertEqual([], calls)

    def test_tailnet_config_no_token_or_phone_allowlist_and_no_loopback(self):
        with tempfile.TemporaryDirectory() as temp:
            value = {"schema": 1, "listen": "100.64.0.1", "port": 8766, "local_only": False,
                     "auth_mode": "tailnet", "desktop_peer_id": "desktop", "data_dir": temp}
            self.assertEqual("tailnet", validate_config(value)["auth_mode"])
            for update in [{"local_only": True, "listen": "127.0.0.1"}, {"auth_mode": "unknown"},
                           {"auth_mode": "bearer"}]:
                with self.subTest(update=update), self.assertRaises(WorkerError):
                    validate_config({**value, **update})

    def test_cli_default_tailnet_and_migration_preserve_credentials_and_invalid_change_is_atomic(self):
        from vox_call_worker.config import load_config
        with tempfile.TemporaryDirectory() as temp, contextlib.redirect_stdout(io.StringIO()):
            path = Path(temp) / "new" / "worker-config.json"
            with patch("vox_call_worker.config.protect_file"), patch("vox_call_worker.cli.protect_file"):
                self.assertEqual(0, main(["--config", str(path), "init", "--listen", "100.64.0.1",
                                         "--desktop-peer-id", "desktop"]))
            value = load_config(path)
            self.assertEqual("tailnet", value["auth_mode"])
            self.assertNotIn("token", value)
            legacy = dict(value, auth_mode="bearer", token="x" * 64, allowed_peer_ids=["phone-a", "phone-b"])
            legacy.pop("_config_path")
            path.write_text(json.dumps(legacy), encoding="utf-8")
            with patch("vox_call_worker.cli.protect_file"):
                self.assertEqual(0, main(["--config", str(path), "configure", "--auth-mode", "tailnet"]))
            result = load_config(path)
            self.assertEqual("tailnet", result["auth_mode"])
            self.assertEqual(legacy["token"], result["token"])
            self.assertEqual(legacy["allowed_peer_ids"], result["allowed_peer_ids"])
            local = dict(legacy, local_only=True, listen="127.0.0.1")
            path.write_text(json.dumps(local), encoding="utf-8")
            before = path.read_bytes()
            with contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(1, main(["--config", str(path), "configure", "--auth-mode", "tailnet"]))
            self.assertEqual(before, path.read_bytes())


class TailnetHttpTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.config = {"listen": "127.0.0.1", "port": 0, "local_only": True,
                       "auth_mode": "tailnet", "allowed_peer_ids": ["phone-a"], "token": "x" * 64,
                       "data_dir": str(Path(self.temp.name) / "data"), "min_free_bytes": 0}
        self.current = "phone-a"
        self.calls = []
        owner = self
        class Identity:
            def __call__(self, address):
                owner.calls.append("tailnet")
                return owner.current
            def verify_legacy(self, address):
                owner.calls.append("legacy")
                return "phone-a"
        self.store = Store(self.config)
        self.server = WorkerServer(self.config, self.store, verifier=Identity())
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)
        self.temp.cleanup()

    def request(self, method, path, body=None, headers=()):
        conn = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=4)
        conn.putrequest(method, "/voxcall/v1" + path)
        for key, value in headers:
            conn.putheader(key, value)
        conn.endheaders(body)
        response = conn.getresponse()
        status, raw = response.status, response.read()
        conn.close()
        return status, raw

    def test_no_token_legacy_rollout_invalid_bearer_no_fallback_and_owned_jobs(self):
        self.assertEqual(200, self.request("GET", "/health")[0])
        audio = b"RIFF test audio"
        digest = hashlib.sha256(audio).hexdigest()
        meta = {"schema": 1, "source_id": "phone:recording-1", "audio_sha256": digest,
                "original_name": "Call.wav", "size": len(audio), "language": "en"}
        meta["job_id"] = job_id(meta["source_id"], digest)
        self.assertEqual(201, self.request("POST", "/jobs", audio, [
            ("X-Vox-Metadata", encode_metadata(meta)), ("Content-Length", str(len(audio)))])[0])
        bearer = ("Authorization", "Bearer " + self.config["token"])
        path = "/jobs/" + meta["job_id"]
        self.assertEqual(200, self.request("GET", path, headers=[bearer])[0])
        self.assertEqual(["tailnet", "tailnet", "legacy"], self.calls)
        for bad in ["", "Bearer wrong", "Basic garbage"]:
            self.assertEqual(401, self.request("GET", "/health", headers=[("Authorization", bad)])[0])
        self.assertEqual(401, self.request("GET", "/health", headers=[bearer, bearer])[0])
        self.assertEqual(["tailnet", "tailnet", "legacy"], self.calls)
        self.current = "phone-b"
        self.assertEqual(404, self.request("GET", path)[0])
        self.assertEqual(200, self.request("GET", path, headers=[bearer])[0])

    def test_two_no_token_phones_cannot_receive_or_ack_each_others_results(self):
        audio = b"RIFF fixture audio"
        digest = hashlib.sha256(audio).hexdigest()
        meta = {"schema": 1, "source_id": "phone:recording-1", "audio_sha256": digest,
                "original_name": "Call.wav", "size": len(audio), "language": "en"}
        meta["job_id"] = job_id(meta["source_id"], digest)
        headers = [("X-Vox-Metadata", encode_metadata(meta)), ("Content-Length", str(len(audio)))]
        self.assertEqual(201, self.request("POST", "/jobs", audio, headers)[0])
        row = self.store.claim()
        self.store.progress(row["job_id"], "summarizing")
        directory = self.store.directory(row["job_id"])
        atomic_write(directory / "result.txt", b"Phone A fixture result\n")
        result = {"kind": "vox-call-transcript", "schema": 1,
                  "job_id": row["job_id"], "source_id": row["source_id"],
                  "audio_sha256": row["audio_sha256"], "original_name": row["original_name"],
                  "language": row["language"], "summary": "fixture", "segments": [], "warnings": [], "models": {}}
        atomic_write(directory / "result.transcript.json", json_bytes(result))
        self.store.complete(row["job_id"])
        path = "/jobs/" + row["job_id"]
        public = json.loads(self.request("GET", path)[1])
        ack = json_bytes({key: public["result"][key] for key in ("text_sha256", "json_sha256")})
        self.current = "phone-b"
        claim = [("X-Peer-ID", "phone-a")]
        for suffix in ("", "/text", "/json"):
            self.assertEqual(404, self.request("GET", path + suffix, headers=claim)[0])
        self.assertEqual(404, self.request("POST", path + "/ack", ack,
                                        claim + [("Content-Length", str(len(ack)))])[0])
        self.assertEqual(409, self.request("POST", "/jobs", audio, headers)[0])
        self.assertFalse(self.store.row(row["job_id"], "phone-a")["phone_saved"])
        meta_b = dict(meta, source_id="phone-b:recording-1")
        meta_b["job_id"] = job_id(meta_b["source_id"], digest)
        headers_b = [("X-Vox-Metadata", encode_metadata(meta_b)), ("Content-Length", str(len(audio)))]
        self.assertEqual(201, self.request("POST", "/jobs", audio, headers_b)[0])
        self.current = "phone-a"
        self.assertEqual(404, self.request("GET", "/jobs/" + meta_b["job_id"])[0])
        self.assertEqual(200, self.request("GET", path + "/text")[0])
        self.assertEqual(200, self.request("GET", path + "/json")[0])
        bearer = ("Authorization", "Bearer " + self.config["token"])
        self.assertEqual(200, self.request("POST", path + "/ack", ack,
                                        [bearer, ("Content-Length", str(len(ack)))])[0])
        self.assertTrue(self.store.row(row["job_id"], "phone-a")["phone_saved"])
