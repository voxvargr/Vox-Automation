"""Private, live-reloaded editable style prompts. SPDX-License-Identifier: GPL-3.0-or-later."""
from __future__ import annotations

import json
import os
import tempfile
from pathlib import Path

from .common import ChatError, validate_system_prompt
from .config import protect
from .process_lock import FileMutex


DEFAULT_PROMPTS = {
    "general": "",
    "research": "",
    "code": "Give clear code explanations; do not claim to execute code or edit PC files.",
    "photo": "",
    "dnd": "Answer from the shared D&D library. Keep the primary edition distinct from labeled comparisons. "
           "Cite printed book pages, disclose missing page mappings, and distinguish rules from house rules.",
}
MAX_PROMPTS_FILE = 65536


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate prompt setting")
        result[key] = value
    return result


class PromptSettings:
    def __init__(self, config: dict):
        self.path = Path(config.get("chat_prompts_path") or Path(config["data_dir"]) / "chat-prompts.json")

    def initialize(self):
        """Create private defaults once; never overwrite an existing operator setting."""
        if not self.path.parent.is_dir():
            self.path.parent.mkdir(parents=True, exist_ok=True)
            protect(self.path.parent)
        try:
            stream = self.path.open("x", encoding="utf-8", newline="\n")
        except FileExistsError:
            self.load()  # Upgrade a recognized legacy file before editors acquire the save mutex.
            return
        with stream:
            protect(self.path)
            json.dump(DEFAULT_PROMPTS, stream, ensure_ascii=False, indent=2)
            stream.write("\n")

    def load(self) -> dict[str, str]:
        try:
            with self.path.open("rb") as stream:
                raw = stream.read(MAX_PROMPTS_FILE + 1)
        except OSError as exc:
            raise ChatError("desktop_prompts_unavailable", 503) from exc
        try:
            if len(raw) > MAX_PROMPTS_FILE:
                raise ValueError("Prompt settings too large")
            value = json.loads(raw.decode("utf-8-sig"), object_pairs_hook=_unique_object)
            legacy = set(DEFAULT_PROMPTS) - {"dnd"}
            if not isinstance(value, dict) or set(value) not in (set(DEFAULT_PROMPTS), legacy):
                raise ValueError("Expected recognized preset prompts")
            validated = {key: validate_system_prompt(text) for key, text in value.items()}
            if set(value) == legacy:
                return self._migrate_legacy(validated)
            return validated
        except (ValueError, UnicodeDecodeError, ChatError) as exc:
            raise ChatError("desktop_prompts_invalid", 503) from exc

    def _migrate_legacy(self, previous: dict) -> dict[str, str]:
        """Add only the new type, atomically, without overwriting any existing preference."""
        mutex = FileMutex(self.path.with_name(self.path.name + ".edit.lock"))
        temporary = None
        try:
            if not mutex.acquire():
                raise ChatError("desktop_prompts_conflict", 409)
            raw = self.path.read_bytes()
            if len(raw) > MAX_PROMPTS_FILE:
                raise ChatError("desktop_prompts_invalid", 503)
            current = json.loads(raw.decode("utf-8-sig"), object_pairs_hook=_unique_object)
            if current != previous:
                if isinstance(current, dict) and set(current) == set(DEFAULT_PROMPTS):
                    return {key: validate_system_prompt(current[key]) for key in DEFAULT_PROMPTS}
                raise ChatError("desktop_prompts_conflict", 409)
            updated = {**previous, "dnd": DEFAULT_PROMPTS["dnd"]}
            fd, name = tempfile.mkstemp(prefix="." + self.path.name + ".", suffix=".tmp", dir=self.path.parent)
            temporary = Path(name)
            with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as stream:
                protect(temporary)
                json.dump(updated, stream, ensure_ascii=False, indent=2)
                stream.write("\n")
                stream.flush()
                os.fsync(stream.fileno())
            if self.path.read_bytes() != raw:
                raise ChatError("desktop_prompts_conflict", 409)
            os.replace(temporary, self.path)
            temporary = None
            return updated
        except OSError as exc:
            raise ChatError("desktop_prompts_write_failed", 503) from exc
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)
            mutex.release()

    def resolve(self, request: dict) -> str:
        # Validate the complete desktop file even when the phone supplies an override.
        settings = self.load()
        return request["system_prompt"] if "system_prompt" in request else settings[request["preset"]]

    def save_one(self, preset: str, text: str, expected_value: str) -> dict[str, str]:
        """Compare and replace one editable preset without discarding another editor's work."""
        if not isinstance(preset, str) or preset not in DEFAULT_PROMPTS:
            raise ChatError("invalid_preset")
        validate_system_prompt(text)
        validate_system_prompt(expected_value)
        mutex = FileMutex(self.path.with_name(self.path.name + ".edit.lock"))
        temporary = None
        try:
            if not mutex.acquire():
                raise ChatError("desktop_prompts_conflict", 409)
            current = self.load()
            if current[preset] != expected_value:
                raise ChatError("desktop_prompts_conflict", 409)
            updated = {**current, preset: text}
            fd, name = tempfile.mkstemp(prefix="." + self.path.name + ".", suffix=".tmp", dir=self.path.parent)
            temporary = Path(name)
            with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as stream:
                protect(temporary)
                json.dump(updated, stream, ensure_ascii=False, indent=2)
                stream.write("\n")
                stream.flush()
                os.fsync(stream.fileno())
            # Editors using this API hold the mutex. Detect an external/manual edit too.
            if self.load() != current:
                raise ChatError("desktop_prompts_conflict", 409)
            os.replace(temporary, self.path)
            temporary = None
            if os.name != "nt":
                descriptor = os.open(self.path.parent, os.O_RDONLY)
                try:
                    os.fsync(descriptor)
                finally:
                    os.close(descriptor)
            return updated
        except OSError as exc:
            raise ChatError("desktop_prompts_write_failed", 503) from exc
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)
            mutex.release()
