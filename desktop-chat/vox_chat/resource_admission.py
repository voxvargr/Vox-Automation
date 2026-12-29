"""Compatibility admission for clients routed entirely through the local proxy.

This is a readiness check, not an exclusive inference lease. The proxy owns
inference lifetime/queuing and uncertain terminal states. MIT.
"""
from __future__ import annotations

from datetime import datetime, timezone
import json
import os
from pathlib import Path
from urllib import request
from urllib.parse import urlsplit
import uuid


def coordinator_endpoint(endpoint):
    value = urlsplit(endpoint)
    if (value.scheme != "http" or value.hostname != "127.0.0.1" or value.port != 1235
            or value.path.rstrip("/") not in {"/v1", "/foreground/v1", "/background/v1", "/email/v1"}
            or value.username or value.password or value.query or value.fragment):
        raise ValueError("Explicit local inference coordinator endpoint required")
    return "http://127.0.0.1:1235"


def coordinator_state(endpoint, *, timeout=2):
    root = coordinator_endpoint(endpoint)
    opener = request.build_opener(request.ProxyHandler({}), _NoRedirect())
    with opener.open(root + "/health", timeout=timeout) as response:
        raw = response.read(65537)
        if response.status != 200 or len(raw) > 65536:
            raise ValueError("Coordinator health unavailable")
        value = json.loads(raw)
    if not isinstance(value, dict) or value.get("status") not in {"ready", "held"}:
        raise ValueError("Coordinator health state unrecognized")
    return value


class _NoRedirect(request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def background_busy(endpoint, legacy_marker=None):
    """Conservative scheduling hint; actual request admission happens in proxy."""
    if legacy_marker is not None and Path(legacy_marker).exists():
        return True
    try:
        value = coordinator_state(endpoint)
        return value["status"] != "ready" or int(value.get("queued", 0)) > 0
    except Exception:
        return True


class CoordinatorAdmission:
    def __init__(self, path, purpose="Local inference", *, endpoint,
                 data_dir="", run_id=""):
        coordinator_endpoint(endpoint)
        self.path, self.endpoint = Path(path), endpoint
        self.owner = "coordinator-client:" + str(uuid.uuid4())
        self.value = {"owner": self.owner, "purpose": purpose,
                      "created_utc": datetime.now(timezone.utc).isoformat(),
                      "helper_pid": os.getpid(), "data_dir": str(data_dir),
                      "run_id": run_id, "coordination": "request-proxy"}
        self.held = False

    def acquire(self):
        # Respect a still-active legacy owner while migration is in progress.
        # Never create, replace, release or recover its marker here.
        if self.path.exists():
            return False
        try:
            self.held = coordinator_state(self.endpoint)["status"] == "ready"
        except Exception:
            self.held = False
        return self.held

    def release(self):
        self.held = False
