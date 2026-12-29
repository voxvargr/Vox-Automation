"""Host-independent watchdog recovery and incident regressions.

All service operations use an injected fake backend; these tests never operate
the real scheduled tasks or inference services.
"""
from __future__ import annotations

import copy
from contextlib import contextmanager
from dataclasses import replace
import datetime as dt
import importlib.util
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import sys
import subprocess
import tempfile
import threading
import time
import unittest
from unittest import mock


MODULE_PATH = Path(__file__).resolve().parents[1] / "watchdog.py"
SPEC = importlib.util.spec_from_file_location("vox_desktop_watchdog", MODULE_PATH)
watchdog = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = watchdog
SPEC.loader.exec_module(watchdog)


class FakeClock:
    def __init__(self):
        self.value = 0.0

    def __call__(self):
        return self.value

    def sleep(self, seconds):
        self.value += seconds


def helpers():
    root = Path(tempfile.gettempdir()).resolve() / "vox-watchdog-fixture"
    return {
        "chat": watchdog.Helper(
            "chat", "Vox AI Chat Helper", "vox_chat", root / "chat.json",
            Path(sys.executable).resolve(), "100.89.1.2", 8767,
            "n-desktop", Path(sys.executable).resolve(),
        ),
        "transcripts": watchdog.Helper(
            "transcripts", "Vox Call Transcript Worker", "vox_call_worker",
            root / "worker.json", Path(sys.executable).resolve(),
            "100.89.1.2", 8766, "n-desktop", Path(sys.executable).resolve(),
        ),
    }


def listener(helper, pid=100):
    return {
        "address": helper.listen,
        "port": helper.port,
        "pid": pid,
        "executable": str(helper.python_path),
        "command_line": f'"{helper.python_path}" -m {helper.module} --config "{helper.config_path}" serve',
    }


def snapshot(hs, *, missing=(), stopped=(), listeners=("chat", "transcripts")):
    return {
        "tasks": {
            key: {"exists": key not in missing, "state": "Ready" if key in stopped else "Running"}
            for key in hs
        },
        "listeners": [listener(hs[key], 100 + index) for index, key in enumerate(listeners)],
    }


class FakeBackend:
    def __init__(self, snapshots, probes=None, *, preflight_error=None, start_error=None):
        self.snapshots = snapshots
        self.probes = probes or {}
        self.preflight_error = preflight_error
        self.start_error = start_error
        self.starts = []
        self.probe_calls = []
        self.snapshot_calls = 0
        self.preflight_calls = 0

    def preflight(self, hs):
        self.preflight_calls += 1
        if self.preflight_error:
            raise self.preflight_error

    def snapshot(self):
        index = min(self.snapshot_calls, len(self.snapshots) - 1)
        self.snapshot_calls += 1
        value = self.snapshots[index]
        if isinstance(value, Exception):
            raise value
        return copy.deepcopy(value)

    def start(self, key):
        self.starts.append(key)
        if self.start_error:
            raise self.start_error

    def probe(self, helper, bound):
        self.probe_calls.append(helper.key)
        value = self.probes.get(helper.key, True)
        if isinstance(value, list):
            value = value.pop(0) if len(value) > 1 else value[0]
        if isinstance(value, Exception):
            raise value
        return value


