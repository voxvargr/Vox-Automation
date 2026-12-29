"""Loopback-only streaming LM Studio adapter. SPDX-License-Identifier: GPL-3.0-or-later."""
from __future__ import annotations

import asyncio
import ipaddress
import json
from pathlib import Path
from urllib.parse import urlsplit

import aiohttp

from .common import ChatError, json_bytes
from .model_catalog import model_family
from .diagnostics import LogCursor, classify_error, diagnostic

MAX_RESPONSE_FORMAT_BYTES = 16000
MAX_ERROR_BYTES = 65536


def model_size(value):
    # Keep JSON integers exact on every client. This is downloaded size, not VRAM.
    return value if type(value) is int and 0 < value <= 2**53 - 1 else None


def completion_request(model: str, messages: list[dict], *, max_tokens: int = 2048,
                       response_format: dict | None = None) -> dict:
    """Build the exact wire request, shared with the immutable review audit."""
    payload = {"model": model, "messages": messages, "stream": True,
               "temperature": 0.3, "max_tokens": max_tokens}
    if response_format is not None:
        # This is a trusted per-run format, never a model-selected API option.
        # Copy it before admission so a caller cannot change the pending body.
        try:
            encoded = json_bytes(response_format)
        except (TypeError, ValueError, UnicodeError) as exc:
            raise ChatError("model_response_format_invalid", 502) from exc
        if not isinstance(response_format, dict) or len(encoded) > MAX_RESPONSE_FORMAT_BYTES:
            raise ChatError("model_response_format_invalid", 502)
        payload["response_format"] = json.loads(encoded)
    return payload


def validate_endpoint(value: str) -> str:
    try:
        url = urlsplit(value)
        if url.scheme != "http" or not ipaddress.ip_address(url.hostname or "").is_loopback:
            raise ValueError()
        if url.username or url.password or url.query or url.fragment or url.path.rstrip("/") not in {"/v1", "/foreground/v1"}:
            raise ValueError()
        if not url.port or not 1 <= url.port <= 65535:
            raise ValueError()
    except ValueError as exc:
        raise ChatError("lmstudio_must_be_loopback_v1") from exc
    return value.rstrip("/")


