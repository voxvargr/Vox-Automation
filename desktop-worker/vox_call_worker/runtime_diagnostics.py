"""Bounded, content-free LM Studio diagnostics. SPDX-License-Identifier: GPL-3.0-or-later."""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime
import json
import os
from pathlib import Path
import re

MAX_ERROR_BYTES = 64 * 1024
MAX_LOG_BYTES = 256 * 1024
MAX_LOG_LINE = 8192
_STATES = frozenset({"unconfirmed", "rejected", "completed"})
_TEMPLATES = {
    "model_memory_fit_failed": ("warning", "model_load", "LM Studio could not fit the configured GPU offload into available memory. Choose a smaller model or review its desktop GPU and context settings."),
    "model_tokenizer_warning": ("warning", "model_load", "LM Studio reported a tokenizer configuration warning for this model. Its output or stopping behavior may be affected."),
    "model_out_of_memory": ("error", "model_load", "LM Studio reported insufficient memory for this model. Choose a smaller model or reduce its desktop GPU offload or context settings."),
    "model_not_found": ("error", "model_load", "LM Studio could not find the selected model. Refresh the model list and select an installed model."),
    "model_context_too_large": ("error", "inference", "The request exceeds this model's available context. Start a shorter conversation, use smaller attachments, or choose a model with a larger context."),
    "model_architecture_unsupported": ("error", "model_load", "LM Studio's installed runtime does not support this model architecture or format. Choose a compatible model or review the desktop runtime."),
    "model_load_failed": ("error", "model_load", "LM Studio failed to load the selected model. Review the model's desktop runtime and memory settings, or choose another model."),
    "model_timeout": ("error", "inference", "LM Studio did not respond before the request timed out. The model may still be loading or processing; its runtime outcome remains unconfirmed."),
    "model_connection_lost": ("error", "inference", "The connection to LM Studio ended before a complete result arrived. Its runtime outcome remains unconfirmed."),
    "lmstudio_unavailable": ("error", "inference", "The local LM Studio server is unavailable. Check that its desktop server is running on the configured loopback address."),
    "lmstudio_request_failed": ("error", "inference", "LM Studio rejected or could not complete this model request. Review the selected model and its desktop runtime settings."),
}


def _safe_model(model: object) -> str:
    # Model identifiers are metadata, never file paths or arbitrary runtime text.
    if (isinstance(model, str) and len(model) <= 200
            and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._@/-]*", model)
            and not any(part in {".", "..", ""} for part in model.split("/"))):
        return model
    return "selected model"


def diagnostic(code: str, model: str, *, runtime_state: str = "unconfirmed",
               source: str = "response") -> dict:
    """Return only fixed local text. ``source`` names the evidence, not authority."""
    if not isinstance(code, str) or code not in _TEMPLATES:
        code = "lmstudio_request_failed"
    severity, stage, message = _TEMPLATES[code]
    return {"schema": 1, "source": "lmstudio", "code": code,
            "message": message, "model": _safe_model(model), "severity": severity,
            "runtime_state": runtime_state if isinstance(runtime_state, str) and runtime_state in _STATES else "unconfirmed",
            "evidence": source if isinstance(source, str) and source in {"response", "runtime_log"} else "response",
            "stage": stage}


def normalize_diagnostic(value: object) -> dict | None:
    """Rebuild stored/wire diagnostics without trusting saved message text."""
    if (not isinstance(value, dict) or type(value.get("schema")) is not int
            or value.get("schema") != 1 or value.get("source") != "lmstudio"
            or not isinstance(value.get("code"), str) or value["code"] not in _TEMPLATES
            or not isinstance(value.get("runtime_state"), str) or value["runtime_state"] not in _STATES):
        return None
    return diagnostic(value["code"], value.get("model", ""),
                      runtime_state=value["runtime_state"],
                      source=value.get("evidence", "response"))


