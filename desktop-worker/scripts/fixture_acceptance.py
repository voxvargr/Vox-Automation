"""Local-only end-to-end acceptance client. Never prints the bearer token or transcript."""
from __future__ import annotations

import argparse
import hashlib
import http.client
import json
import time
import uuid
from pathlib import Path

from vox_call_worker.common import MAX_RESULT, encode_metadata, job_id, json_bytes
from vox_call_worker.config import load_config


def request(config: dict, method: str, path: str, body: bytes | None = None,
            headers: dict | None = None) -> tuple[int, bytes]:
    connection = http.client.HTTPConnection(config["listen"], config["port"], timeout=120)
    values = {"Authorization": "Bearer " + config["token"], **(headers or {})}
    connection.request(method, "/voxcall/v1" + path, body=body, headers=values)
    response = connection.getresponse()
    data = response.read(MAX_RESULT + 1)
    status = response.status
    connection.close()
    if len(data) > MAX_RESULT:
        raise RuntimeError("Fixture response exceeded safe limit")
    return status, data


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--config", required=True, type=Path)
    parser.add_argument("--audio", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--timeout", type=int, default=600)
    args = parser.parse_args()
    config = load_config(args.config)
    if not config["local_only"] or config["listen"] not in {"127.0.0.1", "::1"}:
        raise SystemExit("Fixture acceptance requires an explicit loopback-only config")
    audio = args.audio.resolve(strict=True)
    content = audio.read_bytes()
    digest = hashlib.sha256(content).hexdigest()
    source = str(uuid.uuid5(uuid.NAMESPACE_URL, "vox-public-fixture:" + digest))
    identifier = job_id(source, digest)
    metadata = {"schema": 1, "job_id": identifier, "source_id": source,
                "original_name": audio.name, "audio_sha256": digest,
                "size": len(content), "language": "en"}
    status, data = request(config, "POST", "/jobs", content,
                           {"Content-Length": str(len(content)),
                            "X-Vox-Metadata": encode_metadata(metadata)})
    if status not in {200, 201}:
        raise RuntimeError(f"Fixture admission failed with HTTP {status}")
    deadline = time.monotonic() + args.timeout
    while time.monotonic() < deadline:
        status, data = request(config, "GET", "/jobs/" + identifier)
        if status != 200:
            raise RuntimeError(f"Fixture status failed with HTTP {status}")
        job = json.loads(data)
        if job["state"] == "failed":
            raise RuntimeError("Fixture processing failed: " + job.get("error", "unknown"))
        if job["state"] == "complete":
            break
        time.sleep(2)
    else:
        raise RuntimeError("Fixture processing timed out")
    args.output.mkdir(parents=True, exist_ok=True)
    saved = {}
    for kind, suffix in (("text", ".txt"), ("json", ".transcript.json")):
        status, value = request(config, "GET", f"/jobs/{identifier}/{kind}")
        expected_hash = job["result"][kind + "_sha256"]
        expected_size = job["result"][kind + "_bytes"]
        if status != 200 or len(value) != expected_size or hashlib.sha256(value).hexdigest() != expected_hash:
            raise RuntimeError("Fixture result integrity failed for " + kind)
        target = args.output / (audio.stem + suffix)
        target.write_bytes(value)
        saved[kind] = target
    result = json.loads(saved["json"].read_text(encoding="utf-8"))
    if (result.get("job_id") != identifier or result.get("audio_sha256") != digest
            or result.get("original_name") != audio.name):
        raise RuntimeError("Fixture result identity failed")
    first = saved["text"].read_text(encoding="utf-8").splitlines()[0]
    if first != audio.name:
        raise RuntimeError("Fixture text heading failed")
    ack = {key: job["result"][key] for key in ("text_sha256", "json_sha256")}
    if request(config, "POST", f"/jobs/{identifier}/ack", json_bytes(ack),
               {"Content-Length": str(len(json_bytes(ack)))})[0] != 200:
        raise RuntimeError("Fixture acknowledgement failed")
    print(json.dumps({"job_id": identifier, "state": "complete", "speaker_mode":
                      result["models"].get("diarization"), "text": str(saved["text"]),
                      "json": str(saved["json"])}, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
