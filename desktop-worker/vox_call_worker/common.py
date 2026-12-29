from __future__ import annotations

import base64
import hashlib
import json
import os
import re
import tempfile
from pathlib import Path
from typing import BinaryIO

MAX_AUDIO = 512 * 1024 * 1024
MAX_RESULT = 16 * 1024 * 1024
MAX_META = 8192
HEX = re.compile(r"^[0-9a-f]{64}$")
SOURCE_ID = re.compile(r"^[A-Za-z0-9_.:-]{1,160}$")
EXTENSIONS = {".wav", ".m4a", ".mp4", ".aac", ".flac", ".ogg", ".oga", ".opus", ".mp3", ".amr", ".3gp", ".mka"}


class WorkerError(Exception):
    def __init__(self, message: str, status: int = 400, *, diagnostic: dict | None = None):
        super().__init__(message)
        self.status = status
        # Only fixed, bounded runtime classifications may cross into public status.
        # The exception's text and its cause remain local and are never published.
        self.diagnostic = diagnostic


def json_bytes(value: object) -> bytes:
    return (json.dumps(value, ensure_ascii=False, allow_nan=False, separators=(",", ":")) + "\n").encode("utf-8")


def atomic_write(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, temporary = tempfile.mkstemp(prefix=".write-", dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
    finally:
        Path(temporary).unlink(missing_ok=True)


def digest_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(65536), b""):
            digest.update(block)
    return digest.hexdigest()


def job_id(source_id: str, audio_sha256: str) -> str:
    return hashlib.sha256((source_id + "\n" + audio_sha256).encode("utf-8")).hexdigest()


def validate_metadata(value: object) -> dict:
    if not isinstance(value, dict) or value.get("schema") != 1:
        raise WorkerError("Unsupported job schema")
    needed = {"schema", "job_id", "source_id", "original_name", "audio_sha256", "size", "language"}
    if not needed.issubset(value):
        raise WorkerError("Incomplete job metadata")
    if not isinstance(value["source_id"], str) or not SOURCE_ID.fullmatch(value["source_id"]):
        raise WorkerError("Invalid source identity")
    for key in ("job_id", "audio_sha256"):
        if not isinstance(value[key], str) or not HEX.fullmatch(value[key]):
            raise WorkerError("Invalid job digest")
    if job_id(value["source_id"], value["audio_sha256"]) != value["job_id"]:
        raise WorkerError("Job identity does not match source")
    name = value["original_name"]
    if not isinstance(name, str) or not name or len(name.encode("utf-8")) > 255:
        raise WorkerError("Invalid original name")
    if any(ord(c) < 32 for c in name) or any(c in name for c in "/\\") or name in {".", ".."}:
        raise WorkerError("Invalid original name")
    if Path(name).suffix.lower() not in EXTENSIONS:
        raise WorkerError("Unsupported audio extension")
    if type(value["size"]) is not int or not 0 < value["size"] <= MAX_AUDIO:
        raise WorkerError("Audio length outside limits", 413)
    language = value["language"]
    if language != "en":
        raise WorkerError("Invalid language")
    return {key: value[key] for key in needed}


def decode_metadata(header: str) -> dict:
    if len(header) > MAX_META:
        raise WorkerError("Metadata too large", 413)
    try:
        raw = base64.b64decode(header + "=" * (-len(header) % 4), altchars=b"-_", validate=True)
        return validate_metadata(json.loads(raw.decode("utf-8")))
    except WorkerError:
        raise
    except (ValueError, UnicodeError) as error:
        raise WorkerError("Invalid metadata encoding") from error


def encode_metadata(value: dict) -> str:
    return base64.urlsafe_b64encode(json_bytes(value)).decode("ascii").rstrip("=")


def safe_name(original: str) -> str:
    value = re.sub(r'[<>:"/\\|?*\x00-\x1f]', "_", original).rstrip(". ")
    if not value:
        value = "recording.wav"
    if value.split(".")[0].upper() in {"CON", "PRN", "AUX", "NUL", *(f"COM{i}" for i in range(1, 10)), *(f"LPT{i}" for i in range(1, 10))}:
        value = "_" + value
    return value


def copy_verified(source: Path, target: Path, expected: str) -> None:
    if target.exists():
        if digest_file(target) == expected:
            return
        raise WorkerError("Backup destination contains conflicting data", 409)
    target.parent.mkdir(parents=True, exist_ok=True)
    fd, temporary = tempfile.mkstemp(prefix=".backup-", dir=target.parent)
    try:
        with source.open("rb") as incoming, os.fdopen(fd, "wb") as outgoing:
            for block in iter(lambda: incoming.read(65536), b""):
                outgoing.write(block)
            outgoing.flush()
            os.fsync(outgoing.fileno())
        if digest_file(Path(temporary)) != expected:
            raise WorkerError("Backup copy verification failed", 500)
        # The worker owns each unique job directory. Conflicts are never overwritten.
        if target.exists():
            if digest_file(target) != expected:
                raise WorkerError("Backup destination changed", 409)
            return
        os.replace(temporary, target)
    finally:
        Path(temporary).unlink(missing_ok=True)


def stream_exact(incoming: BinaryIO, outgoing: BinaryIO, length: int) -> str:
    digest = hashlib.sha256()
    remaining = length
    while remaining:
        block = incoming.read(min(65536, remaining))
        if not block:
            raise WorkerError("Upload interrupted before declared length", 400)
        remaining -= len(block)
        outgoing.write(block)
        digest.update(block)
    outgoing.flush()
    os.fsync(outgoing.fileno())
    return digest.hexdigest()