def _error_text(value: object) -> str:
    if isinstance(value, bytes):
        if len(value) > MAX_ERROR_BYTES:
            return ""
        try:
            value = json.loads(value)
        except (ValueError, UnicodeError, RecursionError):
            return ""
    if isinstance(value, dict):
        if "error" in value:
            value = value["error"]
        elif "choices" in value:
            return ""
    if isinstance(value, dict):
        # Never recurse into model output, request echoes, metadata or stack traces.
        return " ".join(value[key][:8192] for key in ("code", "type", "message")
                        if isinstance(value.get(key), str))[:16384].casefold()
    if isinstance(value, str):
        return value[:16384].casefold()
    return ""


def _classify_text(text: str) -> str:
    if any(token in text for token in ("out of memory", "out_of_memory", "cuda_error_out_of_memory",
                                       "cudamalloc failed", "failed to allocate", "insufficient memory")):
        return "model_out_of_memory"
    if any(token in text for token in ("model_not_found", "model not found", "unknown model",
                                       "no model with", "no model found")):
        return "model_not_found"
    if any(token in text for token in ("context_length_exceeded", "context window", "context length exceeded",
                                       "exceeds the context", "too many tokens", "context too large")):
        return "model_context_too_large"
    if any(token in text for token in ("unsupported model architecture", "unknown model architecture",
                                       "unsupported architecture", "unsupported model format")):
        return "model_architecture_unsupported"
    if any(token in text for token in ("failed to load model", "model load failed", "model_load_failed",
                                       "engine protocol startup was aborted")):
        return "model_load_failed"
    if any(token in text for token in ("timed out", "timeout", "time_out")):
        return "model_timeout"
    return "lmstudio_request_failed"


def classify_error(value: object, model: str, *, runtime_state: str = "unconfirmed") -> dict:
    """Classify a bounded error envelope/object; return no upstream text."""
    return diagnostic(_classify_text(_error_text(value)), model, runtime_state=runtime_state)


@dataclass
class _Position:
    identity: tuple[int, int]
    offset: int
    anchor: bytes
    pending: bytes = b""
    discard_line: bool = False