class LMClient:
    def __init__(self, config: dict):
        self.base = validate_endpoint(config["lmstudio_url"])
        self.headers = {"Authorization": "Bearer " + config.get("lmstudio_api_key", "lm-studio")}
        self.index_path = Path(config.get("model_index_path", Path.home() / ".lmstudio/.internal/model-index-cache.json"))
        self.inference_uncertain = False
        self.last_diagnostic = None
        self.diagnostic_callback = None
        default_logs = (self.index_path.parent.parent if self.index_path.parent.name == ".internal"
                        else self.index_path.parent) / "server-logs"
        self.log_root = Path(config.get("lmstudio_log_dir", default_logs))
        self.model_paths: dict[str, list[str]] = {}
        self.capabilities: dict[str, dict] = {}
        self.jit_context_tokens = int(config.get("jit_context_tokens", 16384))

    def local_catalog(self) -> list[dict]:
        self.model_paths = {}
        try:
            if self.index_path.stat().st_size > 16 * 1024 * 1024:
                return []
            data = json.loads(self.index_path.read_text(encoding="utf-8"))
            if not isinstance(data, dict) or not isinstance(data.get("models"), list):
                return []
            result = []
            for item in data["models"][:1000]:
                if not isinstance(item, dict) or item.get("domain") != "llm":
                    continue
                mid = item.get("defaultIdentifier")
                if not isinstance(mid, str) or not 1 <= len(mid) <= 200:
                    continue
                entry = item.get("entryPoint")
                path = entry.get("absPath") if isinstance(entry, dict) else None
                if isinstance(path, str) and len(path) <= 4096 and Path(path).is_absolute():
                    self.model_paths[mid] = [path]
                result.append({"id": mid, "vision": bool(item.get("visionAdapter")),
                               "size_bytes": model_size(item.get("sizeBytes"))})
            return result
        except (OSError, ValueError, TypeError, AttributeError, RecursionError):
            return []

    async def models(self) -> list[dict]:
        """Read native metadata AND managed aliases; never load a model or perform inference."""
        self.capabilities = {}
        local = {item["id"]: item for item in self.local_catalog()}
        try:
            async with aiohttp.ClientSession(trust_env=False, timeout=aiohttp.ClientTimeout(total=5)) as session:
                for url in (self.base[:-3] + "/api/v1/models", self.base + "/models"):
                    async with session.get(url, headers=self.headers, allow_redirects=False) as response:
                        if response.status == 404:
                            continue
                        if response.status != 200:
                            raise ChatError("lmstudio_unavailable", 503)
                        raw = bytearray()
                        async for chunk in response.content.iter_chunked(16384):
                            raw.extend(chunk)
                            if len(raw) > 1024 * 1024:
                                raise ChatError("model_catalog_too_large", 503)
                        value = json.loads(raw)
                        if not isinstance(value, dict):
                            raise ValueError()
                        for item in value.get("models", value.get("data", [])):
                            if not isinstance(item, dict):
                                continue
                            mid = item.get("key") or item.get("id")
                            if not isinstance(mid, str) or not 1 <= len(mid) <= 200 or item.get("type") == "embedding" or mid.startswith("text-embedding-"):
                                continue
                            family = model_family(mid)
                            inherited = self.capabilities.get(family, local.get(family, {}))
                            current = self.capabilities.get(mid, local.get(mid, inherited))
                            vision = bool((item.get("capabilities") or {}).get("vision")) or current.get("vision", False)
                            contexts = [(inst.get("config") or {}).get("context_length") for inst in item.get("loaded_instances", [])]
                            contexts = [n for n in contexts if type(n) is int and n >= 1024]
                            alias_context = item.get("context_length")
                            managed = type(alias_context) is int and 1024 <= alias_context <= 262144
                            self.capabilities[mid] = {"vision": vision,
                                "context_tokens": alias_context if managed else min(contexts) if contexts else current.get("context_tokens", self.jit_context_tokens),
                                "context_source": "managed_alias" if managed else "loaded_instance" if contexts else current.get("context_source", "configured_jit_budget"),
                                "size_bytes": model_size(item.get("size_bytes")) or current.get("size_bytes")}
                            local[mid] = {"id": mid, **self.capabilities[mid]}
                            if mid != family and family in self.model_paths:
                                self.model_paths[mid] = self.model_paths[family]
        except (aiohttp.ClientError, TimeoutError, ValueError, TypeError, AttributeError, RecursionError):
            if not local:
                raise ChatError("lmstudio_unavailable", 503)
        return list(local.values())[:100]

    def context_tokens(self, model: str) -> int:
        return int(self.capabilities.get(model, {}).get("context_tokens", self.jit_context_tokens))

    async def _report(self, value):
        if value == self.last_diagnostic:
            return
        def priority(report):
            if report["code"] in {"lmstudio_request_failed", "model_connection_lost", "model_timeout"}:
                return 0
            if report["severity"] == "error":
                return 4 if report.get("evidence") == "response" else 3
            return 2 if report["code"] == "model_memory_fit_failed" else 1
        if self.last_diagnostic:
            if (priority(value) < priority(self.last_diagnostic)
                    or (value["code"] != self.last_diagnostic["code"]
                        and priority(value) == priority(self.last_diagnostic))):
                return
        self.last_diagnostic = value
        if self.diagnostic_callback is not None:
            await self.diagnostic_callback(value)

    async def _read_log(self, cursor):
        pending = asyncio.create_task(asyncio.to_thread(cursor.read))
        try:
            return await asyncio.shield(pending)
        except asyncio.CancelledError:
            # Cancelling a coroutine cannot stop a filesystem thread. Drain it
            # before final/late reads so one cursor never has concurrent readers.
            value = await pending
            if value:
                # The cursor has already consumed/deduplicated this report.
                # Preserve it even when shutdown wins the scheduling race.
                await self._report(value)
            raise

    async def _watch_logs(self, cursor):
        while True:
            value = await self._read_log(cursor)
            if value:
                await self._report(value)
            await asyncio.sleep(0.75)

    async def _late_log_report(self, cursor):
        # The local server may log a load failure shortly after our socket closes.
        # This is informational evidence only, never proof that inference stopped.
        if not self.log_root.is_dir():
            return
        for _ in range(8):
            value = await self._read_log(cursor)
            if value:
                await self._report(value)
                if value["severity"] == "error":
                    break
            await asyncio.sleep(0.75)

    async def generate(self, model: str, messages: list[dict], callback, *, max_tokens: int = 2048,
                       response_format: dict | None = None) -> str:
        payload = completion_request(model, messages, max_tokens=max_tokens, response_format=response_format)
        self.last_diagnostic = None
        cursor = LogCursor(self.log_root, model, self.model_paths.get(model, []))
        watcher = asyncio.create_task(self._watch_logs(cursor))
        try:
            result = await self._generate(model, payload, callback)
            watcher.cancel()
            try:
                await watcher
            except asyncio.CancelledError:
                pass
            # A quick response can complete between polling intervals. Drain
            # appended warnings once before freezing the terminal snapshot.
            observed = await self._read_log(cursor)
            if observed:
                await self._report(observed)
            if self.last_diagnostic:
                await self._report({**self.last_diagnostic, "runtime_state": "completed"})
            return result
        except ChatError as exc:
            if self.last_diagnostic is None:
                code = ("model_timeout" if isinstance(exc.__cause__, TimeoutError) else
                        "lmstudio_unavailable" if exc.code == "lmstudio_unavailable" else
                        "model_connection_lost")
                await self._report(diagnostic(code, model,
                    runtime_state="unconfirmed" if self.inference_uncertain else "rejected"))
            if self.inference_uncertain:
                watcher.cancel()
                try:
                    await watcher
                except asyncio.CancelledError:
                    pass
                await self._late_log_report(cursor)
            raise
        finally:
            watcher.cancel()
            try:
                await watcher
            except asyncio.CancelledError:
                pass

    async def _generate(self, model: str, payload: dict, callback) -> str:
        text, done, finished = "", False, False
        timeout = aiohttp.ClientTimeout(total=900, connect=10, sock_read=180)
        async with aiohttp.ClientSession(trust_env=False, timeout=timeout, read_bufsize=128 * 1024) as session:
            # Once admitted by an external server, lack of a terminal frame is an uncertain outcome.
            self.inference_uncertain = True
            try:
                async with session.post(self.base + "/chat/completions", json=payload,
                                        headers=self.headers, allow_redirects=False) as response:
                    if response.status != 200:
                        self.inference_uncertain = False
                        # Error bodies can echo prompts/paths. Classify bounded JSON
                        # into fixed messages; never retain or relay the raw body.
                        raw_error = bytearray()
                        try:
                            async with asyncio.timeout(5):
                                async for chunk in response.content.iter_chunked(8192):
                                    raw_error.extend(chunk)
                                    if len(raw_error) > MAX_ERROR_BYTES:
                                        break
                            value = bytes(raw_error) if len(raw_error) <= MAX_ERROR_BYTES else b""
                        except (aiohttp.ClientError, TimeoutError, ValueError):
                            value = {}
                        await self._report(classify_error(value, model, runtime_state="rejected"))
                        raise ChatError("lmstudio_request_failed", 502)
                    async for raw in response.content:
                        if len(raw) > 128 * 1024:
                            raise ChatError("model_stream_invalid", 502)
                        line = raw.decode("utf-8").strip()
                        if not line or line.startswith(":") or not line.startswith("data:"):
                            continue
                        data = line[5:].strip()
                        if data == "[DONE]":
                            done = True
                            break
                        value = json.loads(data)
                        if not isinstance(value, dict):
                            raise ChatError("model_stream_invalid", 502)
                        if value.get("error"):
                            # A streamed error is evidence, but without a terminal
                            # completion we retain the existing uncertainty policy.
                            await self._report(classify_error(value, model))
                            raise ChatError("model_stream_failed", 502)
                        choices = value.get("choices") or []
                        if not choices:
                            continue
                        choice = choices[0]
                        finished = finished or choice.get("finish_reason") in {"stop", "length", "content_filter"}
                        piece = (choice.get("delta") or {}).get("content") or ""
                        if not isinstance(piece, str):
                            raise ChatError("model_stream_invalid", 502)
                        text += piece
                        if len(text) > 65536:
                            raise ChatError("model_output_limit", 502)
                        if piece:
                            await callback(text)
            except aiohttp.ClientConnectorError as exc:
                self.inference_uncertain = False
                raise ChatError("lmstudio_unavailable", 503) from exc
            except (aiohttp.ClientError, TimeoutError, UnicodeDecodeError, ValueError) as exc:
                raise ChatError("model_connection_lost", 502) from exc
        if not done or not finished:
            raise ChatError("model_stream_interrupted", 502)
        self.inference_uncertain = False
        if not text.strip():
            raise ChatError("model_empty_answer", 502)
        return text
