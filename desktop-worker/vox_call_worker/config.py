from __future__ import annotations

import ipaddress
import json
import os
import secrets
import subprocess
import csv
import io
from pathlib import Path

from .common import WorkerError, atomic_write, json_bytes


def initialize(root: Path, listen: str = "127.0.0.1", local_only: bool = True) -> Path:
    root = root.resolve()
    root.mkdir(parents=True, exist_ok=True)
    config = root / "worker-config.json"
    if config.exists():
        raise WorkerError("Configuration already exists; preserve it and edit deliberately", 409)
    value = {
        "schema": 1, "listen": listen, "port": 8766, "local_only": local_only,
        "token": secrets.token_hex(32), "allowed_peer_ids": [], "desktop_peer_id": "",
        "tailscale_exe": r"C:\Program Files\Tailscale\tailscale.exe",
        "data_dir": str(root / "data"), "backup_dir": "",
        "ffmpeg_exe": "", "ffprobe_exe": "", "whisper_exe": "", "whisper_model": "",
        "whisper_threads": 6, "whisper_use_gpu": True,
        "lmstudio_url": "http://127.0.0.1:1234/v1/chat/completions",
        "summary_model": "qwen3-4b-instruct-2507", "summary_ttl": 300,
        "lmstudio_cli": "", "lmstudio_autostart_server": False,
        "summary_chunk_chars": 12000, "summary_timeout_seconds": 600,
        "diarization_command": [], "require_diarization": False,
        "tool_timeout_seconds": 10800, "max_duration_seconds": 21600,
        "max_jobs": 1000, "min_free_bytes": 1024 * 1024 * 1024,
        "max_total_audio_bytes": 20 * 1024 * 1024 * 1024,
    }
    atomic_write(config, json_bytes(value))
    protect_file(config)
    return config


def protect_file(path: Path) -> None:
    os.chmod(path, 0o600)
    if os.name == "nt":
        user = subprocess.run(["whoami", "/user", "/fo", "csv", "/nh"], capture_output=True,
                              text=True, check=True).stdout
        sid = next(csv.reader(io.StringIO(user)))[1]
        subprocess.run(["icacls", str(path), "/inheritance:r", "/grant:r", f"*{sid}:F"],
                       capture_output=True, check=True)


def load_config(path: Path) -> dict:
    path = path.resolve()
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise WorkerError("Cannot read worker configuration") from error
    value = validate_config(value)
    value["_config_path"] = str(path)
    return value


def validate_config(value: dict) -> dict:
    if not isinstance(value, dict):
        raise WorkerError("Unsupported worker configuration")
    value = dict(value)
    if value.get("schema") != 1:
        raise WorkerError("Unsupported worker configuration")
    mode = value.get("auth_mode", "bearer")
    if not isinstance(mode, str) or mode not in {"bearer", "tailnet"} or (value.get("local_only") and mode == "tailnet"):
        raise WorkerError("Invalid worker authentication mode")
    value["auth_mode"] = mode
    token = value.get("token", "")
    if mode == "bearer" and (not isinstance(token, str) or len(token) < 64):
        raise WorkerError("A private bearer token of at least 64 characters is required")
    address = ipaddress.ip_address(value["listen"])
    local = value.get("local_only") is True
    if local and not address.is_loopback:
        raise WorkerError("Local-only mode must bind loopback")
    if not local and address not in ipaddress.ip_network("100.64.0.0/10"):
        raise WorkerError("Production listener must bind one explicit Tailscale IPv4 address")
    value.setdefault("allowed_peer_ids", [])
    if not isinstance(value.get("allowed_peer_ids"), list) or any(
        not isinstance(item, str) or not item or len(item) > 128 for item in value["allowed_peer_ids"]
    ):
        raise WorkerError("Invalid stable phone peer allowlist")
    if not local and ((mode == "bearer" and not value["allowed_peer_ids"]) or not value.get("desktop_peer_id")):
        raise WorkerError("Production requires stable desktop and phone peer IDs")
    if int(value["port"]) != 8766:
        raise WorkerError("Worker protocol requires port 8766")
    if not 1 <= int(value["port"]) <= 65535:
        raise WorkerError("Invalid listener port")
    value["data_dir"] = str(Path(value["data_dir"]).resolve())
    return value


def validate_tailnet_binding(value: dict) -> None:
    """Prove the production bind and configured desktop identity are this live Tailscale node."""
    if value.get("local_only"):
        return
    try:
        completed = subprocess.run(
            [value["tailscale_exe"], "status", "--json"], capture_output=True,
            timeout=10, check=True, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        if len(completed.stdout) > 4 * 1024 * 1024:
            raise ValueError("Oversized Tailscale status")
        status = json.loads(completed.stdout)
        self_node = status.get("Self", {})
        addresses = self_node.get("TailscaleIPs", [])
        stable_id = self_node.get("ID", self_node.get("StableID", ""))
        if value["listen"] not in addresses or stable_id != value.get("desktop_peer_id"):
            raise ValueError("Configured Tailscale identity does not match this desktop")
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        raise WorkerError("Production listener address/identity is not active in Tailscale") from error


def export_connection(config: dict, destination: Path) -> None:
    if config.get("auth_mode", "bearer") == "tailnet":
        raise WorkerError("Choose Tailscale desktop in Vox; no connection file is needed")
    if config["local_only"] or not config.get("desktop_peer_id"):
        raise WorkerError("Set the actual desktop stable peer ID and Tailscale listener first")
    if destination.exists():
        raise WorkerError("Connection export already exists; choose a new path", 409)
    atomic_write(destination, json_bytes({
        "kind": "vox-call-worker-connection", "schema": 1,
        "peer_id": config["desktop_peer_id"], "port": config["port"], "token": config["token"],
    }))
    protect_file(destination)