class LogCursor:
    """Observe new current-day server log bytes; never infer runtime idleness.

    No historic bytes are classified, no recursive search is performed, and only
    two current-day files and 256 KiB total new bytes are read per cursor. Missing,
    rotated, truncated or unreadable logs provide no evidence. Callers may poll
    ``read`` within their own finite deadline; this class never sleeps.
    """
    def __init__(self, root: Path, model: str, model_paths: list[str]):
        self.root = Path(root)
        self.model = model
        self.paths = {self._path(value) for value in model_paths if isinstance(value, str)}
        self.started = datetime.now().replace(microsecond=0)
        self.day = self.started.strftime("%Y-%m-%d")
        self.directory = self.root / self.started.strftime("%Y-%m")
        self.positions: dict[Path, _Position] = {}
        self.existing: set[Path] = set()
        self.remaining = MAX_LOG_BYTES
        self.bound = False
        self.seen: set[str] = set()
        for path in self._files():
            self.existing.add(path)
            position = self._position(path)
            if position is not None:
                self.positions[path] = position

    @staticmethod
    def _path(value: str) -> str:
        return value.replace("\\", "/").casefold()

    def _files(self) -> list[Path]:
        try:
            if self.directory.is_symlink():
                return []
            entries = []
            with os.scandir(self.directory) as scan:
                for count, entry in enumerate(scan):
                    if count >= 128:
                        return []
                    if (re.fullmatch(re.escape(self.day) + r"\.\d+\.log", entry.name)
                            and not entry.is_symlink() and entry.is_file(follow_symlinks=False)):
                        entries.append(Path(entry.path))
            return sorted(entries, key=lambda path: int(path.name.split(".")[-2]))[-2:]
        except OSError:
            return []

    @staticmethod
    def _position(path: Path) -> _Position | None:
        try:
            with path.open("rb") as stream:
                stat = os.fstat(stream.fileno())
                stream.seek(max(0, stat.st_size - 64))
                anchor = stream.read(64)
                return _Position((stat.st_dev, stat.st_ino), stat.st_size, anchor,
                                 discard_line=bool(anchor and not anchor.endswith(b"\n")))
        except OSError:
            return None

    def _line(self, raw: bytes) -> dict | None:
        if len(raw) > MAX_LOG_LINE:
            self.bound = False
            return None
        try:
            line = raw.decode("utf-8", errors="strict").rstrip("\r")
        except UnicodeError:
            self.bound = False
            return None
        match = re.match(r"^\[(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2})\]\[(DEBUG|INFO|WARN|WARNING|ERROR)\](.*)$", line)
        if not match:
            return None
        try:
            if datetime.strptime(match[1], "%Y-%m-%d %H:%M:%S") < self.started:
                return None
        except ValueError:
            return None
        body = match[3].strip()
        if body.startswith("Received request: POST "):
            self.bound = False
            return None
        load = re.search(r"\bload_model:\s+loading model '([^'\r\n]+)'", body)
        if load:
            self.bound = self._path(load[1]) in self.paths
            return None
        failed = re.fullmatch(r'Failed to load model "([^"\r\n]+)"\. Error: (.*)', body)
        if failed:
            self.bound = False
            if failed[1] == self.model:
                code = _classify_text(failed[2].casefold())
                if code == "lmstudio_request_failed":
                    code = "model_load_failed"
                return diagnostic(code, self.model, source="runtime_log")
            return None
        scoped = re.match(r"^\[([^]\r\n]+)\]\s*(.*)$", body)
        exact_scope = scoped is not None and scoped[1] == self.model
        if scoped is not None and not exact_scope:
            return None
        if not self.bound and not exact_scope:
            return None
        text = (scoped[2] if exact_scope else body).casefold()
        if re.search(r"\bW common_fit_params: failed to fit params to free device memory\b", body):
            code = "model_memory_fit_failed"
        elif re.search(r"\bW load: special_eos_id is not in special_eog_ids\b", body):
            code = "model_tokenizer_warning"
        else:
            if match[2] not in {"WARN", "WARNING", "ERROR"}:
                return None
            code = _classify_text(text)
            if code == "lmstudio_request_failed":
                return None
        return diagnostic(code, self.model, source="runtime_log")

    def read(self) -> dict | None:
        if self.remaining <= 0:
            return None
        found = []
        for path in self._files():
            position = self.positions.get(path)
            if position is None:
                # New files can be observed from byte zero; a preexisting but
                # unreadable file is baselined now instead of replayed.
                position = self._position(path)
                if position is None:
                    continue
                if path not in self.existing:
                    position.offset, position.anchor, position.discard_line = 0, b"", False
                self.positions[path] = position
                self.existing.add(path)
            try:
                with path.open("rb") as stream:
                    stat = os.fstat(stream.fileno())
                    if path.is_symlink() or (stat.st_dev, stat.st_ino) != position.identity or stat.st_size < position.offset:
                        self.bound = False
                        self.positions[path] = self._position(path) or position
                        continue
                    stream.seek(max(0, position.offset - len(position.anchor)))
                    if stream.read(len(position.anchor)) != position.anchor:
                        self.bound = False
                        self.positions[path] = self._position(path) or position
                        continue
                    stream.seek(position.offset)
                    raw = stream.read(self.remaining)
                    self.remaining -= len(raw)
                    position.offset += len(raw)
                    stream.seek(max(0, position.offset - 64))
                    position.anchor = stream.read(min(64, position.offset))
            except OSError:
                self.bound = False
                continue
            lines = (position.pending + raw).split(b"\n")
            position.pending = lines.pop()
            for line in lines:
                if position.discard_line:
                    position.discard_line = False
                    continue
                item = self._line(line)
                if item is not None and item["code"] not in self.seen:
                    found.append(item)
                    self.seen.add(item["code"])
            if len(position.pending) > MAX_LOG_LINE:
                position.pending = b""
                position.discard_line = True
                self.bound = False
        if not found:
            return None
        # Loading failure outranks warnings if one read contains both.
        return max(found, key=lambda item: (item["severity"] == "error",
                                           item["code"] == "model_memory_fit_failed"))
