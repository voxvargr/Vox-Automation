import hashlib
import http.client
import contextlib
import io
import json
import tempfile
import threading
import unittest
import urllib.error
from pathlib import Path
from unittest.mock import patch

from vox_call_worker.common import (WorkerError, atomic_write, encode_metadata,
                                    job_id, json_bytes, validate_metadata)
from vox_call_worker.cli import _serve, main
from vox_call_worker.config import load_config, validate_tailnet_binding
from vox_call_worker.pipeline import (_diarize, _segments, _summarize,
                                      _summary_request, process_one, run_loop)
from vox_call_worker.server import PeerVerifier, WorkerServer
from vox_call_worker.store import Store
from vox_call_worker.runtime_diagnostics import diagnostic


class WorkerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.config = {"listen": "127.0.0.1", "port": 0, "local_only": True,
                       "token": "a" * 64, "data_dir": str(self.root / "data"),
                       "backup_dir": str(self.root / "backup"), "min_free_bytes": 0}
        self.store = Store(self.config)
        self.server = WorkerServer(self.config, self.store)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.audio = b"RIFF-local-test-audio"
        digest = hashlib.sha256(self.audio).hexdigest()
        self.meta = {"schema": 1, "source_id": "phone:recording-1", "audio_sha256": digest,
                     "original_name": "Call.wav", "size": len(self.audio), "language": "en"}
        self.meta["job_id"] = job_id(self.meta["source_id"], digest)

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)
        self.temp.cleanup()

    def request(self, method, path, body=None, headers=None, auth=True):
        conn = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=4)
        headers = dict(headers or {})
        if auth:
            headers["Authorization"] = "Bearer " + self.config["token"]
        conn.request(method, "/voxcall/v1" + path, body=body, headers=headers)
        response = conn.getresponse()
        raw = response.read()
        status, headers = response.status, dict(response.getheaders())
        conn.close()
        return status, raw, headers

    def upload(self, body=None, meta=None):
        data = body if body is not None else self.audio
        metadata = meta or self.meta
        return self.request("POST", "/jobs", data,
                            {"X-Vox-Metadata": encode_metadata(metadata), "Content-Length": str(len(data))})

    def test_http_auth_receipt_backup_idempotency_and_ack(self):
        status, _, _ = self.request("GET", "/health", auth=False)
        self.assertEqual(401, status)
        status, raw, _ = self.request("GET", "/health")
        self.assertEqual((200, {"kind": "vox-call-worker", "schema": 1}), (status, json.loads(raw)))
        status, raw, _ = self.upload()
        self.assertEqual(201, status)
        receipt = json.loads(raw)
        self.assertEqual("queued", receipt["state"])
        self.assertFalse(receipt["terminal"])
        self.assertEqual((0, 3), (receipt["attempts"], receipt["max_attempts"]))
        self.assertEqual(self.audio, (self.root / "backup" / self.meta["job_id"] / "Call.wav").read_bytes())
        self.assertEqual(200, self.upload()[0])
        self.assertEqual(1, len(self.store.list_jobs()))
        self.assertEqual(409, self.request("GET", f'/jobs/{self.meta["job_id"]}/text')[0])

        row = self.store.claim()
        self.assertEqual(1, row["attempts"])
        self.assertFalse(self.store.public(row)["terminal"])
        self.store.progress(row["job_id"], "summarizing")
        result = {"kind": "vox-call-transcript", "schema": 1, "job_id": row["job_id"],
                  "source_id": row["source_id"], "audio_sha256": row["audio_sha256"],
                  "original_name": row["original_name"], "language": "en", "summary": "test",
                  "segments": [{"start_ms": 0, "end_ms": 1000, "speaker": "Unknown", "text": "hello"}],
                  "warnings": ["speaker_diarization_unavailable"], "models": {}}
        directory = self.store.directory(row["job_id"])
        atomic_write(directory / "result.txt", b"hello\n")
        atomic_write(directory / "result.transcript.json", json_bytes(result))
        self.store.complete(row["job_id"])
        status, raw, _ = self.request("GET", f'/jobs/{row["job_id"]}')
        self.assertEqual(200, status)
        public = json.loads(raw)
        self.assertEqual("complete", public["state"])
        self.assertFalse(public["terminal"])
        self.assertEqual((1, 3), (public["attempts"], public["max_attempts"]))
        self.assertEqual("staged_locally", public["backup"]["result"])
        self.assertEqual(b"hello\n", self.request("GET", f'/jobs/{row["job_id"]}/text')[1])
        self.assertEqual(result, json.loads(self.request("GET", f'/jobs/{row["job_id"]}/json')[1]))
        self.assertEqual(409, self.request("POST", f'/jobs/{row["job_id"]}/ack', b'{}')[0])
        ack = {key: public["result"][key] for key in ("text_sha256", "json_sha256")}
        self.assertEqual(200, self.request("POST", f'/jobs/{row["job_id"]}/ack', json_bytes(ack))[0])
        self.assertTrue(self.store.row(row["job_id"])["phone_saved"])
        self.assertEqual(200, self.upload()[0])
        (directory / "result.txt").write_bytes(b"corrupted")
        self.assertEqual(500, self.request("GET", f'/jobs/{row["job_id"]}/text')[0])
        status, raw, _ = self.request("GET", f'/jobs/{row["job_id"]}')
        failed = json.loads(raw)
        self.assertEqual(200, status)
        self.assertEqual(("failed", "result_integrity_failed", True),
                         (failed["state"], failed["error"], failed["terminal"]))
        self.assertEqual(0, Store(self.config).recover())

    def test_bad_hash_and_peer_conflict(self):
        self.assertEqual(422, self.upload(body=b"X" * len(self.audio))[0])
        self.assertEqual([], self.store.list_jobs())
        self.assertEqual(201, self.upload()[0])
        with self.assertRaises(WorkerError):
            self.store.admit(self.meta, None, "different-peer")
        changed = dict(self.meta, original_name="Other.wav")
        self.assertEqual(409, self.upload(meta=changed)[0])

    def test_bcr_ogg_opus_oga_filename_is_admitted(self):
        metadata = dict(self.meta, original_name="20261029_120000_out_Test.oga")
        self.assertEqual(metadata["original_name"],
                         validate_metadata(metadata)["original_name"])
        with self.assertRaisesRegex(WorkerError, "Unsupported audio extension"):
            validate_metadata(dict(metadata, original_name="call.oga.partial"))

    def test_multiple_allowed_phones_cannot_cross_route_results(self):
        current_peer = ["phone-redmagic"]
        server = WorkerServer(dict(self.config, port=0), self.store,
                              verifier=lambda _address: current_peer[0])
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        def peer_request(method, path, body=None, headers=None):
            connection = http.client.HTTPConnection("127.0.0.1", server.server_port, timeout=4)
            values = {"Authorization": "Bearer " + self.config["token"], **(headers or {})}
            connection.request(method, "/voxcall/v1" + path, body=body, headers=values)
            response = connection.getresponse()
            status, raw = response.status, response.read()
            connection.close()
            return status, raw
        try:
            headers = {"X-Vox-Metadata": encode_metadata(self.meta),
                       "Content-Length": str(len(self.audio))}
            self.assertEqual(201, peer_request("POST", "/jobs", self.audio, headers)[0])

            current_peer[0] = "phone-pixel"
            self.assertEqual(404, peer_request("GET", "/jobs/" + self.meta["job_id"])[0])
            self.assertEqual(409, peer_request("POST", "/jobs", self.audio, headers)[0])

            current_peer[0] = "phone-redmagic"
            row = self.store.claim()
            self.store.progress(row["job_id"], "summarizing")
            directory = self.store.directory(row["job_id"])
            atomic_write(directory / "result.txt", b"Call.wav\n\nDetailed call summary\nfixture\n")
            result = {"kind": "vox-call-transcript", "schema": 1,
                      "job_id": row["job_id"], "source_id": row["source_id"],
                      "audio_sha256": row["audio_sha256"],
                      "original_name": row["original_name"], "language": row["language"],
                      "summary": "fixture", "segments": [], "warnings": [], "models": {}}
            atomic_write(directory / "result.transcript.json", json_bytes(result))
            self.store.complete(row["job_id"])
            public = json.loads(peer_request("GET", "/jobs/" + row["job_id"])[1])
            ack = {key: public["result"][key] for key in ("text_sha256", "json_sha256")}

            current_peer[0] = "phone-pixel"
            self.assertEqual(404, peer_request("GET", f'/jobs/{row["job_id"]}/text')[0])
            self.assertEqual(404, peer_request("POST", f'/jobs/{row["job_id"]}/ack',
                                                json_bytes(ack),
                                                {"Content-Length": str(len(json_bytes(ack)))})[0])

            current_peer[0] = "phone-redmagic"
            self.assertEqual(200, peer_request("GET", f'/jobs/{row["job_id"]}/text')[0])
            self.assertEqual(200, peer_request("POST", f'/jobs/{row["job_id"]}/ack',
                                                json_bytes(ack),
                                                {"Content-Length": str(len(json_bytes(ack)))})[0])
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=3)

    def test_restart_retry_and_corruption(self):
        self.assertEqual(201, self.upload()[0])
        identifier = self.meta["job_id"]
        self.store.claim()
        restarted = Store(self.config)
        self.assertEqual(1, restarted.recover())
        self.assertEqual("queued", restarted.row(identifier)["state"])
        restarted.fail(identifier, "test_failure")
        restarted.retry(identifier)
        self.assertEqual("queued", restarted.row(identifier)["state"])
        self.assertEqual("pending", restarted.row(identifier)["result_backup"])
        audio = restarted.directory(identifier) / "audio.source"
        audio.write_bytes(b"corrupted")
        self.assertIsNone(restarted.claim())
        failed = restarted.row(identifier)
        self.assertEqual(("failed", "audio_integrity_failed"),
                         (failed["state"], failed["error"]))
        self.assertTrue(restarted.public(failed)["terminal"])
        with self.assertRaises(WorkerError):
            restarted.retry(identifier)

    def test_audio_integrity_exception_is_terminal_and_processor_continues(self):
        self.assertEqual(201, self.upload()[0])
        first_identifier = self.meta["job_id"]
        second = dict(self.meta, source_id="phone:recording-2", original_name="Call-2.wav")
        second["job_id"] = job_id(second["source_id"], second["audio_sha256"])
        self.assertEqual(201, self.upload(meta=second)[0])

        with patch("vox_call_worker.store.digest_file",
                   side_effect=OSError("private filesystem detail")):
            self.assertIsNone(self.store.claim())
        failed = self.store.row(first_identifier)
        self.assertEqual(("failed", "audio_integrity_failed"),
                         (failed["state"], failed["error"]))
        self.assertTrue(self.store.public(failed)["terminal"])

        stop = threading.Event()
        processed = []

        def finish_next(store, row):
            processed.append(row["job_id"])
            store.processing_failed(row["job_id"])
            stop.set()

        with patch("vox_call_worker.pipeline.process_one", side_effect=finish_next):
            run_loop(self.store, stop)
        self.assertEqual([second["job_id"]], processed)
        self.assertEqual("queued", self.store.row(second["job_id"])["state"])

    def test_processing_retries_twice_then_succeeds(self):
        self.assertEqual(201, self.upload()[0])
        stop = threading.Event()
        calls = []

        def flaky_process(store, row):
            calls.append(row["attempts"])
            if len(calls) < 3:
                raise RuntimeError(r"private C:\recordings\call.oga detail")
            store.progress(row["job_id"], "summarizing")
            result = {"kind": "vox-call-transcript", "schema": 1,
                      "job_id": row["job_id"], "source_id": row["source_id"],
                      "audio_sha256": row["audio_sha256"],
                      "original_name": row["original_name"], "language": row["language"],
                      "summary": "fixture", "segments": [], "warnings": [], "models": {}}
            directory = store.directory(row["job_id"])
            atomic_write(directory / "result.txt", b"fixture\n")
            atomic_write(directory / "result.transcript.json", json_bytes(result))
            store.complete(row["job_id"])
            stop.set()

        with patch("vox_call_worker.pipeline.process_one", side_effect=flaky_process):
            run_loop(self.store, stop)
        row = self.store.row(self.meta["job_id"])
        self.assertEqual([1, 2, 3], calls)
        self.assertEqual(("complete", 3, ""),
                         (row["state"], row["attempts"], row["error"]))

    def test_processing_fails_three_times_then_stays_terminal(self):
        self.assertEqual(201, self.upload()[0])
        stop = threading.Event()
        calls = []

        def always_fails(_store, row):
            calls.append(row["attempts"])
            if len(calls) == 3:
                stop.set()
            raise WorkerError("model returned private diagnostic detail", 500)

        with patch("vox_call_worker.pipeline.process_one", side_effect=always_fails):
            run_loop(self.store, stop)
        row = self.store.row(self.meta["job_id"])
        self.assertEqual([1, 2, 3], calls)
        self.assertEqual(("failed", 3, "processing_failed"),
                         (row["state"], row["attempts"], row["error"]))
        self.assertTrue(self.store.public(row)["terminal"])
        self.assertEqual("not_available", row["result_backup"])
        self.assertIsNone(self.store.claim())
        with self.assertRaisesRegex(WorkerError, "attempt limit"):
            self.store.retry(row["job_id"])

    def test_model_diagnostic_survives_retry_restart_and_stays_peer_owned(self):
        self.assertEqual(201, self.upload()[0])
        identifier = self.meta["job_id"]
        value = diagnostic("model_out_of_memory", "summary-fixture", runtime_state="rejected")
        for attempt in (1, 2, 3):
            row = self.store.claim()
            self.assertEqual(attempt, row["attempts"])
            self.assertEqual(attempt < 3, self.store.processing_failed(identifier, diagnostic=value))
            self.store = Store(self.config)
            # Existing HTTP server also observes the same durable migrated database.
            status, raw, _ = self.request("GET", f"/jobs/{identifier}")
            self.assertEqual(200, status)
            public = json.loads(raw)
            self.assertEqual(value, public["diagnostic"])
            self.assertEqual("processing_failed", public["error"])
            self.assertEqual(attempt == 3, public["terminal"])
        with self.assertRaisesRegex(WorkerError, "Job not found"):
            self.store.row(identifier, "another-phone")
        self.assertIsNone(self.store.claim())
        with self.assertRaisesRegex(WorkerError, "attempt limit"):
            self.store.retry(identifier)

    def test_old_queue_migrates_without_replaying_or_losing_jobs(self):
        self.assertEqual(201, self.upload()[0])
        identifier = self.meta["job_id"]
        before = self.store.row(identifier)
        # This is the previous schema, with the exact same existing queue row.
        with self.store.connect() as db:
            db.execute("ALTER TABLE jobs DROP COLUMN diagnostic")
        migrated = Store(self.config)
        after = migrated.row(identifier)
        self.assertEqual({key: value for key, value in before.items() if key != "diagnostic"},
                         {key: value for key, value in after.items() if key != "diagnostic"})
        self.assertNotIn("diagnostic", migrated.public(after))
        self.assertEqual(0, migrated.recover())
        self.assertEqual(0, migrated.row(identifier)["attempts"])

    def test_untrusted_diagnostic_message_is_never_published(self):
        self.assertEqual(201, self.upload()[0])
        identifier = self.meta["job_id"]
        value = diagnostic("model_load_failed", "summary-fixture", runtime_state="rejected")
        self.store.claim()
        self.store.processing_failed(identifier,
                                     diagnostic=dict(value, message=r"private C:\recordings\call.oga transcript"))
        public = self.store.public(self.store.row(identifier))
        self.assertEqual(value, public["diagnostic"])
        self.assertNotIn("private", json.dumps(public["diagnostic"]))
        self.store.claim()
        self.store.processing_failed(identifier, diagnostic={"code": "anything", "message": "private"})
        self.assertNotIn("diagnostic", self.store.public(self.store.row(identifier)))

    def test_run_loop_keeps_safe_summary_failure_details_only(self):
        self.assertEqual(201, self.upload()[0])
        stop = threading.Event()
        value = diagnostic("model_load_failed", "summary-fixture", runtime_state="rejected")
        calls = []

        def fail_summary(_store, row):
            calls.append(row["attempts"])
            if len(calls) == 3:
                stop.set()
            raise WorkerError(r"private C:\recordings\call.oga", 500, diagnostic=value)

        with patch("vox_call_worker.pipeline.process_one", side_effect=fail_summary):
            run_loop(self.store, stop)
        public = self.store.public(self.store.row(self.meta["job_id"]))
        self.assertEqual([1, 2, 3], calls)
        self.assertEqual(value, public["diagnostic"])
        self.assertEqual(("failed", "processing_failed", 3),
                         (public["state"], public["error"], public["attempts"]))

    def test_restart_during_third_attempt_is_terminal(self):
        self.assertEqual(201, self.upload()[0])
        identifier = self.meta["job_id"]
        for _ in range(2):
            row = self.store.claim()
            self.assertFalse(self.store.public(row)["terminal"])
            self.assertTrue(self.store.processing_failed(row["job_id"]))
            retryable = self.store.row(row["job_id"])
            self.assertEqual("queued", retryable["state"])
            self.assertFalse(self.store.public(retryable)["terminal"])
        row = self.store.claim()
        self.assertEqual(3, row["attempts"])
        restarted = Store(self.config)
        self.assertEqual(1, restarted.recover())
        recovered = restarted.row(identifier)
        self.assertEqual(("failed", 3, "processing_failed"),
                         (recovered["state"], recovered["attempts"], recovered["error"]))
        self.assertTrue(restarted.public(recovered)["terminal"])
        self.assertEqual("not_available", recovered["result_backup"])

    def test_legacy_queued_job_at_attempt_cap_terminalizes_result_backup(self):
        self.assertEqual(201, self.upload()[0])
        identifier = self.meta["job_id"]
        with self.store.connect() as db:
            db.execute("UPDATE jobs SET state='queued',attempts=3,result_backup='pending' "
                       "WHERE job_id=?", (identifier,))

        self.assertIsNone(self.store.claim())
        capped = self.store.row(identifier)
        self.assertEqual(("failed", 3, "processing_failed", "not_available"),
                         (capped["state"], capped["attempts"], capped["error"],
                          capped["result_backup"]))
        self.assertTrue(self.store.public(capped)["terminal"])
        self.assertEqual(0, self.store.retry_pending_backups())

    def test_backup_conflict_is_visible(self):
        target = self.root / "backup" / self.meta["job_id"] / "Call.wav"
        target.parent.mkdir(parents=True)
        target.write_bytes(b"different")
        status, raw, _ = self.upload()
        self.assertEqual(201, status)
        self.assertEqual("backup_staging_failed", json.loads(raw)["backup"]["error"])
        self.assertEqual(b"different", target.read_bytes())
        self.store.fail(self.meta["job_id"], "test_terminal")
        failed = self.store.row(self.meta["job_id"])
        self.assertEqual(("pending", "not_available"),
                         (failed["audio_backup"], failed["result_backup"]))
        target.unlink()
        self.assertEqual(1, self.store.retry_pending_backups())
        self.assertEqual(self.audio, target.read_bytes())
        backed_up = self.store.row(self.meta["job_id"])
        self.assertEqual(("staged_locally", "not_available"),
                         (backed_up["audio_backup"], backed_up["result_backup"]))
        self.assertEqual(0, self.store.retry_pending_backups())

    def test_whisper_json_and_chunk_summary_cover_final_segment(self):
        output = self.root / "whisper.json"
        output.write_text(json.dumps({"transcription": [
            {"offsets": {"from": 0, "to": 1000}, "text": "opening"},
            {"offsets": {"from": 1000, "to": 2000}, "text": "final words"}]}), encoding="utf-8")
        segments = _segments(output)
        self.assertEqual("Unknown speaker", segments[0]["speaker"])
        self.assertEqual("final words", segments[-1]["text"])
        seen = []
        def fake_summary(_, content):
            seen.append(content)
            return "short note"
        with patch("vox_call_worker.pipeline._summary_request", side_effect=fake_summary):
            self.assertEqual("short note", _summarize({"summary_chunk_chars": 2000}, segments))
        self.assertIn("final words", "".join(seen))

    def test_optional_diarization_failure_keeps_unknown(self):
        segments = [{"start_ms": 0, "end_ms": 1000, "speaker": "Unknown speaker", "text": "hello"}]
        with patch("vox_call_worker.pipeline._run", side_effect=WorkerError("tool failed", 500)):
            result, warnings, model = _diarize({"diarization_command": ["missing", "{audio}", "{output}"]},
                                                 self.root / "test.wav", segments, self.root)
        self.assertEqual("Unknown speaker", result[0]["speaker"])
        self.assertEqual(["speaker_diarization_failed"], warnings)
        self.assertEqual("none", model)

    def test_diarization_aggregates_fragments_for_each_speaker(self):
        segments = [{"start_ms": 0, "end_ms": 5000,
                     "speaker": "Unknown speaker", "text": "hello"}]
        def fake_run(args, _timeout):
            output = Path(args[args.index("--output") + 1])
            output.write_text(json.dumps({"segments": [
                {"start_ms": 0, "end_ms": 2300, "speaker": "Speaker 1"},
                {"start_ms": 2300, "end_ms": 4500, "speaker": "Speaker 1"},
                {"start_ms": 4500, "end_ms": 5000, "speaker": "Speaker 2"},
            ]}), encoding="utf-8")
        with patch("vox_call_worker.pipeline._run", side_effect=fake_run):
            result, warnings, model = _diarize(
                {"diarization_command": ["helper", "--output", "{output}"]},
                self.root / "test.wav", segments, self.root)
        self.assertEqual("Speaker 1", result[0]["speaker"])
        self.assertEqual([], warnings)
        self.assertEqual("external_local", model)

    def test_production_whois_requires_stable_allowlisted_identity(self):
        config = {"local_only": False, "allowed_peer_ids": [], "tailscale_exe": "tailscale"}
        verifier = PeerVerifier(config)
        with self.assertRaises(WorkerError):
            verifier(("100.101.102.103", 1234))
        config["allowed_peer_ids"] = ["node-phone", "node-redmagic"]
        class Result:
            stdout = b'{"Node":{"StableID":"node-phone"}}'
        with patch("vox_call_worker.server.subprocess.run", return_value=Result()):
            self.assertEqual("node-phone", verifier(("100.101.102.103", 1234)))
        class RedMagic:
            stdout = b'{"Node":{"StableID":"node-redmagic"}}'
        with patch("vox_call_worker.server.subprocess.run", return_value=RedMagic()):
            self.assertEqual("node-redmagic", verifier(("100.101.102.104", 1234)))
        class Wrong:
            stdout = b'{"Node":{"StableID":"node-other"}}'
        with patch("vox_call_worker.server.subprocess.run", return_value=Wrong()):
            with self.assertRaises(WorkerError):
                verifier(("100.101.102.103", 1234))

    def test_cli_init_private_loopback_and_no_overwrite(self):
        target = self.root / "configuration" / "worker-config.json"
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, main(["--config", str(target), "init", "--loopback-test"]))
        config = load_config(target)
        self.assertTrue(config["local_only"])
        self.assertEqual(8766, config["port"])
        self.assertEqual(64, len(config["token"]))
        before = target.read_bytes()
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(1, main(["--config", str(target), "init", "--loopback-test"]))
        self.assertEqual(before, target.read_bytes())
        tools = self.root / "tools"
        tools.mkdir()
        binaries = []
        for name in ("ffmpeg.exe", "ffprobe.exe", "whisper-cli.exe", "model.bin"):
            item = tools / name
            item.write_bytes(b"fixture")
            binaries.append(item)
        backup = self.root / "configured-backup"
        backup.mkdir()
        diarization_python = tools / "python.exe"
        diarization_script = tools / "sherpa_helper.py"
        diarization_models = tools / "diarization-models"
        diarization_python.write_bytes(b"fixture")
        diarization_script.write_text("# fixture\n", encoding="utf-8")
        diarization_models.mkdir()
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, main(["--config", str(target), "configure",
                "--ffmpeg-exe", str(binaries[0]), "--ffprobe-exe", str(binaries[1]),
                "--whisper-exe", str(binaries[2]), "--whisper-model", str(binaries[3]),
                "--summary-model", "local-fixture", "--backup-dir", str(backup),
                "--diarization-python", str(diarization_python),
                "--diarization-script", str(diarization_script),
                "--diarization-model-dir", str(diarization_models),
                "--require-diarization",
                "--allow-phone-peer-id", "phone-redmagic",
                "--allow-phone-peer-id", "phone-pixel",
                "--no-whisper-gpu"]))
        configured = load_config(target)
        self.assertEqual(str(binaries[2].resolve()), configured["whisper_exe"])
        self.assertFalse(configured["whisper_use_gpu"])
        self.assertTrue(configured["require_diarization"])
        self.assertEqual(str(diarization_python.resolve()), configured["diarization_command"][0])
        self.assertEqual(str(diarization_models.resolve()), configured["diarization_command"][-1])
        self.assertEqual(["phone-pixel", "phone-redmagic"], configured["allowed_peer_ids"])
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, main(["--config", str(target), "configure",
                "--remove-phone-peer-id", "phone-pixel"]))
        self.assertEqual(["phone-redmagic"], load_config(target)["allowed_peer_ids"])

    def test_cli_diarization_configuration_is_atomic(self):
        target = self.root / "configuration" / "worker-config.json"
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, main(["--config", str(target), "init", "--loopback-test"]))
        before = target.read_bytes()
        helper = self.root / "helper.py"
        helper.write_text("# fixture\n", encoding="utf-8")
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(1, main(["--config", str(target), "configure",
                "--diarization-script", str(helper)]))
            self.assertEqual(1, main(["--config", str(target), "configure",
                "--require-diarization"]))
        self.assertEqual(before, target.read_bytes())

    def test_tailnet_binding_requires_live_self_address_and_stable_id(self):
        value = {"local_only": False, "listen": "100.101.102.103",
                 "desktop_peer_id": "node-desktop", "tailscale_exe": "tailscale"}
        class Result:
            stdout = json.dumps({"Self": {"ID": "node-desktop",
                                          "TailscaleIPs": ["100.101.102.103"]}}).encode()
        with patch("vox_call_worker.config.subprocess.run", return_value=Result()):
            validate_tailnet_binding(value)
        value["listen"] = "100.101.102.104"
        with patch("vox_call_worker.config.subprocess.run", return_value=Result()):
            with self.assertRaises(WorkerError):
                validate_tailnet_binding(value)

    def test_listener_closes_when_processor_fails(self):
        config = dict(self.config, data_dir=str(self.root / "fatal-data"), port=0)
        with patch("vox_call_worker.cli.run_loop", side_effect=WorkerError("fatal queue")), \
             contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaises(WorkerError):
                _serve(config)

    def test_job_id_newline_contract(self):
        self.assertEqual("3f8dd542d88ec7ea71989076ba52786a9c1d3f5537eb56d69fc09d1db6be866f",
                         job_id("123e4567-e89b-12d3-a456-426614174000", "a" * 64))

    def test_summary_can_explicitly_start_loopback_lmstudio(self):
        cli = self.root / "lms.exe"
        cli.write_bytes(b"fixture")
        class Response:
            def __enter__(self): return self
            def __exit__(self, *_): return False
            def read(self, _):
                return json_bytes({"choices": [{"message": {"content": "local summary"}}]})
        config = {"lmstudio_url": "http://127.0.0.1:1234/v1/chat/completions",
                  "summary_model": "fixture", "summary_ttl": 300,
                  "lmstudio_autostart_server": True, "lmstudio_cli": str(cli)}
        with patch("vox_call_worker.pipeline.urllib.request.urlopen",
                   side_effect=[urllib.error.URLError("offline"), Response()]), \
             patch("vox_call_worker.pipeline._run") as start:
            self.assertEqual("local summary", _summary_request(config, "fixture transcript"))
        self.assertIn("server", start.call_args.args[0])

    def test_pipeline_commits_only_after_local_asr_and_summary(self):
        self.assertEqual(201, self.upload()[0])
        row = self.store.claim()
        self.config.update({"ffprobe_exe": "ffprobe", "ffmpeg_exe": "ffmpeg",
                            "whisper_exe": "whisper-cli", "whisper_model": "model.bin",
                            "summary_model": "local-test"})
        class Probe:
            returncode = 0
            stdout = b"2.0\n"
        def fake_run(args, timeout):
            if "-oj" in args:
                prefix = args[args.index("-of") + 1]
                Path(prefix + ".json").write_text(json.dumps({"transcription": [
                    {"offsets": {"from": 0, "to": 2000}, "text": "call text"}]}), encoding="utf-8")
            else:
                Path(args[-1]).write_bytes(b"wav")
        warning = diagnostic("model_tokenizer_warning", "local-test", runtime_state="completed",
                             source="runtime_log")

        def summary_with_warning(_config, _content, *, diagnostic_callback=None):
            diagnostic_callback(warning)
            return "faithful summary"

        with patch("vox_call_worker.pipeline.subprocess.run", return_value=Probe()), \
             patch("vox_call_worker.pipeline._run", side_effect=fake_run), \
             patch("vox_call_worker.pipeline._summary_request", side_effect=summary_with_warning):
            process_one(self.store, row)
        self.assertEqual("complete", self.store.row(row["job_id"])["state"])
        result = json.loads((self.store.directory(row["job_id"]) / "result.transcript.json").read_text(encoding="utf-8"))
        self.assertEqual("Unknown speaker", result["segments"][0]["speaker"])
        self.assertEqual("faithful summary", result["summary"])
        self.assertEqual([warning], result["runtime_diagnostics"])
        self.assertEqual(warning, self.store.public(self.store.row(row["job_id"]))["diagnostic"])
        rendered = (self.store.directory(row["job_id"]) / "result.txt").read_text(encoding="utf-8")
        self.assertTrue(rendered.startswith(row["original_name"] + "\n\nDetailed call summary\n"))
        self.assertIn("\n\nFull transcript\n", rendered)
        self.assertEqual("staged_locally", self.store.row(row["job_id"])["result_backup"])


if __name__ == "__main__":
    unittest.main()
