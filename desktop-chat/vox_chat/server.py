"""Private authenticated Vox Chat HTTP interface. SPDX-License-Identifier: GPL-3.0-or-later."""
from __future__ import annotations

import asyncio
import hashlib
import hmac
import ipaddress
import json
import os
import subprocess
import shutil
import tempfile
from pathlib import Path

from aiohttp import web

from . import __version__
from .common import (ChatError, MAX_JSON, MAX_RUN, MAX_UPLOAD, PREFIX, PRESETS,
                     MAX_SYSTEM_PROMPT_CHARS, MAX_SYSTEM_PROMPT_BYTES,
                     TERMINAL, canonical_id, decode_metadata, json_bytes, text_field, validate_run)
from .config import validate_config
from .engine import Engine
from .media_sandbox import validate as validate_media
from .prompts import PromptSettings
from .model_catalog import public_models
from .store import Store
from .tailnet import private_peer

CONFIG = web.AppKey("config", dict)
STORE = web.AppKey("store", Store)
ENGINE = web.AppKey("engine", Engine)
VERIFIER = web.AppKey("verifier", object)
PEER = web.RequestKey("peer", str)
UPLOAD_SLOTS = web.AppKey("upload_slots", asyncio.Semaphore)
UPLOAD_RESERVED = web.AppKey("upload_reserved", dict)
PROMPTS = web.AppKey("prompts", PromptSettings)


