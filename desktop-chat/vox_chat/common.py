"""Protocol bounds and validation. SPDX-License-Identifier: GPL-3.0-or-later."""
from __future__ import annotations

import base64
import hashlib
import json
import re
import uuid

PREFIX = "/voxchat/v1"
MAX_JSON = 1024 * 1024
MAX_RUN = 512 * 1024
MAX_UPLOAD = 25 * 1024 * 1024
MAX_SYSTEM_PROMPT_CHARS = 2000
MAX_SYSTEM_PROMPT_BYTES = 8000
TERMINAL = frozenset({"completed", "failed", "interrupted", "cancelled"})
PRESETS = [
    {"id": "general", "name": "General", "web": False},
    {"id": "research", "name": "Research", "web": True},
    {"id": "code", "name": "Code", "web": False},
    {"id": "photo", "name": "Photo", "web": False},
    {"id": "dnd", "name": "D&D", "web": False},
]


class ChatError(Exception):
    def __init__(self, code: str, status: int = 400):
        super().__init__(code)
        self.code, self.status = code, status


def json_bytes(value) -> bytes:
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")


def digest(value: bytes) -> str:
    return hashlib.sha256(value).hexdigest()


def canonical_id(value) -> str:
    if not isinstance(value, str):
        raise ChatError("invalid_id")
    try:
        parsed = uuid.UUID(value)
        result = str(parsed)
    except (ValueError, AttributeError) as exc:
        raise ChatError("invalid_id") from exc
    if result != value or parsed.version not in range(1, 9) or parsed.variant != uuid.RFC_4122:
        raise ChatError("invalid_id")
    return result


def text_field(value, maximum: int, *, empty: bool = False) -> str:
    if not isinstance(value, str) or len(value) > maximum or "\x00" in value or (not empty and not value.strip()):
        raise ChatError("invalid_text")
    return value


def validate_system_prompt(value) -> str:
    if not isinstance(value, str) or len(value) > MAX_SYSTEM_PROMPT_CHARS or "\x00" in value:
        raise ChatError("invalid_system_prompt")
    try:
        size = len(value.encode("utf-8"))
    except UnicodeEncodeError as exc:
        raise ChatError("invalid_system_prompt") from exc
    if size > MAX_SYSTEM_PROMPT_BYTES:
        raise ChatError("invalid_system_prompt")
    return value


def decode_metadata(raw: str) -> dict:
    if not isinstance(raw, str) or len(raw) > 8192 or not re.fullmatch(r"[A-Za-z0-9_-]+={0,2}", raw):
        raise ChatError("invalid_metadata")
    try:
        value = json.loads(base64.urlsafe_b64decode(raw + "=" * (-len(raw) % 4)))
    except (ValueError, UnicodeDecodeError) as exc:
        raise ChatError("invalid_metadata") from exc
    if not isinstance(value, dict):
        raise ChatError("invalid_metadata")
    required = {"id", "session_id", "name", "mime", "size", "sha256"}
    if set(value) != required:
        raise ChatError("invalid_metadata")
    canonical_id(value["id"])
    canonical_id(value["session_id"])
    name = text_field(value["name"], 240)
    if "/" in name or "\\" in name or name in {".", ".."} or any(ord(c) < 32 for c in name):
        raise ChatError("invalid_filename")
    text_field(value["mime"], 100)
    if type(value["size"]) is not int or not 0 < value["size"] <= MAX_UPLOAD:
        raise ChatError("upload_too_large", 413)
    if not isinstance(value["sha256"], str) or not re.fullmatch(r"[0-9a-f]{64}", value["sha256"]):
        raise ChatError("invalid_hash")
    return value


def validate_run(value: dict) -> dict:
    required = {"id", "session_id", "message", "preset", "model", "vision_model", "web", "attachments"}
    if not isinstance(value, dict) or not required <= set(value) or set(value) - required - {"system_prompt"}:
        raise ChatError("invalid_run")
    if "system_prompt" in value:
        validate_system_prompt(value["system_prompt"])
    canonical_id(value["id"])
    canonical_id(value["session_id"])
    text_field(value["message"], 16000, empty=True)
    if value["preset"] not in {p["id"] for p in PRESETS} or type(value["web"]) is not bool:
        raise ChatError("invalid_run")
    for key in ("model", "vision_model"):
        text_field(value[key], 200)
        if any(ord(c) < 32 for c in value[key]):
            raise ChatError("invalid_model")
    ids = value["attachments"]
    if not isinstance(ids, list) or len(ids) > 4 or len(set(str(x) for x in ids)) != len(ids):
        raise ChatError("invalid_attachments")
    for item in ids:
        canonical_id(item)
    if not value["message"].strip() and not ids:
        raise ChatError("empty_message")
    return value
