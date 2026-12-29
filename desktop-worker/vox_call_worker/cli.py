from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import signal
import sys
import threading
from pathlib import Path

from .common import WorkerError, atomic_write, job_id, json_bytes
from .config import (export_connection, initialize, load_config, protect_file,
                     validate_config, validate_tailnet_binding)
from .pipeline import run_loop
from .server import WorkerServer
from .store import Store


class ProcessLock:
    def __init__(self, path: Path):
        self.path = path
        self.stream = None

    def __enter__(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.stream = self.path.open("a+b")
        self.stream.seek(0)
        self.stream.write(b"0")
        self.stream.flush()
        try:
            if os.name == "nt":
                import msvcrt
                self.stream.seek(0)
                msvcrt.locking(self.stream.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(self.stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as error:
            self.stream.close()
            raise WorkerError("Another worker owns this private queue", 409) from error
        return self

    def __exit__(self, *_):
        if self.stream:
            self.stream.close()


def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="vox-call-worker")
    parser.add_argument("--config", type=Path, default=Path.home() / ".vox-call-worker" / "worker-config.json")
    sub = parser.add_subparsers(dest="command", required=True)
    init = sub.add_parser("init")
    init.add_argument("--loopback-test", action="store_true")
    init.add_argument("--listen", help="One explicit desktop Tailscale 100.x address")
    init.add_argument("--desktop-peer-id", help="Stable desktop Node ID")
    init.add_argument("--allow-phone-peer-id", action="append", default=[])
    init.add_argument("--auth-mode", choices=("tailnet", "bearer"))
    init.add_argument("--backup-dir", type=Path)
    sub.add_parser("serve")
    sub.add_parser("status")
    retry = sub.add_parser("retry")
    retry.add_argument("job_id")
    imp = sub.add_parser("import")
    imp.add_argument("audio", type=Path)
    imp.add_argument("--source-id", required=True)
    sub.add_parser("doctor")
    configure = sub.add_parser("configure")
    configure.add_argument("--auth-mode", choices=("tailnet", "bearer"))
    configure.add_argument("--ffmpeg-exe", type=Path)
    configure.add_argument("--ffprobe-exe", type=Path)
    configure.add_argument("--whisper-exe", type=Path)
    configure.add_argument("--whisper-model", type=Path)
    configure.add_argument("--summary-model")
    configure.add_argument("--lmstudio-cli", type=Path)
    configure.add_argument("--autostart-lmstudio-server", action=argparse.BooleanOptionalAction,
                           default=None)
    configure.add_argument("--backup-dir", type=Path)
    configure.add_argument("--whisper-gpu", action=argparse.BooleanOptionalAction, default=None)
    configure.add_argument("--diarization-python", type=Path)
    configure.add_argument("--diarization-script", type=Path)
    configure.add_argument("--diarization-model-dir", type=Path)
    configure.add_argument("--require-diarization", action=argparse.BooleanOptionalAction,
                           default=None)
    configure.add_argument("--allow-phone-peer-id", action="append", default=[])
    configure.add_argument("--remove-phone-peer-id", action="append", default=[])
    exp = sub.add_parser("export-connection")
    exp.add_argument("destination", type=Path)
    return parser


def _init(args):
    if args.config.name != "worker-config.json":
        raise WorkerError("Use a worker-config.json path for init")
    mode = args.auth_mode or ("bearer" if args.loopback_test else "tailnet")
    if args.loopback_test:
        if mode != "bearer":
            raise WorkerError("Loopback tests require bearer authentication")
        if args.listen or args.desktop_peer_id or args.allow_phone_peer_id:
            raise WorkerError("Loopback test mode does not use tailnet pairing")
        listen = "127.0.0.1"
    else:
        if not args.listen or not args.desktop_peer_id or (mode == "bearer" and not args.allow_phone_peer_id):
            raise WorkerError("Production init requires listener/desktop ID and a phone allowlist for bearer mode")
        listen = args.listen
    path = initialize(args.config.parent, listen, args.loopback_test)
    value = json.loads(path.read_text(encoding="utf-8"))
    value["desktop_peer_id"] = args.desktop_peer_id or ""
    value["auth_mode"] = mode
    if mode == "tailnet":
        value.pop("token", None)
    value["allowed_peer_ids"] = sorted(set(args.allow_phone_peer_id))
    if args.backup_dir:
        value["backup_dir"] = str(args.backup_dir.resolve())
    atomic_write(path, json_bytes(value))
    protect_file(path)
    load_config(path)
    print(f"Initialized private config at {path}; authentication mode: {mode}")


def _serve(config):
    validate_tailnet_binding(config)
    store = Store(config)
    with ProcessLock(Path(config["data_dir"]) / "worker.lock"):
        stop = threading.Event()
        server = WorkerServer(config, store)
        processor_error = []
        def process_jobs():
            try:
                run_loop(store, stop)
            except BaseException as error:
                processor_error.append(error)
        worker = threading.Thread(target=process_jobs, name="vox-call-processor")
        worker.start()
        server.timeout = 0.5
        try:
            print(f"Worker listening on {config['listen']}:{config['port']}")
            while worker.is_alive():
                server.handle_request()
            if processor_error:
                raise WorkerError("Local processing queue stopped; worker listener closed", 500)
        except KeyboardInterrupt:
            pass
        finally:
            server.server_close()
            stop.set()
            store.wake.set()
            worker.join(timeout=5)


def _import(config, args):
    path = args.audio.resolve(strict=True)
    if not path.is_file():
        raise WorkerError("Import source must be a regular file")
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(65536), b""):
            digest.update(block)
    metadata = {"schema": 1, "source_id": args.source_id, "audio_sha256": digest.hexdigest(),
                "original_name": path.name, "size": path.stat().st_size, "language": "en"}
    metadata["job_id"] = job_id(metadata["source_id"], metadata["audio_sha256"])
    store = Store(config)
    with ProcessLock(Path(config["data_dir"]) / "worker.lock"):
        with path.open("rb") as stream:
            result, created = store.admit(metadata, stream, "local")
    print(json.dumps({"job_id": result["job_id"], "created": created}))


def _doctor(config):
    checks = {}
    for key in ("ffmpeg_exe", "ffprobe_exe", "whisper_exe", "whisper_model"):
        item = config.get(key, "")
        checks[key] = bool(item and (Path(item).is_file() or shutil.which(item)))
    checks["backup_dir"] = bool(config.get("backup_dir") and Path(config["backup_dir"]).is_dir())
    checks["lmstudio_cli"] = (bool(config.get("lmstudio_cli")
                                      and Path(config["lmstudio_cli"]).is_file())
                                  if config.get("lmstudio_autostart_server") else "manual_server")
    command = config.get("diarization_command", [])
    checks["diarization"] = "optional_not_configured" if not command else all(
        Path(item).is_file() for item in command[:2]
    )
    checks["peer_allowlist"] = ("private_tailnet" if config.get("auth_mode") == "tailnet" else
                                bool(config.get("allowed_peer_ids"))) if not config["local_only"] else "test_mode"
    print(json.dumps(checks, indent=2))
    if not all(checks[key] for key in ("ffmpeg_exe", "ffprobe_exe", "whisper_exe", "whisper_model")):
        raise WorkerError("Configure the local media and speech tools")


def _configure(config, args):
    value = {key: item for key, item in config.items() if not key.startswith("_")}
    changed = False
    if args.auth_mode is not None:
        value["auth_mode"] = args.auth_mode
        changed = True
    for option in ("ffmpeg_exe", "ffprobe_exe", "whisper_exe", "whisper_model"):
        path = getattr(args, option)
        if path is not None:
            value[option] = str(path.resolve(strict=True))
            if not Path(value[option]).is_file():
                raise WorkerError(f"{option} must be a file")
            changed = True
    if args.backup_dir is not None:
        backup = args.backup_dir.resolve(strict=True)
        if not backup.is_dir():
            raise WorkerError("backup_dir must be an existing directory")
        value["backup_dir"] = str(backup)
        changed = True
    if args.summary_model is not None:
        if not args.summary_model or len(args.summary_model) > 200 or any(
                ord(character) < 32 for character in args.summary_model):
            raise WorkerError("Invalid local summary model key")
        value["summary_model"] = args.summary_model
        changed = True
    if args.lmstudio_cli is not None:
        cli = args.lmstudio_cli.resolve(strict=True)
        if not cli.is_file():
            raise WorkerError("lmstudio_cli must be a file")
        value["lmstudio_cli"] = str(cli)
        changed = True
    if args.autostart_lmstudio_server is not None:
        value["lmstudio_autostart_server"] = args.autostart_lmstudio_server
        changed = True
    if args.whisper_gpu is not None:
        value["whisper_use_gpu"] = args.whisper_gpu
        changed = True
    diarization_parts = (args.diarization_python, args.diarization_script,
                         args.diarization_model_dir)
    if any(item is not None for item in diarization_parts):
        if not all(item is not None for item in diarization_parts):
            raise WorkerError("Set diarization Python, script, and model directory together")
        python = args.diarization_python.resolve(strict=True)
        script = args.diarization_script.resolve(strict=True)
        model_dir = args.diarization_model_dir.resolve(strict=True)
        if not python.is_file() or not script.is_file() or not model_dir.is_dir():
            raise WorkerError("Diarization Python/script/model paths are invalid")
        value["diarization_command"] = [
            str(python), str(script), "--audio", "{audio}", "--output", "{output}",
            "--model-dir", str(model_dir),
        ]
        changed = True
    if args.require_diarization is not None:
        if args.require_diarization and not value.get("diarization_command"):
            raise WorkerError("Configure the diarization helper before requiring it")
        value["require_diarization"] = args.require_diarization
        changed = True
    additions = set(args.allow_phone_peer_id)
    removals = set(args.remove_phone_peer_id)
    if additions or removals:
        if additions & removals or any(
                re.fullmatch(r"[A-Za-z0-9_-]{3,128}", item) is None
                for item in additions | removals):
            raise WorkerError("Invalid or contradictory phone peer ID update")
        peers = set(value.get("allowed_peer_ids", []))
        peers.update(additions)
        peers.difference_update(removals)
        if not value.get("local_only") and value.get("auth_mode", "bearer") == "bearer" and not peers:
            raise WorkerError("Production must retain at least one allowed phone peer")
        value["allowed_peer_ids"] = sorted(peers)
        changed = True
    if not changed:
        raise WorkerError("No configuration change was requested")
    value = validate_config(value)
    path = Path(config["_config_path"])
    atomic_write(path, json_bytes(value))
    protect_file(path)
    load_config(path)
    print("Updated private worker tool configuration")


def main(argv: list[str] | None = None) -> int:
    args = _parser().parse_args(argv)
    try:
        if args.command == "init":
            _init(args)
            return 0
        config = load_config(args.config)
        if args.command == "serve":
            _serve(config)
        elif args.command == "status":
            store = Store(config)
            for row in store.list_jobs():
                print(json.dumps(store.public(row), ensure_ascii=False))
        elif args.command == "retry":
            Store(config).retry(args.job_id)
            print("Queued for retry")
        elif args.command == "import":
            _import(config, args)
        elif args.command == "doctor":
            _doctor(config)
        elif args.command == "configure":
            _configure(config, args)
        elif args.command == "export-connection":
            export_connection(config, args.destination)
            print(f"Private phone import written to {args.destination}")
        return 0
    except (WorkerError, OSError, ValueError) as error:
        print(f"worker: {error}", file=sys.stderr)
        return 1
