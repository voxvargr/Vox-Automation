from __future__ import annotations

import hmac
import ipaddress
import json
import re
import socket
import subprocess
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Callable

from . import __version__
from .common import MAX_META, WorkerError, decode_metadata, json_bytes
from .store import Store
from .tailnet import private_peer

PREFIX = "/voxcall/v1"
JOB_PATH = re.compile(r"^/voxcall/v1/jobs/([0-9a-f]{64})(?:/(text|json|ack))?$")


class PeerVerifier:
    def __init__(self, config: dict):
        self.config = config

    def __call__(self, address: tuple[str, int]) -> str:
        return self._verify(address, legacy=False)

    def verify_legacy(self, address: tuple[str, int]) -> str:
        return self._verify(address, legacy=True)

    def _verify(self, address: tuple[str, int], *, legacy: bool) -> str:
        ip = ipaddress.ip_address(address[0])
        if self.config.get("local_only"):
            if not ip.is_loopback:
                raise WorkerError("Loopback clients only", 403)
            return "local"
        if ip not in ipaddress.ip_network("100.64.0.0/10"):
            raise WorkerError("Tailscale clients only", 403)
        allowed = self.config.get("allowed_peer_ids", [])
        if not allowed and (legacy or self.config.get("auth_mode", "bearer") != "tailnet"):
            raise WorkerError("No phone peers have been authorized", 403)
        try:
            completed = subprocess.run(
                [self.config["tailscale_exe"], "whois", "--json", f"{address[0]}:{address[1]}"],
                capture_output=True, timeout=8, check=True, creationflags=_hidden(),
            )
            if len(completed.stdout) > 65536:
                raise ValueError("Oversized identity response")
            value = json.loads(completed.stdout)
            if not isinstance(value, dict) or not isinstance(value.get("Node"), dict):
                raise ValueError("Invalid identity response")
            node = value["Node"]
            peer = node.get("StableID", "")
            if self.config.get("auth_mode", "bearer") == "tailnet" and not legacy:
                status = subprocess.run(
                    [self.config["tailscale_exe"], "status", "--json"], capture_output=True,
                    timeout=8, check=True, creationflags=_hidden())
                if len(status.stdout) > 4 * 1024 * 1024:
                    raise ValueError("Oversized Tailscale status")
                return private_peer(node, json.loads(status.stdout), self.config, address[0])
            if not isinstance(peer, str) or peer not in allowed or node.get("Tags"):
                raise WorkerError("Phone peer is not authorized", 403)
            return peer
        except WorkerError:
            raise
        except (OSError, ValueError, subprocess.SubprocessError) as error:
            raise WorkerError("Cannot verify source peer", 403) from error


def _hidden() -> int:
    return getattr(subprocess, "CREATE_NO_WINDOW", 0)


class WorkerServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    request_queue_size = 8

    def __init__(self, config: dict, store: Store, verifier: Callable | None = None):
        self.config = config
        self.store = store
        # Injection belongs only to explicitly local tests. Production always uses WhoIs.
        if verifier is not None and not config.get("local_only"):
            raise ValueError("Production identity verifier cannot be replaced")
        self.verifier = verifier or PeerVerifier(config)
        self.slots = threading.BoundedSemaphore(8)
        super().__init__((config["listen"], int(config["port"])), Handler)

    def process_request(self, request, client_address):
        if not self.slots.acquire(blocking=False):
            self.shutdown_request(request)
            return
        try:
            super().process_request(request, client_address)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.slots.release()


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.0"  # Every response closes; rejected bodies are never reused.
    server_version = "VoxCallWorker/" + __version__
    sys_version = ""

    def setup(self):
        super().setup()
        self.connection.settimeout(30)

    def log_message(self, format, *args):
        # No request paths, bearer headers, recording names or transcript content in logs.
        pass

    def do_GET(self):
        self.handle_route("GET")

    def do_POST(self):
        self.handle_route("POST")

    def handle_route(self, method: str):
        self.close_connection = True
        try:
            # Actual socket identity always owns jobs, never forwarded/request headers.
            authorization = self.headers.get("Authorization", "")
            values = self.headers.get_all("Authorization", [])
            config = self.server.config
            tailnet = config.get("auth_mode", "bearer") == "tailnet"
            legacy = not tailnet or bool(values)
            if legacy:
                token = config.get("token", "")
                if (not isinstance(token, str) or len(token) < 64
                        or (tailnet and not config.get("allowed_peer_ids"))
                        or len(values) != 1 or len(authorization) > 512
                        or not hmac.compare_digest(authorization.encode("utf-8"), ("Bearer " + token).encode("utf-8"))):
                    raise WorkerError("Authorization required", 401)
            verifier = self.server.verifier
            verify = getattr(verifier, "verify_legacy", verifier) if legacy else verifier
            peer = verify(self.client_address)
            if self.headers.get("Transfer-Encoding") is not None:
                raise WorkerError("Chunked transfer is not supported")
            if len(self.headers.get_all("Content-Length", [])) > 1:
                raise WorkerError("Ambiguous content length")
            if self.path == PREFIX + "/health" and method == "GET":
                self.reply(200, {"kind": "vox-call-worker", "schema": 1})
                return
            if self.path == PREFIX + "/jobs" and method == "POST":
                headers = self.headers.get_all("X-Vox-Metadata", [])
                if len(headers) != 1:
                    raise WorkerError("One metadata header is required")
                metadata = decode_metadata(headers[0])
                if self.content_length() != metadata["size"]:
                    raise WorkerError("Content length does not match source")
                result, created = self.server.store.admit(metadata, self.rfile, peer)
                self.reply(201 if created else 200, result)
                return
            matched = JOB_PATH.fullmatch(self.path)
            if not matched:
                raise WorkerError("Endpoint not found", 404)
            identifier, action = matched.groups()
            if method == "GET" and action is None:
                self.reply(200, self.server.store.public(self.server.store.row(identifier, peer)))
            elif method == "GET" and action in {"text", "json"}:
                path, digest = self.server.store.result_file(identifier, action, peer)
                self.send_response(200)
                self.send_header("Content-Type", "text/plain; charset=utf-8" if action == "text" else "application/json; charset=utf-8")
                self.send_header("Content-Length", str(path.stat().st_size))
                self.send_header("X-Content-SHA256", digest)
                self.send_header("Cache-Control", "no-store")
                self.send_header("Connection", "close")
                self.end_headers()
                with path.open("rb") as stream:
                    for block in iter(lambda: stream.read(65536), b""):
                        self.wfile.write(block)
            elif method == "POST" and action == "ack":
                length = self.content_length()
                if length > 1024:
                    raise WorkerError("Acknowledgement too large", 413)
                raw = self.rfile.read(length)
                if len(raw) != length:
                    raise WorkerError("Incomplete acknowledgement")
                try:
                    value = json.loads(raw)
                except ValueError as error:
                    raise WorkerError("Invalid acknowledgement") from error
                if not isinstance(value, dict):
                    raise WorkerError("Invalid acknowledgement")
                self.reply(200, self.server.store.acknowledge(identifier, peer, value))
            else:
                raise WorkerError("Method not supported", 405)
        except WorkerError as error:
            self.reply(error.status, {"schema": 1, "error": str(error)})
        except (OSError, socket.timeout):
            self.reply(408, {"schema": 1, "error": "Connection interrupted"})
        except Exception:
            self.reply(500, {"schema": 1, "error": "Worker storage or processing unavailable"})

    def content_length(self) -> int:
        value = self.headers.get("Content-Length", "")
        if not re.fullmatch(r"[0-9]{1,12}", value):
            raise WorkerError("Content-Length is required", 411)
        return int(value)

    def reply(self, status: int, value: dict):
        try:
            body = json_bytes(value)
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(body)
        except (OSError, socket.timeout):
            pass
