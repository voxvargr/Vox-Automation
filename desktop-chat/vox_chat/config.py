"""Private explicit configuration. SPDX-License-Identifier: GPL-3.0-or-later."""
from __future__ import annotations

import getpass
import ipaddress
import json
import os
import subprocess
import tempfile
from pathlib import Path

from .common import ChatError
from .lm import validate_endpoint


def protect(path: Path):
    if os.name == "nt":
        user = (os.environ.get("USERDOMAIN", "") + "\\" + getpass.getuser()).lstrip("\\")
        permission = user + (":(OI)(CI)F" if path.is_dir() else ":F")
        try:
            subprocess.run(["icacls.exe", str(path), "/inheritance:r", "/grant:r", permission],
                           check=True, capture_output=True, timeout=15,
                           creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        except (OSError, subprocess.SubprocessError) as exc:
            raise ChatError("private_acl_failed") from exc
    else:
        path.chmod(0o700 if path.is_dir() else 0o600)


def default_lock(data_dir: Path) -> Path:
    shared = Path("F:/HermesDevUpgrade/coordination")
    return shared / "lmstudio-inference.lock" if shared.is_dir() else data_dir / "lmstudio-inference.lock"


def validate_config(value: dict) -> dict:
    if not isinstance(value, dict) or value.get("schema") != 1:
        raise ChatError("invalid_config")
    result = dict(value)
    try:
        address = ipaddress.ip_address(value["listen"])
        local = value["local_only"]
        if type(local) is not bool or (local and not address.is_loopback):
            raise ValueError()
        if not local and address not in ipaddress.ip_network("100.64.0.0/10"):
            raise ValueError()
        if type(value["port"]) is not int or not 1 <= value["port"] <= 65535:
            raise ValueError()
        mode = value.get("auth_mode", "bearer")
        if mode not in {"bearer", "tailnet"} or (local and mode == "tailnet"):
            raise ValueError()
        result["auth_mode"] = mode
        token = value.get("token", "")
        if mode == "bearer" and (not isinstance(token, str) or not 32 <= len(token) <= 256
                                  or any(ord(c) < 33 for c in token)):
            raise ValueError()
        peers = value.get("allowed_peer_ids", [])
        if not isinstance(peers, list) or any(not isinstance(p, str) or not p or len(p) > 128 for p in peers):
            raise ValueError()
        result["allowed_peer_ids"] = peers
        mail = value.get("proton_mail", {"enabled": False, "allowed_peer_ids": []})
        if (not isinstance(mail, dict) or set(mail) != {"enabled", "allowed_peer_ids"}
                or type(mail["enabled"]) is not bool or not isinstance(mail["allowed_peer_ids"], list)
                or any(not isinstance(p, str) or not p or len(p) > 128 for p in mail["allowed_peer_ids"])
                or (mail["enabled"] and not mail["allowed_peer_ids"])):
            raise ValueError()
        result["proton_mail"] = mail
        if not local and ((mode == "bearer" and not peers) or not value.get("desktop_peer_id")):
            raise ValueError()
        retry = value.get("busy_retry_seconds", 30)
        if not isinstance(retry, (int, float)) or not (0.01 if local else 30) <= retry <= 3600:
            raise ValueError()
        budget = value.get("jit_context_tokens", 16384)
        if type(budget) is not int or not 1024 <= budget <= 262144:
            raise ValueError()
        validate_endpoint(value["lmstudio_url"])
        backend = value.get("text_backend", "lmstudio")
        if backend not in {"lmstudio", "goose"}:
            raise ValueError()
        if backend == "goose":
            executable = Path(value.get("goose_executable", ""))
            if not executable.is_absolute() or not executable.is_file():
                raise ValueError()
            timeout = value.get("goose_timeout_seconds", 900)
            if type(timeout) is not int or not 10 <= timeout <= 1800:
                raise ValueError()
            output_tokens = value.get("goose_min_output_tokens", 8192)
            if type(output_tokens) is not int or not 4096 <= output_tokens <= 16384:
                raise ValueError()
            # CLI lmstudio provider uses the native root, not a proxy path.
            from urllib.parse import urlsplit
            if urlsplit(value["lmstudio_url"]).path.rstrip("/") != "/v1":
                raise ValueError()
            if value.get("inference_coordination") == "request-proxy":
                raise ValueError()
            aliases = value.get("goose_model_aliases", {})
            if (not isinstance(aliases, dict) or len(aliases) > 100
                    or any(not isinstance(k, str) or not isinstance(v, str)
                           or not k or not v or len(k) > 200 or len(v) > 200
                           or k.startswith("-") or v.startswith("-")
                           or any(ord(c) < 32 for c in k + v) for k, v in aliases.items())):
                raise ValueError()
        if "knowledge_url" in value:
            from .knowledge import validate_knowledge_url
            validate_knowledge_url(value["knowledge_url"])
        if value.get("knowledge_search_mode") not in {None, "quick", "standard", "deep"}:
            raise ValueError()
        if type(value.get("dnd_grounding_review", False)) is not bool:
            raise ValueError()
        review_tokens = value.get("dnd_review_max_tokens", 8192)
        if type(review_tokens) is not int or not 4096 <= review_tokens <= 16384:
            raise ValueError()
        if "knowledge_token" in value and (not isinstance(value["knowledge_token"], str)
                or len(value["knowledge_token"]) > 512 or any(ord(c) < 33 for c in value["knowledge_token"])):
            raise ValueError()
        result["data_dir"] = str(Path(value["data_dir"]).resolve())
        result["coordination_lock"] = str(Path(value["coordination_lock"]).resolve())
        if "chat_prompts_path" in value:
            if not isinstance(value["chat_prompts_path"], str) or not value["chat_prompts_path"]:
                raise ValueError()
            result["chat_prompts_path"] = str(Path(value["chat_prompts_path"]).resolve())
        if not Path(result["coordination_lock"]).parent.is_dir():
            raise ValueError()
    except (KeyError, ValueError, TypeError) as exc:
        raise ChatError("invalid_config") from exc
    return result


def load_config(path: Path) -> dict:
    try:
        if path.stat().st_size > 65536:
            raise ValueError()
        return validate_config(json.loads(path.read_text(encoding="utf-8")))
    except (OSError, ValueError) as exc:
        raise ChatError("invalid_config") from exc


def configure_auth(path: Path, mode: str):
    """Atomically change auth policy while retaining legacy rollout credentials."""
    value = load_config(path)
    value["auth_mode"] = mode
    value = validate_config(value)
    fd, temporary = tempfile.mkstemp(prefix=".chat-auth-", suffix=".tmp", dir=path.parent)
    temporary = Path(temporary)
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))
            stream.flush()
            os.fsync(stream.fileno())
        protect(temporary)
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


def validate_tailnet_binding(config: dict):
    if config["local_only"]:
        return
    try:
        result = subprocess.run([config["tailscale_exe"], "status", "--json"], capture_output=True,
                                timeout=10, check=True, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        if len(result.stdout) > 4 * 1024 * 1024:
            raise ValueError()
        status = json.loads(result.stdout)
        node = status.get("Self") or {}
        if (config["listen"] not in node.get("TailscaleIPs", []) or
                config["desktop_peer_id"] != node.get("ID", node.get("StableID"))):
            raise ValueError()
    except (OSError, ValueError, subprocess.SubprocessError) as exc:
        raise ChatError("tailnet_binding_unverified") from exc