class RecoveryTests(unittest.TestCase):
    def setUp(self):
        self.hs = helpers()
        self.clock = FakeClock()
        self.owned = mock.patch.object(watchdog, "listener_owned", return_value=True)
        self.owned.start()
        self.addCleanup(self.owned.stop)

    def run_check(self, backend, **kwargs):
        return watchdog.check_helpers(
            self.hs, backend, wait_seconds=20, poll_seconds=5,
            clock=self.clock, sleep=self.clock.sleep, **kwargs,
        )

    def test_healthy_helpers_are_probed_without_starting_any_task(self):
        backend = FakeBackend([snapshot(self.hs)])
        results = self.run_check(backend)
        self.assertEqual([], backend.starts)
        self.assertEqual({"chat", "transcripts"}, set(backend.probe_calls))
        self.assertTrue(all(row["ok"] and row["code"] == "healthy" for row in results.values()))
        self.assertTrue(all(not row["started"] for row in results.values()))

    def test_stopped_helper_starts_once_then_waits_until_listener_is_healthy(self):
        backend = FakeBackend([
            snapshot(self.hs, stopped=("chat",), listeners=("transcripts",)),
            snapshot(self.hs, listeners=("transcripts",)),
            snapshot(self.hs),
        ])
        results = self.run_check(backend)
        self.assertEqual(["chat"], backend.starts)
        self.assertTrue(results["chat"]["ok"])
        self.assertTrue(results["chat"]["started"])
        self.assertGreater(self.clock.value, 0)

    def test_running_task_receives_startup_grace_without_duplicate_start(self):
        backend = FakeBackend([
            snapshot(self.hs, listeners=("transcripts",)),
            snapshot(self.hs),
        ])
        results = self.run_check(backend)
        self.assertEqual([], backend.starts)
        self.assertTrue(results["chat"]["ok"])
        self.assertFalse(results["chat"]["started"])

    def test_running_task_that_never_listens_fails_after_bounded_grace(self):
        backend = FakeBackend([snapshot(self.hs, listeners=("transcripts",))])
        results = self.run_check(backend)
        self.assertEqual([], backend.starts)
        self.assertFalse(results["chat"]["ok"])
        self.assertEqual("helper_not_listening", results["chat"]["code"])
        self.assertLessEqual(self.clock.value, 25)

    def test_wrong_listener_never_triggers_duplicate_service_start(self):
        backend = FakeBackend([snapshot(self.hs, stopped=("chat",))])
        with mock.patch.object(watchdog, "listener_owned", side_effect=lambda helper, bound: helper.key != "chat"):
            results = self.run_check(backend)
        self.assertEqual([], backend.starts)
        self.assertFalse(results["chat"]["ok"])
        self.assertEqual("unexpected_listener", results["chat"]["code"])
        self.assertTrue(results["transcripts"]["ok"])

    def test_missing_task_fails_even_when_listener_exists(self):
        backend = FakeBackend([snapshot(self.hs, missing=("chat",))])
        results = self.run_check(backend)
        self.assertEqual([], backend.starts)
        self.assertEqual("task_missing", results["chat"]["code"])
        self.assertFalse(results["chat"]["ok"])

    def test_start_failure_is_reported_without_repeated_start_attempts(self):
        backend = FakeBackend(
            [snapshot(self.hs, stopped=("chat",), listeners=("transcripts",))],
            start_error=watchdog.CheckError("task_query_failed"),
        )
        results = self.run_check(backend)
        self.assertEqual(["chat"], backend.starts)
        self.assertEqual("helper_start_failed", results["chat"]["code"])
        self.assertFalse(results["chat"]["ok"])
        self.assertNotIn("private scheduler detail", json.dumps(results))

    def test_unresponsive_listener_is_retried_but_never_killed_or_restarted(self):
        backend = FakeBackend([snapshot(self.hs)], {"chat": False})
        results = self.run_check(backend)
        self.assertEqual([], backend.starts)
        self.assertFalse(results["chat"]["ok"])
        self.assertEqual("helper_unresponsive", results["chat"]["code"])
        self.assertGreater(backend.probe_calls.count("chat"), 1)

    def test_transient_probe_failure_recovers_during_grace(self):
        backend = FakeBackend([snapshot(self.hs)], {"chat": [False, True]})
        results = self.run_check(backend)
        self.assertTrue(results["chat"]["ok"])
        self.assertEqual([], backend.starts)

    def test_probe_error_preserves_allowlisted_failure_code_after_grace(self):
        backend = FakeBackend([snapshot(self.hs)], {"chat": watchdog.CheckError("helper_unresponsive")})
        results = self.run_check(backend)
        self.assertFalse(results["chat"]["ok"])
        self.assertEqual("helper_unresponsive", results["chat"]["code"])
        self.assertEqual([], backend.starts)

    def test_failed_tailnet_preflight_prevents_all_launches(self):
        backend = FakeBackend(
            [snapshot(self.hs, stopped=("chat", "transcripts"), listeners=())],
            preflight_error=watchdog.CheckError("tailscale_unavailable"),
        )
        results = self.run_check(backend)
        self.assertEqual([], backend.starts)
        self.assertEqual(0, backend.snapshot_calls)
        self.assertTrue(all(not row["ok"] and row["code"] == "tailscale_unavailable" for row in results.values()))

    def test_snapshot_failure_retries_then_reports_query_failure(self):
        backend = FakeBackend([watchdog.CheckError("task_query_failed")])
        results = self.run_check(backend)
        self.assertEqual([], backend.starts)
        self.assertGreater(backend.snapshot_calls, 1)
        self.assertTrue(all(not row["ok"] and row["code"] == "task_query_failed" for row in results.values()))
        self.assertNotIn("private host detail", json.dumps(results))

    def test_snapshot_failure_can_recover_without_unnecessary_launch(self):
        backend = FakeBackend([watchdog.CheckError("task_query_failed"), snapshot(self.hs)])
        results = self.run_check(backend)
        self.assertTrue(all(row["ok"] for row in results.values()))
        self.assertEqual([], backend.starts)


class IncidentTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.notices = []
        self.now = dt.datetime(2026, 12, 4, 14, 0, tzinfo=dt.timezone.utc)

    def notify(self, message, status_path):
        self.notices.append((message, Path(status_path)))

    def rows(self, chat="healthy", transcripts="healthy"):
        return {
            "chat": {"ok": chat == "healthy", "code": chat, "started": False},
            "transcripts": {"ok": transcripts == "healthy", "code": transcripts, "started": False},
        }

    def update(self, rows, *, hours=0):
        return watchdog.update_incident(
            self.root, rows, self.notify,
            now=self.now + dt.timedelta(hours=hours), reminder_hours=24,
        )

    def test_healthy_cycle_writes_status_without_notifying(self):
        self.assertFalse(self.update(self.rows()))
        self.assertEqual([], self.notices)
        self.assertTrue((self.root / "status.txt").is_file())
        self.assertTrue((self.root / "state.json").is_file())

    def test_failure_notifies_once_then_suppresses_unchanged_hourly_incident(self):
        rows = self.rows(chat="helper_not_listening")
        self.assertTrue(self.update(rows))
        self.assertTrue(self.update(rows, hours=1))
        self.assertEqual(1, len(self.notices))
        self.assertEqual(self.root / "status.txt", self.notices[0][1])

    def test_changed_failure_and_daily_reminder_notify(self):
        self.update(self.rows(chat="helper_not_listening"))
        self.update(self.rows(chat="helper_unresponsive"), hours=1)
        self.update(self.rows(chat="helper_unresponsive"), hours=25)
        self.assertEqual(3, len(self.notices))

    def test_recovery_clears_suppression_for_a_later_same_failure(self):
        bad = self.rows(chat="helper_not_listening")
        self.update(bad)
        self.assertFalse(self.update(self.rows(), hours=1))
        self.assertTrue(self.update(bad, hours=2))
        self.assertEqual(2, len(self.notices))

    def test_notification_failure_does_not_erase_durable_status(self):
        def broken_notice(message, status_path):
            raise watchdog.CheckError("task_query_failed")

        try:
            watchdog.update_incident(
                self.root, self.rows(chat="helper_not_listening"), broken_notice, now=self.now,
            )
        except RuntimeError:
            pass
        self.assertTrue((self.root / "status.txt").is_file())
        self.assertIn("AI Chat: ATTENTION", (self.root / "status.txt").read_text(encoding="utf-8"))
        self.assertIn(watchdog.DETAILS["helper_not_listening"], (self.root / "status.txt").read_text(encoding="utf-8"))
        saved = json.loads((self.root / "state.json").read_text(encoding="utf-8"))
        self.assertEqual(0, saved["last_notified"])

    def test_failed_desktop_notice_is_retried_next_cycle(self):
        rows = self.rows(chat="helper_not_listening")
        watchdog.update_incident(
            self.root, rows, mock.Mock(side_effect=watchdog.CheckError("task_query_failed")), now=self.now,
        )
        self.update(rows, hours=1)
        self.assertEqual(1, len(self.notices))

    def test_corrupt_previous_incident_shape_or_timestamp_is_rebuilt(self):
        rows = self.rows(chat="helper_not_listening")
        fingerprint = json.dumps({"chat": "helper_not_listening"}, sort_keys=True)
        corrupt_states = [[], "invalid state"] + [
            {"fingerprint": fingerprint, "last_notified": value}
            for value in ("not a timestamp", float("nan"), -1, True)
        ]
        for previous in corrupt_states:
            with self.subTest(previous=repr(previous)):
                self.notices.clear()
                (self.root / "state.json").write_text(json.dumps(previous), encoding="utf-8")
                self.assertTrue(self.update(rows))
                self.assertEqual(1, len(self.notices))
                saved = json.loads((self.root / "state.json").read_text(encoding="utf-8"))
                self.assertEqual(fingerprint, saved["fingerprint"])
                self.assertEqual(self.now.timestamp(), saved["last_notified"])
                self.assertIn("AI Chat: ATTENTION", (self.root / "status.txt").read_text(encoding="utf-8"))


