"""Explicit setup, service and conservative reservation recovery.

SPDX-License-Identifier: GPL-3.0-or-later.
"""
from __future__ import annotations

import argparse
import ctypes
import json
import os
import secrets
import sqlite3
from pathlib import Path

from aiohttp import web

from .common import ChatError, json_bytes
from .config import configure_auth, default_lock, load_config, protect, validate_config, validate_tailnet_binding
from .server import create_app
from .process_lock import FileMutex
from .prompts import PromptSettings


def process_exists(pid: int) -> bool:
    if pid <= 0:
        return True
    if os.name == "nt":
        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.OpenProcess.argtypes = [ctypes.c_uint32, ctypes.c_int, ctypes.c_uint32]
        kernel.OpenProcess.restype = ctypes.c_void_p
        kernel.CloseHandle.argtypes = [ctypes.c_void_p]
        handle = kernel.OpenProcess(0x1000, False, pid)
        if not handle:
            return ctypes.get_last_error() != 87  # Access denied is an occupied, unproven identity.
        code = ctypes.c_uint32()
        kernel.GetExitCodeProcess.argtypes = [ctypes.c_void_p, ctypes.POINTER(ctypes.c_uint32)]
        try:
            return not kernel.GetExitCodeProcess(handle, ctypes.byref(code)) or code.value == 259
        finally:
            kernel.CloseHandle(handle)
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True


def reservation_info(config: dict) -> dict:
    path = Path(config["coordination_lock"])
    if not path.exists():
        return {"occupied": False}
    try:
        if path.stat().st_size > 65536:
            raise ValueError()
        value = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(value, dict):
            raise ValueError()
        return {"occupied": True, **{k: value[k] for k in (
            "owner", "purpose", "created_utc", "helper_pid", "run_id", "data_dir") if k in value}}
    except (OSError, ValueError):
        return {"occupied": True, "error": "reservation_unreadable"}


def recover_reservation(config: dict, confirmed: bool) -> dict:
    if not confirmed:
        raise ChatError("confirm_runtime_idle_required")
    mutex = FileMutex(Path(config["data_dir"]) / "helper-instance.lock")
    if not mutex.acquire():
        raise ChatError("helper_still_running_or_unverified")
    try:
        return _recover_reserved(config)
    finally:
        mutex.release()


def _recover_reserved(config: dict) -> dict:
    lock = Path(config["coordination_lock"])
    try:
        marker_bytes = lock.read_bytes()
        value = json.loads(marker_bytes)
    except (OSError, ValueError) as exc:
        raise ChatError("reservation_unreadable") from exc
    owner = value.get("owner", "")
    if (not isinstance(owner, str) or not owner.startswith("vox-chat:") or
            value.get("data_dir") != str(Path(config["data_dir"]).resolve())):
        raise ChatError("foreign_reservation_refused")
    if type(value.get("helper_pid")) is not int or process_exists(value["helper_pid"]):
        raise ChatError("helper_still_running_or_unverified")
    db_path = Path(config["data_dir"]) / "chat.sqlite"
    if not db_path.is_file():
        raise ChatError("reservation_record_missing")
    with sqlite3.connect(str(db_path)) as db:
        row = db.execute("SELECT marker FROM reservations WHERE owner=? AND released=0", (owner,)).fetchone()
        if not row or json.loads(row[0]) != value:
            raise ChatError("reservation_record_mismatch")
        # The OS mutex and dead creator PID prove no helper run is executing.
        # On a crash, durable running rows are interrupted, never retried.
        db.execute("UPDATE runs SET status='interrupted',phase='interrupted',error='operator_confirmed_runtime_idle',"
                   "seq=seq+1 WHERE status IN ('running','stopping')")
        # Refuse a marker changed during inspection. External process liveness is operator-confirmed.
        if lock.read_bytes() != marker_bytes:
            raise ChatError("reservation_changed")
        lock.unlink()
        db.execute("UPDATE reservations SET released=1 WHERE owner=?", (owner,))
    return {"released": True, "owner": owner, "runtime_idle": "operator_confirmed"}


