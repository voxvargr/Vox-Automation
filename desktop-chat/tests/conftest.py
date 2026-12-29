from __future__ import annotations

import uuid

import pytest


def uid():
    return str(uuid.uuid4())


@pytest.fixture
def config(tmp_path):
    return {"schema": 1, "local_only": True, "listen": "127.0.0.1", "port": 8767,
            "token": "test-token-" + "x" * 48, "allowed_peer_ids": [], "desktop_peer_id": "",
            "data_dir": str(tmp_path / "data"), "coordination_lock": str(tmp_path / "inference.lock"),
            "lmstudio_url": "http://127.0.0.1:1234/v1", "busy_retry_seconds": 0.05,
            "model_index_path": str(tmp_path / "absent-model-index.json")}


def run_body(sid, **updates):
    return {"id": uid(), "session_id": sid, "message": "Please answer this question.",
            "preset": "general", "model": "text-model", "vision_model": "vision-model",
            "web": False, "attachments": [], **updates}