class PeerVerifier:
    def __init__(self, config: dict):
        self.config = config

    async def __call__(self, address: tuple) -> str:
        return await self._verify(address, legacy=False)

    async def verify_legacy(self, address: tuple) -> str:
        return await self._verify(address, legacy=True)

    async def _verify(self, address: tuple, *, legacy: bool) -> str:
        ip = ipaddress.ip_address(address[0])
        if self.config["local_only"]:
            if not ip.is_loopback:
                raise ChatError("unauthorized_peer", 403)
            return "local"
        if ip not in ipaddress.ip_network("100.64.0.0/10"):
            raise ChatError("unauthorized_peer", 403)

        def check():
            result = subprocess.run([self.config["tailscale_exe"], "whois", "--json", f"{address[0]}:{address[1]}"],
                                    capture_output=True, timeout=8, check=True,
                                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            if len(result.stdout) > 65536:
                raise ValueError()
            value = json.loads(result.stdout)
            if not isinstance(value, dict) or not isinstance(value.get("Node"), dict):
                raise ValueError()
            node = value["Node"]
            peer = node.get("StableID")
            if self.config.get("auth_mode", "bearer") == "tailnet" and not legacy:
                status = subprocess.run([self.config["tailscale_exe"], "status", "--json"],
                                        capture_output=True, timeout=8, check=True,
                                        creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
                if len(status.stdout) > 4 * 1024 * 1024:
                    raise ValueError()
                return private_peer(node, json.loads(status.stdout), self.config, address[0])
            if peer not in self.config["allowed_peer_ids"] or node.get("Tags"):
                raise ChatError("unauthorized_peer", 403)
            return peer
        try:
            return await asyncio.to_thread(check)
        except (OSError, ValueError, subprocess.SubprocessError) as exc:
            raise ChatError("peer_verification_failed", 403) from exc


def response(value: dict, status: int = 200):
    raw = json_bytes(value)
    if len(raw) > MAX_JSON:
        raise ChatError("response_too_large", 413)
    return web.Response(body=raw, status=status, content_type="application/json",
                        headers={"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff"})


@web.middleware
async def authenticate(request: web.Request, handler):
    try:
        values = request.headers.getall("Authorization", [])
        config = request.app[CONFIG]
        tailnet = config.get("auth_mode", "bearer") == "tailnet"
        legacy = not tailnet or bool(values)
        if legacy:
            token = config.get("token", "")
            if (not isinstance(token, str) or not 32 <= len(token) <= 256
                    or (tailnet and not config.get("allowed_peer_ids"))
                    or len(values) != 1 or len(values[0]) > 512
                    or not hmac.compare_digest(values[0].encode("utf-8"), ("Bearer " + token).encode("utf-8"))):
                raise ChatError("authorization_required", 401)
        remote = request.transport.get_extra_info("peername") if request.transport else None
        if not remote:
            raise ChatError("peer_verification_failed", 403)
        verifier = request.app[VERIFIER]
        verify = getattr(verifier, "verify_legacy", verifier) if legacy else verifier
        request[PEER] = await verify(remote)
        return await handler(request)
    except ChatError as exc:
        return response({"error": exc.code}, exc.status)
    except web.HTTPException as exc:
        return response({"error": "request_rejected"}, exc.status)
    except (ValueError, UnicodeDecodeError, json.JSONDecodeError):
        return response({"error": "invalid_request"}, 400)
    except (OSError, TimeoutError):
        return response({"error": "local_io_failed"}, 503)


async def body_json(request: web.Request, limit: int = MAX_JSON) -> dict:
    if request.content_type != "application/json" or request.headers.get("Content-Encoding", "identity") != "identity":
        raise ChatError("json_required", 415)
    if request.content_length is None or request.content_length > limit:
        raise ChatError("request_too_large", 413)
    try:
        raw = await request.content.readexactly(request.content_length)
    except (asyncio.IncompleteReadError, ConnectionError) as exc:
        raise ChatError("incomplete_json") from exc
    if len(raw) > limit:
        raise ChatError("request_too_large", 413)
    try:
        value = json.loads(raw)
    except (ValueError, UnicodeDecodeError) as exc:
        raise ChatError("invalid_json") from exc
    if not isinstance(value, dict):
        raise ChatError("invalid_json")
    return value


async def health(request):
    return response({"kind": "vox-chat", "schema": 1, "version": __version__})


async def models(request):
    return response({"models": public_models(await request.app[ENGINE].lm.models(), request.app[CONFIG].get("internal_model_ids", ()))})


async def presets(request):
    settings = request.app[PROMPTS].load()
    return response({"presets": [{**preset, "system_prompt": settings[preset["id"]]} for preset in PRESETS if preset["id"] in {"general", "dnd"}],
                     "system_prompt_max_chars": MAX_SYSTEM_PROMPT_CHARS,
                     "system_prompt_max_bytes": MAX_SYSTEM_PROMPT_BYTES})


async def sessions(request):
    store, peer = request.app[STORE], request[PEER]
    if request.method == "GET":
        return response({"sessions": store.sessions(peer)})
    value = await body_json(request)
    if set(value) != {"id", "title"}:
        raise ChatError("invalid_session")
    return response({"session": store.create_session(peer, canonical_id(value["id"]), text_field(value["title"], 160))})


async def session_detail(request):
    return response(request.app[STORE].session_detail(request[PEER], canonical_id(request.match_info["id"])))


async def uploads(request):
    slots = request.app[UPLOAD_SLOTS]
    if slots.locked():
        raise ChatError("upload_capacity_busy", 429)
    await slots.acquire()
    peer, reserved = request[PEER], request.app[UPLOAD_RESERVED]
    allocated = 0
    try:
        metadata = decode_metadata(request.headers.get("X-Vox-Metadata", ""))
        size = metadata["size"]
        store = request.app[STORE]
        store.session(peer, metadata["session_id"])
        if store.upload_bytes(peer) + reserved.get(peer, 0) + size > 1024 * 1024 * 1024:
            raise ChatError("upload_storage_quota", 413)
        if shutil.disk_usage(store.root).free - sum(reserved.values()) - size < 256 * 1024 * 1024:
            raise ChatError("upload_disk_reserve", 507)
        reserved[peer] = reserved.get(peer, 0) + size
        allocated = size
        return await receive_upload(request)
    finally:
        if allocated:
            reserved[peer] -= allocated
        slots.release()


async def receive_upload(request):
    if len(request.headers.getall("X-Vox-Metadata", [])) != 1:
        raise ChatError("invalid_metadata")
    metadata = decode_metadata(request.headers["X-Vox-Metadata"])
    if request.content_length != metadata["size"] or request.headers.get("Content-Encoding", "identity") != "identity":
        raise ChatError("upload_length_mismatch")
    store, peer = request.app[STORE], request[PEER]
    store.session(peer, metadata["session_id"])
    existing = store.existing_upload(peer, metadata)
    # Even idempotent retries must prove their exact source bytes, not just claim a saved hash.
    fd, filename = tempfile.mkstemp(prefix="incoming-", suffix=".upload", dir=store.upload_dir)
    path, kept = Path(filename), False
    digest, length = hashlib.sha256(), 0
    try:
        with os.fdopen(fd, "wb") as stream:
            async for chunk in request.content.iter_chunked(65536):
                length += len(chunk)
                if length > metadata["size"] or length > MAX_UPLOAD:
                    raise ChatError("upload_length_mismatch")
                stream.write(chunk)
                digest.update(chunk)
        if length != metadata["size"] or digest.hexdigest() != metadata["sha256"]:
            raise ChatError("upload_integrity_failed")
        if existing:
            return response({"attachment": existing})
        extracted = await validate_media(path, metadata["mime"], metadata["name"])
        existing = store.existing_upload(peer, metadata)
        if existing:
            return response({"attachment": existing})
        attachment = store.save_upload(peer, metadata, path, extracted)
        kept = True
        return response({"attachment": attachment}, 201)
    except TimeoutError as exc:
        raise ChatError("media_validation_timeout", 422) from exc
    finally:
        if not kept:
            path.unlink(missing_ok=True)


async def admit(request):
    value = validate_run(await body_json(request, MAX_RUN))
    run = request.app[STORE].create_run(request[PEER], value,
                                      resolve_prompt=lambda: request.app[PROMPTS].resolve(value))
    request.app[ENGINE].wake.set()
    return response({"run": run}, 202)


async def run_status(request):
    return response({"run": request.app[STORE].snapshot(request[PEER], canonical_id(request.match_info["id"]))})


async def stop(request):
    value = await body_json(request)
    if value:
        raise ChatError("invalid_stop")
    run = request.app[ENGINE].stop_run(request[PEER], canonical_id(request.match_info["id"]))
    request.app[ENGINE].wake.set()
    return response({"run": run})


async def events(request):
    peer, rid = request[PEER], canonical_id(request.match_info["id"])
    store = request.app[STORE]
    snapshot = store.snapshot(peer, rid)
    try:
        after = int(request.query.get("after", "0"))
        if not 0 <= after <= 2**63 - 1:
            raise ValueError()
    except ValueError as exc:
        raise ChatError("invalid_sequence") from exc
    stream = web.StreamResponse(headers={"Content-Type": "text/event-stream", "Cache-Control": "no-store"})
    await stream.prepare(request)
    idle = 0.0
    try:
        while True:
            snapshot = store.snapshot(peer, rid)
            if snapshot["seq"] > after or snapshot["status"] in TERMINAL:
                payload = json_bytes(snapshot)
                await stream.write(f"event: snapshot\nid: {snapshot['seq']}\ndata: ".encode() + payload + b"\n\n")
                after, idle = snapshot["seq"], 0.0
            if snapshot["status"] in TERMINAL:
                break
            await asyncio.sleep(0.25)
            idle += 0.25
            if idle >= 10:
                await stream.write(b": keepalive\n\n")
                idle = 0
    except (ConnectionError, asyncio.CancelledError):
        # This connection owns no job task and cannot stop desktop execution.
        pass
    return stream


async def lifecycle(app):
    await app[ENGINE].start()
    yield
    await app[ENGINE].close()
    app[STORE].close()


def create_app(config: dict, *, verifier=None, lm=None, research=None, knowledge=None, start_worker=True) -> web.Application:
    config = validate_config(config)
    if verifier is not None and not config["local_only"]:
        raise ValueError("Production identity verification cannot be replaced")
    app = web.Application(middlewares=[authenticate], client_max_size=MAX_UPLOAD)
    app[CONFIG], app[STORE] = config, Store(Path(config["data_dir"]))
    app[PROMPTS] = PromptSettings(config)
    app[PROMPTS].initialize()
    app[VERIFIER] = verifier or PeerVerifier(config)
    app[UPLOAD_SLOTS], app[UPLOAD_RESERVED] = asyncio.Semaphore(2), {}
    app[ENGINE] = Engine(app[STORE], config, lm, research, knowledge)
    routes = [web.get(PREFIX + "/health", health), web.get(PREFIX + "/models", models),
              web.get(PREFIX + "/presets", presets), web.get(PREFIX + "/sessions", sessions),
              web.post(PREFIX + "/sessions", sessions), web.get(PREFIX + "/sessions/{id}", session_detail),
              web.post(PREFIX + "/uploads", uploads), web.post(PREFIX + "/runs", admit),
              web.get(PREFIX + "/runs/{id}", run_status), web.get(PREFIX + "/runs/{id}/events", events),
              web.post(PREFIX + "/runs/{id}/stop", stop)]
    app.add_routes(routes)
    if start_worker:
        app.cleanup_ctx.append(lifecycle)
    else:
        async def cleanup(app):
            app[STORE].close()
        app.on_cleanup.append(cleanup)
    return app