def parser():
    p = argparse.ArgumentParser(description="Vox Chat private local-model helper")
    p.add_argument("--config", type=Path, required=True)
    sub = p.add_subparsers(dest="command", required=True)
    init = sub.add_parser("init")
    init.add_argument("--loopback-test", action="store_true")
    init.add_argument("--listen")
    init.add_argument("--port", type=int, default=8767)
    init.add_argument("--desktop-peer-id", default="")
    init.add_argument("--allow-phone-peer-id", action="append", default=[])
    init.add_argument("--auth-mode", choices=("tailnet", "bearer"))
    init.add_argument("--data-dir", type=Path)
    init.add_argument("--coordination-lock", type=Path)
    init.add_argument("--lmstudio-url", default="http://127.0.0.1:1234/v1")
    sub.add_parser("serve")
    auth = sub.add_parser("configure-auth")
    auth.add_argument("--auth-mode", choices=("tailnet", "bearer"), required=True)
    export = sub.add_parser("export-connection")
    export.add_argument("destination", type=Path)
    sub.add_parser("inspect-reservation")
    recover = sub.add_parser("recover-own-reservation")
    recover.add_argument("--confirm-runtime-idle", action="store_true")
    return p


def main(argv=None):
    args = parser().parse_args(argv)
    try:
        path = args.config.resolve()
        if args.command == "init":
            if path.exists():
                raise ChatError("configuration_already_exists", 409)
            root = (args.data_dir or path.parent / "data").resolve()
            root.mkdir(parents=True, exist_ok=True)
            protect(root)
            path.parent.mkdir(parents=True, exist_ok=True)
            protect(path.parent)
            config = {"schema": 1, "local_only": args.loopback_test,
                      "listen": args.listen or ("127.0.0.1" if args.loopback_test else ""),
                      "port": args.port, "desktop_peer_id": args.desktop_peer_id,
                      "allowed_peer_ids": args.allow_phone_peer_id,
                      "token": secrets.token_urlsafe(48), "data_dir": str(root),
                      "lmstudio_url": args.lmstudio_url,
                      "coordination_lock": str((args.coordination_lock or default_lock(root)).resolve()),
                      "tailscale_exe": r"C:\Program Files\Tailscale\tailscale.exe",
                      "busy_retry_seconds": 30}
            config["auth_mode"] = args.auth_mode or ("bearer" if args.loopback_test else "tailnet")
            if config["auth_mode"] == "tailnet":
                config.pop("token", None)
            validate_config(config)
            with path.open("xb") as stream:
                stream.write(json_bytes(config))
            protect(path)
            PromptSettings(config).initialize()
            print("Private configuration created. No model or service was started.")
            return 0
        config = load_config(path)
        if args.command == "configure-auth":
            configure_auth(path, args.auth_mode)
            print("Updated helper authentication policy; restart the helper while idle to apply it.")
            return 0
        if args.command == "serve":
            validate_tailnet_binding(config)
            protect(Path(config["data_dir"]))
            # One helper per durable database, independent of the shared inference marker.
            mutex = FileMutex(Path(config["data_dir"]) / "helper-instance.lock")
            if not mutex.acquire():
                raise ChatError("helper_already_running")
            try:
                app = create_app(config)
                web.run_app(app, host=config["listen"], port=config["port"], access_log=None,
                            print=None, shutdown_timeout=15)
            finally:
                mutex.release()
            return 0
        if args.command == "inspect-reservation":
            print(json.dumps(reservation_info(config)))
            return 0
        if args.command == "recover-own-reservation":
            print(json.dumps(recover_reservation(config, args.confirm_runtime_idle)))
            return 0
        if config["local_only"]:
            raise ChatError("production_connection_required")
        if config.get("auth_mode", "bearer") == "tailnet":
            raise ChatError("choose_tailscale_desktop_no_file_needed")
        validate_tailnet_binding(config)
        destination = args.destination.resolve()
        value = {"kind": "vox-chat", "schema": 1, "peer_id": config["desktop_peer_id"],
                 "port": config["port"], "token": config["token"]}
        with destination.open("xb") as stream:
            stream.write(json_bytes(value))
        protect(destination)
        print("Private connection export created; keep its token private.")
        return 0
    except (ChatError, OSError, sqlite3.Error) as exc:
        print(exc.code if isinstance(exc, ChatError) else "local_operation_failed")
        return 1
