"""Finite, local Windows watchdog for the two existing Vox desktop tasks.
SPDX-License-Identifier: GPL-3.0-or-later

Only Python's standard library is needed. No real credentials, model calls,
helper termination, or changes to either helper's configuration are performed.
"""
from __future__ import annotations

import argparse
import ctypes
from dataclasses import dataclass
from datetime import datetime, timezone
import http.client
import ipaddress
import json
import math
import os
from pathlib import Path
import shlex
import subprocess
import tempfile
import time


IDENTITIES = {
    "chat": ("Vox AI Chat Helper", "vox_chat", 8767, "AI Chat"),
    "transcripts": ("Vox Call Transcript Worker", "vox_call_worker", 8766, "Call transcripts"),
}
DETAILS = {
    "healthy": "The expected helper process and private HTTP server respond.",
    "task_missing": "The existing helper startup task is missing or disabled.",
    "unexpected_listener": "Another process owns the configured helper port.",
    "helper_unresponsive": "The helper did not respond within the check timeout.",
    "unexpected_http_response": "The helper returned an unexpected HTTP response or error.",
    "helper_not_listening": "The helper did not open its private port within the startup grace period.",
    "helper_start_failed": "Windows could not start the existing helper task.",
    "task_query_failed": "Windows task or listener status could not be checked.",
    "tailscale_unavailable": "Tailscale is unavailable or is not connected.",
    "tailscale_binding_changed": "The PC's Tailscale identity/address differs from the helper configuration.",
    "invalid_configuration": "The watchdog or helper configuration needs attention.",
}


class CheckError(Exception):
    def __init__(self, code: str):
        self.code = code if code in DETAILS else "task_query_failed"
        super().__init__(self.code)


@dataclass(frozen=True)
class Helper:
    key: str
    task_name: str
    module: str
    config_path: Path
    python_path: Path
    listen: str
    port: int
    desktop_peer_id: str
    tailscale_exe: Path


def read_json(path: Path, limit: int = 65536):
    with path.open("rb") as stream:
        raw = stream.read(limit + 1)
    if len(raw) > limit:
        raise ValueError()
    return json.loads(raw.decode("utf-8-sig"))


def load_helpers(config: dict) -> dict[str, Helper]:
    try:
        if (config.get("schema") != 1 or not isinstance(config.get("helpers"), dict)
                or set(config["helpers"]) not in ({"chat"}, set(IDENTITIES))):
            raise ValueError()
        helpers = {}
        for key in config["helpers"]:
            task, module, port, _ = IDENTITIES[key]
            entry = config["helpers"][key]
            config_path, python_path = Path(entry["config_path"]), Path(entry["python_path"])
            if (entry["task_name"] != task or entry["module"] != module
                    or not config_path.is_absolute() or not python_path.is_absolute()):
                raise ValueError()
            private = read_json(config_path)
            address = ipaddress.ip_address(private["listen"])
            tailscale = Path(private["tailscale_exe"])
            if (private.get("schema") != 1 or private.get("local_only") is not False
                    or private.get("port") != port or address.version != 4
                    or address not in ipaddress.ip_network("100.64.0.0/10")
                    or not isinstance(private.get("desktop_peer_id"), str)
                    or not private["desktop_peer_id"] or not tailscale.is_absolute()):
                raise ValueError()
            helpers[key] = Helper(key, task, module, config_path.resolve(), python_path.resolve(),
                                  str(address), port, private["desktop_peer_id"], tailscale.resolve())
        return helpers
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        raise CheckError("invalid_configuration") from None


def path_key(value) -> str:
    return os.path.normcase(os.path.abspath(str(value)))


def split_command_line(value: str) -> list[str]:
    if os.name != "nt":
        return shlex.split(value)
    from ctypes import wintypes
    shell = ctypes.WinDLL("shell32", use_last_error=True)
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    shell.CommandLineToArgvW.argtypes = [wintypes.LPCWSTR, ctypes.POINTER(ctypes.c_int)]
    shell.CommandLineToArgvW.restype = ctypes.POINTER(wintypes.LPWSTR)
    kernel.LocalFree.argtypes = [ctypes.c_void_p]
    kernel.LocalFree.restype = ctypes.c_void_p
    count = ctypes.c_int()
    arguments = shell.CommandLineToArgvW(value, ctypes.byref(count))
    if not arguments:
        raise ValueError()
    try:
        return [arguments[index] for index in range(count.value)]
    finally:
        kernel.LocalFree(ctypes.cast(arguments, ctypes.c_void_p))