class ListenerOwnershipTests(unittest.TestCase):
    def test_exact_helper_process_and_configuration_are_required(self):
        helper = helpers()["chat"]
        bound = listener(helper)
        self.assertTrue(watchdog.listener_owned(helper, bound))
        for command in (
            f'"{helper.python_path}" -m unrelated --config "{helper.config_path}" serve',
            f'"{helper.python_path}" -m {helper.module} --config "{helper.config_path}.other" serve',
            f'"{helper.python_path}" -m {helper.module} --config "{helper.config_path}" serve extra',
        ):
            with self.subTest(command=command):
                altered = dict(bound, command_line=command)
                self.assertFalse(watchdog.listener_owned(helper, altered))
        self.assertFalse(watchdog.listener_owned(helper, dict(bound, pid=0)))
        self.assertFalse(watchdog.listener_owned(helper, dict(bound, executable=str(helper.python_path) + ".other")))

    def test_windows_venv_launcher_can_own_listener_through_its_base_python(self):
        with tempfile.TemporaryDirectory(prefix="vox watchdog space ") as directory:
            root = Path(directory).resolve()
            venv = root / "venv"
            (venv / "Scripts").mkdir(parents=True)
            base = root / "base python"
            base.mkdir()
            (venv / "pyvenv.cfg").write_text("home = " + str(base) + "\n", encoding="utf-8")
            helper = replace(helpers()["chat"], python_path=venv / "Scripts" / "python.exe")
            bound = listener(helper)
            bound["executable"] = str(base / "python.exe")
            self.assertTrue(watchdog.listener_owned(helper, bound))
            bound["command_line"] = subprocess.list2cmdline([
                str(base / "python.exe"), "-m", helper.module, "--config", str(helper.config_path), "serve",
            ])
            self.assertFalse(watchdog.listener_owned(helper, bound))


class HttpProbeTests(unittest.TestCase):
    def setUp(self):
        self.helper = helpers()["chat"]
        with mock.patch.dict(os.environ, {"SystemRoot": os.environ.get("SystemRoot", "C:/Windows")}):
            self.backend = watchdog.WindowsBackend(Path("unused"), probe_timeout=7)

    def probe(self, status, body):
        response = mock.Mock(status=status)
        response.read.return_value = body
        connection = mock.Mock()
        connection.getresponse.return_value = response
        with mock.patch.object(watchdog.http.client, "HTTPConnection", return_value=connection) as factory:
            result = self.backend.probe(self.helper, listener(self.helper))
        return result, factory, connection, response

    def test_expected_denial_checks_application_without_transmitting_private_token(self):
        ok, factory, connection, response = self.probe(401, b'{"error":"authorization_required"}')
        self.assertTrue(ok)
        self.assertEqual(7, factory.call_args.kwargs["timeout"])
        self.assertEqual("Bearer watchdog-invalid", connection.request.call_args.kwargs["headers"]["Authorization"])
        self.assertEqual("/voxchat/v1/health", connection.request.call_args.args[1])
        response.read.assert_called_once_with(4097)
        connection.close.assert_called_once()

    def test_wrong_status_wrong_body_and_oversized_response_fail(self):
        for status, body in (
            (500, b'{"error":"authorization_required"}'),
            (403, b'{"error":"peer_verification_failed"}'),
            (401, b'{"error":"different service"}'),
            (401, b'not json'),
            (401, b'x' * 4097),
        ):
            with self.subTest(status=status, body=body[:30]):
                with self.assertRaises(watchdog.CheckError) as raised:
                    self.probe(status, body)
                self.assertEqual("unexpected_http_response", raised.exception.code)

    def test_network_timeout_is_reported_and_connection_is_closed(self):
        connection = mock.Mock()
        connection.request.side_effect = TimeoutError()
        with mock.patch.object(watchdog.http.client, "HTTPConnection", return_value=connection):
            with self.assertRaises(watchdog.CheckError) as raised:
                self.backend.probe(self.helper, listener(self.helper))
        self.assertEqual("helper_unresponsive", raised.exception.code)
        connection.close.assert_called_once()


@contextmanager
def local_http_fixture(*, status=401, body=b'{"error":"authorization_required"}', delay=0):
    """An ephemeral loopback server, never an actual helper or private listener."""
    requests = []

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def do_GET(self):
            requests.append({"path": self.path, "authorization": self.headers.get("Authorization")})
            if delay:
                time.sleep(delay)
            try:
                self.send_response(status)
                self.send_header("Content-Length", str(len(body)))
                if status == 302:
                    self.send_header("Location", "/must-not-follow")
                self.end_headers()
                self.wfile.write(body)
            except (BrokenPipeError, ConnectionResetError):
                pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.daemon_threads = True
    worker = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
    worker.start()
    try:
        yield server.server_address[1], requests
    finally:
        server.shutdown()
        server.server_close()
        worker.join(timeout=2)