def listener_owned(helper: Helper, listener: dict) -> bool:
    try:
        args = split_command_line(listener["command_line"])
        if (len(args) != 6 or path_key(args[0]) != path_key(helper.python_path)
                or args[1:4] != ["-m", helper.module, "--config"]
                or path_key(args[4]) != path_key(helper.config_path) or args[5] != "serve"):
            return False
        expected = {path_key(helper.python_path)}
        # A Windows virtual-environment launcher runs the base Python executable.
        venv_config = helper.python_path.parent.parent / "pyvenv.cfg"
        if venv_config.is_file():
            for line in venv_config.read_text(encoding="utf-8").splitlines():
                name, separator, value = line.partition("=")
                if separator and name.strip() == "home":
                    expected.add(path_key(Path(value.strip()) / helper.python_path.name))
        return path_key(listener["executable"]) in expected and int(listener["pid"]) > 0
    except (OSError, ValueError, KeyError, TypeError):
        return False


class WindowsBackend:
    def __init__(self, config_path: Path, *, probe_timeout: int = 10):
        self.config_path = config_path
        self.probe_timeout = probe_timeout
        self.host = Path(__file__).with_name("windows-host.ps1")
        self.powershell = Path(os.environ["SystemRoot"]) / "System32/WindowsPowerShell/v1.0/powershell.exe"

    def operation(self, operation: str, *arguments):
        command = [str(self.powershell), "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                   "-WindowStyle", "Hidden", "-File", str(self.host), "-Operation", operation]
        if operation != "Notify":
            command += ["-ConfigPath", str(self.config_path)]
        command += list(arguments)
        try:
            result = subprocess.run(command, capture_output=True, timeout=45, check=True,
                                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            if len(result.stdout) > 131072:
                raise ValueError()
            return json.loads(result.stdout.decode("utf-8-sig")) if result.stdout.strip() else None
        except (OSError, ValueError, subprocess.SubprocessError):
            raise CheckError("task_query_failed") from None

    def snapshot(self):
        value = self.operation("Snapshot")
        if not isinstance(value, dict) or not isinstance(value.get("tasks"), dict):
            raise CheckError("task_query_failed")
        return value

    def start(self, key):
        self.operation("Start", "-Helper", key)

    def preflight(self, helpers):
        checked = {}
        for helper in helpers.values():
            try:
                executable = str(helper.tailscale_exe)
                if executable not in checked:
                    result = subprocess.run([executable, "status", "--json"], capture_output=True,
                                            timeout=20, check=True,
                                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
                    if len(result.stdout) > 4 * 1024 * 1024:
                        raise ValueError()
                    checked[executable] = json.loads(result.stdout)
                status = checked[executable]
                if status.get("BackendState") != "Running":
                    raise CheckError("tailscale_unavailable")
                own = status.get("Self", {})
                if (own.get("ID") != helper.desktop_peer_id
                        or helper.listen not in own.get("TailscaleIPs", [])):
                    raise CheckError("tailscale_binding_changed")
            except (OSError, ValueError, AttributeError, TypeError, subprocess.SubprocessError):
                raise CheckError("tailscale_unavailable") from None

    def probe(self, helper, listener):
        connection = http.client.HTTPConnection(helper.listen, helper.port, timeout=self.probe_timeout)
        try:
            prefix = "voxchat" if helper.key == "chat" else "voxcall"
            # Deliberately invalid; no real credential is read or transmitted.
            # The expected rejection exercises the actual HTTP application while
            # preserving the rule that desktop self has no phone/data authority.
            connection.request("GET", f"/{prefix}/v1/health",
                               headers={"Authorization": "Bearer watchdog-invalid", "Connection": "close"})
            response = connection.getresponse()
            raw = response.read(4097)
            if len(raw) > 4096 or response.status != 401:
                raise CheckError("unexpected_http_response")
            expected = ({"error": "authorization_required"} if helper.key == "chat"
                        else {"schema": 1, "error": "Authorization required"})
            if json.loads(raw) != expected:
                raise CheckError("unexpected_http_response")
            return True
        except (OSError, TimeoutError, http.client.HTTPException):
            raise CheckError("helper_unresponsive") from None
        except (ValueError, UnicodeError):
            raise CheckError("unexpected_http_response") from None
        finally:
            connection.close()

    def notify(self, message, status_path):
        self.operation("Notify", "-StatusPath", str(status_path), "-Message", message)


def check_helpers(helpers, backend, *, wait_seconds=180, poll_seconds=10,
                  clock=time.monotonic, sleep=time.sleep):
    results = {key: {"ok": False, "code": "helper_not_listening", "started": False} for key in helpers}
    try:
        backend.preflight(helpers)
    except CheckError as error:
        return {key: {"ok": False, "code": error.code, "started": False} for key in helpers}
    except Exception:
        return {key: {"ok": False, "code": "tailscale_unavailable", "started": False} for key in helpers}
    pending = set(helpers)
    deadline = clock() + wait_seconds
    while pending:
        try:
            snapshot = backend.snapshot()
        except Exception:
            snapshot = None
        for key in sorted(pending):
            helper = helpers[key]
            result = results[key]
            if snapshot is None:
                result["code"] = "task_query_failed"
                continue
            task = snapshot["tasks"].get(key, {})
            if not task.get("exists") or task.get("state") == "Disabled":
                result["code"] = "task_missing"
                pending.remove(key)
                continue
            listeners = [item for item in snapshot.get("listeners", []) or []
                         if item.get("address") == helper.listen and item.get("port") == helper.port]
            if listeners:
                if len(listeners) != 1 or not listener_owned(helper, listeners[0]):
                    result["code"] = "unexpected_listener"
                    pending.remove(key)
                    continue
                try:
                    if backend.probe(helper, listeners[0]):
                        result.update(ok=True, code="healthy")
                        pending.remove(key)
                    else:
                        result["code"] = "helper_unresponsive"
                except CheckError as error:
                    result["code"] = error.code
                except Exception:
                    result["code"] = "helper_unresponsive"
            elif not result["started"] and task.get("state") not in {"Running", "Queued"}:
                # Invoke the installed task once. Existing tasks/helper instance
                # locks remain authoritative; no second custom serve command.
                try:
                    backend.start(key)
                    result["started"] = True
                except Exception:
                    result["code"] = "helper_start_failed"
                    pending.remove(key)
            else:
                result["code"] = "helper_not_listening"
        remaining = deadline - clock()
        if not pending or remaining <= 0:
            break
        sleep(min(poll_seconds, remaining))
    return results


def atomic_text(path: Path, text: str):
    descriptor, temporary = tempfile.mkstemp(prefix=".watchdog-", dir=path.parent)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as stream:
            stream.write(text)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
    finally:
        Path(temporary).unlink(missing_ok=True)


def update_incident(state_dir, results, notify, *, now=None, reminder_hours=24):
    now = now or datetime.now(timezone.utc)
    state_dir = Path(state_dir)
    previous_path = state_dir / "state.json"
    try:
        previous = read_json(previous_path)
    except (OSError, ValueError):
        previous = {}
    if not isinstance(previous, dict):
        previous = {}
    last_notified = previous.get("last_notified", 0)
    if (type(last_notified) not in (int, float) or not math.isfinite(last_notified)
            or last_notified < 0):
        previous = {}
    failures = {key: result["code"] for key, result in results.items() if not result["ok"]}
    fingerprint = json.dumps(failures, sort_keys=True)
    lines = ["Vox Desktop Helper Watchdog", "Last check: " + now.astimezone().isoformat(timespec="seconds"), ""]
    for key, result in sorted(results.items()):
        lines.append(IDENTITIES[key][3] + ": " + ("OK" if result["ok"] else "ATTENTION"))
        lines.append(result["code"] + ": " + DETAILS[result["code"]])
        if result["started"]:
            lines.append("This check requested a start through the existing Windows helper task.")
        lines.append("")
    lines += ["Checks cover Tailscale binding, helper process ownership, and local HTTP responsiveness.",
              "Phone access, model answers, and individual recording results are separate checks.",
              "Running helpers are never killed or restarted by the watchdog."]
    status_path = state_dir / "status.txt"
    atomic_text(status_path, "\n".join(lines) + "\n")
    state = {"checked_at": now.timestamp(), "failures": failures, "fingerprint": fingerprint,
             "last_notified": previous.get("last_notified", 0) if failures else 0}
    due = bool(failures) and (previous.get("fingerprint") != fingerprint
                              or now.timestamp() - state["last_notified"] >= reminder_hours * 3600)
    atomic_text(previous_path, json.dumps(state, sort_keys=True) + "\n")
    history = state_dir / "history.jsonl"
    if history.exists() and history.stat().st_size > 262144:
        os.replace(history, state_dir / "history.previous.jsonl")
    with history.open("a", encoding="utf-8") as stream:
        stream.write(json.dumps({"at": now.isoformat(), "results": results}, sort_keys=True) + "\n")
    if due:
        names = ", ".join(IDENTITIES[key][3] for key in sorted(failures))
        try:
            notify(names + " needs attention.", status_path)
            state["last_notified"] = now.timestamp()
            atomic_text(previous_path, json.dumps(state, sort_keys=True) + "\n")
        except Exception:
            # A persistent report remains available. Retry notice next cycle.
            state["last_notified"] = 0
            atomic_text(previous_path, json.dumps(state, sort_keys=True) + "\n")
    return bool(failures)


class WatchdogLock:
    def __init__(self, path):
        self.path = Path(path)
        self.stream = None

    def acquire(self):
        stream = self.path.open("a+b")
        stream.seek(0, os.SEEK_END)
        if stream.tell() == 0:
            stream.write(b"0")
            stream.flush()
        stream.seek(0)
        try:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            stream.close()
            return False
        self.stream = stream
        return True

    def release(self):
        if self.stream:
            self.stream.close()
            self.stream = None


def main(argv=None):
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", type=Path, required=True)
    args = parser.parse_args(argv)
    lock = None
    try:
        if os.name != "nt":
            raise ValueError()
        config_path = args.config.resolve(strict=True)
        config = read_json(config_path)
        state_dir = Path(config["state_dir"])
        if not state_dir.is_absolute() or not state_dir.is_dir():
            raise ValueError()
        lock = WatchdogLock(state_dir / "watchdog.lock")
        if not lock.acquire():
            return 0
        wait = config.get("startup_wait_seconds", 180)
        interval = config.get("poll_seconds", 10)
        timeout = config.get("probe_timeout_seconds", 10)
        reminder = config.get("reminder_hours", 24)
        if (type(wait) is not int or not 10 <= wait <= 300
                or type(interval) is not int or not 1 <= interval <= 30
                or type(timeout) is not int or not 1 <= timeout <= 30
                or type(reminder) is not int or not 1 <= reminder <= 168):
            raise ValueError()
        backend = WindowsBackend(config_path, probe_timeout=timeout)
        try:
            helpers = load_helpers(config)
            results = check_helpers(helpers, backend, wait_seconds=wait, poll_seconds=interval)
        except CheckError as error:
            requested = config.get("helpers")
            keys = {"chat"} | ({"transcripts"} if isinstance(requested, dict) and "transcripts" in requested else set())
            results = {key: {"ok": False, "code": error.code, "started": False}
                       for key in keys}
        return 1 if update_incident(state_dir, results, backend.notify, reminder_hours=reminder) else 0
    except Exception:
        # The PowerShell parent supplies a desktop notice for bootstrap failure.
        # Never emit exception text: helper configs can contain private values.
        return 2
    finally:
        if lock:
            lock.release()


if __name__ == "__main__":
    raise SystemExit(main())