class LocalHttpProbeTests(unittest.TestCase):
    def backend(self, timeout=1):
        with mock.patch.dict(os.environ, {"SystemRoot": os.environ.get("SystemRoot", "C:/Windows")}):
            return watchdog.WindowsBackend(Path("unused"), probe_timeout=timeout)

    def helper(self, port, key="chat"):
        return replace(helpers()[key], listen="127.0.0.1", port=port)

    def test_real_local_response_uses_invalid_probe_credential_and_ignores_proxy_environment(self):
        with local_http_fixture() as (port, requests):
            helper = self.helper(port)
            with mock.patch.dict(os.environ, {"HTTP_PROXY": "http://127.0.0.1:1", "http_proxy": "http://127.0.0.1:1"}):
                self.assertTrue(self.backend().probe(helper, listener(helper)))
            self.assertEqual([{"path": "/voxchat/v1/health", "authorization": "Bearer watchdog-invalid"}], requests)

    def test_real_worker_response_requires_its_distinct_error_shape(self):
        with local_http_fixture(body=b'{"schema":1,"error":"Authorization required"}') as (port, requests):
            helper = self.helper(port, "transcripts")
            self.assertTrue(self.backend().probe(helper, listener(helper)))
            self.assertEqual("/voxcall/v1/health", requests[0]["path"])

    def test_real_http_errors_redirect_and_oversized_body_are_rejected(self):
        for status, body in ((500, b'{}'), (302, b''), (401, b'x' * 4097)):
            with self.subTest(status=status, size=len(body)):
                with local_http_fixture(status=status, body=body) as (port, requests):
                    helper = self.helper(port)
                    with self.assertRaises(watchdog.CheckError) as raised:
                        self.backend().probe(helper, listener(helper))
                    self.assertEqual("unexpected_http_response", raised.exception.code)
                    self.assertEqual(1, len(requests))

    def test_real_slow_server_is_bounded_by_probe_timeout(self):
        with local_http_fixture(delay=0.2) as (port, requests):
            helper = self.helper(port)
            started = time.monotonic()
            with self.assertRaises(watchdog.CheckError) as raised:
                self.backend(timeout=0.03).probe(helper, listener(helper))
            self.assertEqual("helper_unresponsive", raised.exception.code)
            self.assertLess(time.monotonic() - started, 1)


class LockTests(unittest.TestCase):
    def test_second_instance_is_excluded_until_owner_releases_lock(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "watchdog.lock"
            first = watchdog.WatchdogLock(path)
            second = watchdog.WatchdogLock(path)
            try:
                self.assertTrue(first.acquire())
                self.assertFalse(second.acquire())
                first.release()
                self.assertTrue(second.acquire())
            finally:
                first.release()
                second.release()


class ConfigurationTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        self.private = {}
        self.config = {
            "schema": 1,
            "state_dir": str(self.root / "state"),
            "startup_wait_seconds": 180,
            "probe_timeout_seconds": 10,
            "poll_seconds": 10,
            "reminder_hours": 24,
            "helpers": {},
        }
        for key, port, module, task in (
            ("chat", 8767, "vox_chat", "Vox AI Chat Helper"),
            ("transcripts", 8766, "vox_call_worker", "Vox Call Transcript Worker"),
        ):
            private_path = self.root / (key + ".json")
            private = {
                "schema": 1,
                "local_only": False,
                "listen": "100.89.1.2",
                "port": port,
                "desktop_peer_id": "n-desktop",
                "tailscale_exe": str(Path(sys.executable).resolve()),
                "token": "private-test-token-must-not-escape",
            }
            self.private[key] = private
            private_path.write_text(json.dumps(private), encoding="utf-8")
            self.config["helpers"][key] = {
                "task_name": task,
                "module": module,
                "config_path": str(private_path),
                "python_path": str(Path(sys.executable).resolve()),
            }

    def write_private(self, key):
        path = Path(self.config["helpers"][key]["config_path"])
        path.write_text(json.dumps(self.private[key]), encoding="utf-8")

    def assert_invalid(self):
        with self.assertRaises(watchdog.CheckError) as raised:
            watchdog.load_helpers(self.config)
        self.assertIn("invalid_configuration", str(raised.exception))
        self.assertNotIn("private-test-token", str(raised.exception))

    def test_valid_private_configs_load_only_connection_metadata(self):
        loaded = watchdog.load_helpers(self.config)
        self.assertEqual({"chat", "transcripts"}, set(loaded))
        self.assertEqual(8767, loaded["chat"].port)
        self.assertEqual(8766, loaded["transcripts"].port)
        self.assertEqual("n-desktop", loaded["chat"].desktop_peer_id)
        self.assertNotIn("private-test-token", repr(loaded))
        self.assertFalse(hasattr(loaded["chat"], "token"))

    def test_public_loopback_and_lan_listener_addresses_are_rejected(self):
        for address in ("127.0.0.1", "0.0.0.0", "192.168.1.2", "8.8.8.8", "100.63.255.255", "100.128.0.0"):
            with self.subTest(address=address):
                self.private["chat"]["listen"] = address
                self.write_private("chat")
                self.assert_invalid()

    def test_fixed_ports_and_production_mode_are_required(self):
        for field, value in (("port", 8766), ("local_only", True), ("local_only", "false"), ("desktop_peer_id", "")):
            with self.subTest(field=field, value=value):
                original = self.private["chat"][field]
                self.private["chat"][field] = value
                self.write_private("chat")
                self.assert_invalid()
                self.private["chat"][field] = original
                self.write_private("chat")

    def test_relative_interpreter_and_tailscale_executable_are_rejected(self):
        original = self.config["helpers"]["chat"]["python_path"]
        self.config["helpers"]["chat"]["python_path"] = "python.exe"
        self.assert_invalid()
        self.config["helpers"]["chat"]["python_path"] = original
        self.private["chat"]["tailscale_exe"] = "tailscale.exe"
        self.write_private("chat")
        self.assert_invalid()

    def test_unexpected_helper_module_or_task_cannot_change_launch_target(self):
        for field, value in (("module", "other_module"), ("task_name", "Unrelated task")):
            with self.subTest(field=field):
                original = self.config["helpers"]["chat"][field]
                self.config["helpers"]["chat"][field] = value
                self.assert_invalid()
                self.config["helpers"]["chat"][field] = original

    def test_missing_helper_is_rejected(self):
        del self.config["helpers"]["chat"]
        self.assert_invalid()

    def test_retired_transcripts_need_no_private_worker_configuration(self):
        worker_path = Path(self.config["helpers"].pop("transcripts")["config_path"])
        worker_path.unlink()
        loaded = watchdog.load_helpers(self.config)
        self.assertEqual({"chat"}, set(loaded))
        backend = FakeBackend([snapshot(loaded, listeners=("chat",))])
        results = watchdog.check_helpers(loaded, backend)
        self.assertEqual({"chat"}, set(results))
        self.assertTrue(results["chat"]["ok"])
        self.assertEqual([], backend.starts)
        self.assertEqual(["chat"], backend.probe_calls)

    def test_empty_or_unknown_helper_selections_are_rejected(self):
        for selected in ({}, {"other": self.config["helpers"]["chat"]}):
            with self.subTest(selected=list(selected)):
                altered = dict(self.config, helpers=selected)
                with self.assertRaises(watchdog.CheckError):
                    watchdog.load_helpers(altered)

    def test_malformed_private_json_does_not_expose_its_contents(self):
        path = Path(self.config["helpers"]["chat"]["config_path"])
        path.write_text('{"token":"private-test-token-must-not-escape",', encoding="utf-8")
        self.assert_invalid()

    def test_invalid_selection_main_reports_failure_without_reviving_retired_helper(self):
        state = Path(self.config["state_dir"])
        state.mkdir()
        path = self.root / "watchdog.json"
        for selected in ({}, {"unknown": {}}):
            with self.subTest(selected=selected):
                path.write_text(json.dumps(dict(self.config, helpers=selected)), encoding="utf-8")
                backend = mock.Mock()
                portable_os = mock.Mock(wraps=os)
                portable_os.name = "nt"
                with mock.patch.object(watchdog, "os", portable_os), \
                        mock.patch.object(watchdog, "WatchdogLock") as lock, \
                        mock.patch.object(watchdog, "WindowsBackend", return_value=backend):
                    lock.return_value.acquire.return_value = True
                    self.assertEqual(1, watchdog.main(["--config", str(path)]))
                backend.start.assert_not_called()
                backend.snapshot.assert_not_called()
                report = (state / "status.txt").read_text(encoding="utf-8")
                self.assertIn("invalid_configuration", report)
                self.assertNotIn("Call transcripts", report)


if __name__ == "__main__":
    unittest.main()
