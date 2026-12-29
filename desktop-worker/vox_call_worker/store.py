from __future__ import annotations

import contextlib
import hashlib
import json
import os
import shutil
import sqlite3
import tempfile
import threading
import time
from pathlib import Path
from typing import BinaryIO

from .common import (HEX, MAX_RESULT, WorkerError, copy_verified, digest_file,
                     json_bytes, safe_name, stream_exact, validate_metadata)
from .runtime_diagnostics import normalize_diagnostic


MAX_PROCESSING_ATTEMPTS = 3
PROCESSING_ERROR = "processing_failed"


class Store:
    def __init__(self, config: dict):
        self.config = config
        self.root = Path(config["data_dir"]).resolve()
        self.root.mkdir(parents=True, exist_ok=True)
        self.jobs_dir = self.root / "jobs"
        self.jobs_dir.mkdir(exist_ok=True)
        self.database = self.root / "queue.sqlite"
        self.upload_lock = threading.Lock()
        self.wake = threading.Event()
        with self.connect() as db:
            db.execute("""CREATE TABLE IF NOT EXISTS jobs (
                job_id TEXT PRIMARY KEY, peer_id TEXT NOT NULL, source_id TEXT NOT NULL,
                original_name TEXT NOT NULL, audio_sha256 TEXT NOT NULL, size INTEGER NOT NULL,
                language TEXT NOT NULL, state TEXT NOT NULL, created REAL NOT NULL,
                updated REAL NOT NULL, attempts INTEGER NOT NULL DEFAULT 0,
                error TEXT NOT NULL DEFAULT '', result TEXT,
                phone_saved INTEGER NOT NULL DEFAULT 0,
                audio_backup TEXT NOT NULL DEFAULT 'not_configured',
                result_backup TEXT NOT NULL DEFAULT 'not_configured',
                backup_error TEXT NOT NULL DEFAULT '')""")
            version = db.execute("PRAGMA user_version").fetchone()[0]
            if version not in (0, 1):
                raise WorkerError("Unsupported private queue schema", 500)
            columns = {row[1] for row in db.execute("PRAGMA table_info(jobs)")}
            if "diagnostic" not in columns:
                db.execute("ALTER TABLE jobs ADD COLUMN diagnostic TEXT NOT NULL DEFAULT '{}'")
            db.execute("PRAGMA user_version=1")

    @contextlib.contextmanager
    def connect(self):
        db = sqlite3.connect(self.database, timeout=30)
        db.row_factory = sqlite3.Row
        try:
            db.execute("PRAGMA journal_mode=WAL")
            db.execute("PRAGMA synchronous=FULL")
            with db:
                yield db
        finally:
            db.close()

    def recover(self) -> int:
        # Only the single processing owner calls this after taking its OS lock.
        with self.connect() as db:
            now = time.time()
            count = db.execute("SELECT COUNT(*) FROM jobs "
                               "WHERE state IN ('transcribing','diarizing','summarizing')").fetchone()[0]
            db.execute("UPDATE jobs SET state='failed', error=?, updated=?, "
                       "result_backup=CASE WHEN result_backup='pending' "
                       "THEN 'not_available' ELSE result_backup END "
                       "WHERE state IN ('transcribing','diarizing','summarizing') AND attempts>=?",
                       (PROCESSING_ERROR, now, MAX_PROCESSING_ATTEMPTS))
            db.execute("UPDATE jobs SET state='queued', error='interrupted_recovered', updated=? "
                       "WHERE state IN ('transcribing','diarizing','summarizing') AND attempts<?",
                       (now, MAX_PROCESSING_ATTEMPTS))
        for row in self.list_jobs():
            if row["state"] == "complete":
                try:
                    self.result_file(row["job_id"], "text", row["peer_id"])
                    self.result_file(row["job_id"], "json", row["peer_id"])
                except (WorkerError, OSError, ValueError, KeyError):
                    self.fail(row["job_id"], "result_integrity_failed")
            if row["audio_backup"] == "pending" or row["result_backup"] == "pending":
                self.backup(row["job_id"])
        return count

    def retry_pending_backups(self) -> int:
        pending = [row["job_id"] for row in self.list_jobs()
                   if row["audio_backup"] == "pending" or row["result_backup"] == "pending"]
        for identifier in pending:
            self.backup(identifier)
        return len(pending)

    def directory(self, identifier: str) -> Path:
        if not HEX.fullmatch(identifier):
            raise WorkerError("Invalid job ID")
        return self.jobs_dir / identifier

    def row(self, identifier: str, peer: str | None = None) -> dict:
        self.directory(identifier)
        with self.connect() as db:
            row = db.execute("SELECT * FROM jobs WHERE job_id=?", (identifier,)).fetchone()
        if row is None or (peer is not None and row["peer_id"] != peer):
            raise WorkerError("Job not found", 404)
        return dict(row)

    def public(self, row: dict) -> dict:
        result = {
            "schema": 1, "kind": "vox-call-job", "job_id": row["job_id"],
            "state": row["state"], "audio_sha256": row["audio_sha256"],
            "original_name": row["original_name"], "source_id": row["source_id"],
            "phone_saved": bool(row["phone_saved"]), "error": row["error"],
            "terminal": row["state"] == "failed",
            "attempts": row["attempts"], "max_attempts": MAX_PROCESSING_ATTEMPTS,
            "backup": {"audio": row["audio_backup"], "result": row["result_backup"],
                       "cloud": "unknown", "error": row["backup_error"]},
        }
        if row["state"] == "complete" and row["result"]:
            result["result"] = json.loads(row["result"])
        try:
            diagnostic = normalize_diagnostic(json.loads(row.get("diagnostic", "{}")))
        except (TypeError, ValueError, RecursionError):
            diagnostic = None
        if diagnostic:
            result["diagnostic"] = diagnostic
        return result

    def admit(self, metadata: dict, stream: BinaryIO, peer: str) -> tuple[dict, bool]:
        metadata = validate_metadata(metadata)
        identifier = metadata["job_id"]
        # Serialize uploads to bound temporary storage and make idempotency atomic.
        with self.upload_lock:
            with self.connect() as db:
                found = db.execute("SELECT * FROM jobs WHERE job_id=?", (identifier,)).fetchone()
                if found is not None:
                    existing = dict(found)
                    if existing["peer_id"] != peer or any(existing[k] != metadata[k] for k in metadata if k != "schema"):
                        raise WorkerError("Job identity conflicts with existing source", 409)
                    # Caller closes the request body/connection; no duplicate ingestion.
                    return self.public(existing), False
                count, total = db.execute("SELECT COUNT(*), COALESCE(SUM(size),0) FROM jobs").fetchone()
                if count >= self.config.get("max_jobs", 1000):
                    raise WorkerError("Queue admission limit reached", 507)
                if total + metadata["size"] > self.config.get("max_total_audio_bytes", 20 * 1024**3):
                    raise WorkerError("Private audio storage limit reached", 507)
            reserve = self.config.get("min_free_bytes", 1024**3)
            if shutil.disk_usage(self.root).free < metadata["size"] * 2 + reserve:
                raise WorkerError("Insufficient worker storage", 507)
            directory = self.directory(identifier)
            directory.mkdir(exist_ok=True)
            fd, temporary = tempfile.mkstemp(prefix="upload-", suffix=".partial", dir=directory)
            try:
                with os.fdopen(fd, "wb") as outgoing:
                    actual = stream_exact(stream, outgoing, metadata["size"])
                if actual != metadata["audio_sha256"]:
                    raise WorkerError("Audio SHA-256 mismatch", 422)
                target = directory / "audio.source"
                if target.exists() and digest_file(target) != actual:
                    raise WorkerError("Private source conflict", 409)
                os.replace(temporary, target)
                now = time.time()
                with self.connect() as db:
                    db.execute("""INSERT INTO jobs
                        (job_id,peer_id,source_id,original_name,audio_sha256,size,language,state,created,updated,
                         audio_backup,result_backup)
                        VALUES (?,?,?,?,?,?,?,'queued',?,?,?,?)""",
                        (identifier, peer, metadata["source_id"], metadata["original_name"], actual,
                         metadata["size"], metadata["language"], now, now,
                         "pending" if self.config.get("backup_dir") else "not_configured",
                         "pending" if self.config.get("backup_dir") else "not_configured"))
                # The durable queue row is the receipt; backup errors are visible separately.
                # Receipt is durable even when backup staging is unavailable.
                self.backup(identifier)
                self.wake.set()
                return self.public(self.row(identifier)), True
            finally:
                Path(temporary).unlink(missing_ok=True)

    def claim(self) -> dict | None:
        with self.connect() as db:
            db.execute("BEGIN IMMEDIATE")
            now = time.time()
            # A prior-version/manual row at the cap must not pin the sequential queue forever.
            db.execute("UPDATE jobs SET state='failed', error=?, updated=?, "
                       "result_backup=CASE WHEN result_backup='pending' "
                       "THEN 'not_available' ELSE result_backup END "
                       "WHERE state='queued' AND attempts>=?",
                       (PROCESSING_ERROR, now, MAX_PROCESSING_ATTEMPTS))
            row = db.execute("SELECT * FROM jobs WHERE state='queued' AND attempts<? "
                             "ORDER BY created LIMIT 1", (MAX_PROCESSING_ATTEMPTS,)).fetchone()
            if row is None:
                return None
            db.execute("UPDATE jobs SET state='transcribing', attempts=attempts+1, error='',updated=? WHERE job_id=?",
                       (now, row["job_id"]))
            identifier = row["job_id"]
        claimed = self.row(identifier)
        try:
            audio = self.directory(identifier) / "audio.source"
            valid = (audio.exists() and audio.stat().st_size == claimed["size"]
                     and digest_file(audio) == claimed["audio_sha256"])
        except (OSError, WorkerError):
            valid = False
        if not valid:
            self.fail(identifier, "audio_integrity_failed")
            # claim() reports no runnable row; wake the sequential loop so it
            # immediately checks the next queued job instead of appearing idle.
            self.wake.set()
            return None
        return claimed

    def progress(self, identifier: str, state: str) -> None:
        if state not in {"transcribing", "diarizing", "summarizing"}:
            raise ValueError("Invalid processing state")
        with self.connect() as db:
            db.execute("UPDATE jobs SET state=?,updated=? WHERE job_id=?", (state, time.time(), identifier))

    def fail(self, identifier: str, code: str) -> None:
        with self.connect() as db:
            db.execute("UPDATE jobs SET state='failed',error=?,diagnostic='{}',updated=?,"
                       "result_backup=CASE WHEN result_backup='pending' "
                       "THEN 'not_available' ELSE result_backup END WHERE job_id=?",
                       (code, time.time(), identifier))

    def diagnostic(self, identifier: str, value: dict | None) -> None:
        """Save only an allowlisted runtime classification, never tool/model text."""
        normalized = normalize_diagnostic(value)
        with self.connect() as db:
            db.execute("UPDATE jobs SET diagnostic=?,updated=? WHERE job_id=?",
                       (json.dumps(normalized or {}), time.time(), identifier))

    def processing_failed(self, identifier: str, diagnostic: dict | None = None) -> bool:
        """Record one failed processing attempt and return whether it was requeued."""
        diagnostic_data = json.dumps(normalize_diagnostic(diagnostic) or {})
        with self.connect() as db:
            row = db.execute("SELECT state,attempts FROM jobs WHERE job_id=?", (identifier,)).fetchone()
            if row is None:
                raise WorkerError("Job not found", 404)
            if row["state"] not in {"transcribing", "diarizing", "summarizing"}:
                raise WorkerError("Unexpected processing failure state", 500)
            retry = row["attempts"] < MAX_PROCESSING_ATTEMPTS
            if retry:
                db.execute("UPDATE jobs SET state='queued',error=?,diagnostic=?,updated=? WHERE job_id=?",
                           (PROCESSING_ERROR, diagnostic_data, time.time(), identifier))
            else:
                db.execute("UPDATE jobs SET state='failed',error=?,diagnostic=?,updated=?,"
                           "result_backup=CASE WHEN result_backup='pending' "
                           "THEN 'not_available' ELSE result_backup END WHERE job_id=?",
                           (PROCESSING_ERROR, diagnostic_data, time.time(), identifier))
        if retry:
            self.wake.set()
        return retry

    def complete(self, identifier: str, diagnostic: dict | None = None) -> None:
        row = self.row(identifier)
        if row["state"] != "summarizing":
            raise WorkerError("Unexpected completion state", 500)
        directory = self.directory(identifier)
        result = {}
        for key, filename in (("text", "result.txt"), ("json", "result.transcript.json")):
            path = directory / filename
            size = path.stat().st_size
            if not 0 < size <= MAX_RESULT:
                raise WorkerError("Result outside size limit", 500)
            result[key + "_sha256"] = digest_file(path)
            result[key + "_bytes"] = size
        value = json.loads((directory / "result.transcript.json").read_text(encoding="utf-8"))
        if (value.get("kind") != "vox-call-transcript" or value.get("schema") != 1 or
                any(value.get(key) != row[key] for key in ("job_id", "source_id", "audio_sha256", "original_name", "language"))):
            raise WorkerError("Result identity invalid", 500)
        with self.connect() as db:
            db.execute("UPDATE jobs SET state='complete',result=?,error='',diagnostic=?,updated=? WHERE job_id=?",
                       (json.dumps(result), json.dumps(normalize_diagnostic(diagnostic) or {}),
                        time.time(), identifier))
        self.backup(identifier)

    def result_file(self, identifier: str, kind: str, peer: str) -> tuple[Path, str]:
        row = self.row(identifier, peer)
        if row["state"] != "complete":
            raise WorkerError("Result is not complete", 409)
        if kind not in {"text", "json"}:
            raise WorkerError("Unknown result type", 404)
        name = "result.txt" if kind == "text" else "result.transcript.json"
        path = self.directory(identifier) / name
        try:
            result = json.loads(row["result"])
            valid = (path.exists() and path.stat().st_size == result[kind + "_bytes"]
                     and digest_file(path) == result[kind + "_sha256"])
        except (OSError, WorkerError, ValueError, KeyError, TypeError):
            valid = False
        if not valid:
            self.fail(identifier, "result_integrity_failed")
            raise WorkerError("Stored result integrity failed", 500)
        return path, result[kind + "_sha256"]

    def acknowledge(self, identifier: str, peer: str, value: dict) -> dict:
        row = self.row(identifier, peer)
        if row["state"] != "complete":
            raise WorkerError("Result is not complete", 409)
        result = json.loads(row["result"])
        if any(value.get(k) != result[k] for k in ("text_sha256", "json_sha256")):
            raise WorkerError("Saved result digest mismatch", 409)
        with self.connect() as db:
            db.execute("UPDATE jobs SET phone_saved=1,updated=? WHERE job_id=?", (time.time(), identifier))
        return self.public(self.row(identifier))

    def retry(self, identifier: str) -> None:
        row = self.row(identifier)
        if row["state"] != "failed":
            raise WorkerError("Only failed jobs can be retried", 409)
        if row["attempts"] >= MAX_PROCESSING_ATTEMPTS:
            raise WorkerError("Processing attempt limit reached", 409)
        audio = self.directory(identifier) / "audio.source"
        if not audio.exists() or audio.stat().st_size != row["size"] or digest_file(audio) != row["audio_sha256"]:
            raise WorkerError("Private audio must be repaired before retry", 409)
        result_backup = "pending" if self.config.get("backup_dir") else "not_configured"
        with self.connect() as db:
            db.execute("UPDATE jobs SET state='queued',error='',diagnostic='{}',updated=?,result_backup=? "
                       "WHERE job_id=? AND state='failed'",
                       (time.time(), result_backup, identifier))
        self.wake.set()

    def list_jobs(self) -> list[dict]:
        with self.connect() as db:
            return [dict(row) for row in db.execute("SELECT * FROM jobs ORDER BY created DESC LIMIT 1000")]

    def backup(self, identifier: str) -> None:
        configured = self.config.get("backup_dir")
        if not configured:
            return
        row = self.row(identifier)
        directory = self.directory(identifier)
        target = Path(configured).resolve() / identifier
        original = safe_name(row["original_name"])
        try:
            copy_verified(directory / "audio.source", target / original, row["audio_sha256"])
            with self.connect() as db:
                db.execute("UPDATE jobs SET audio_backup='staged_locally',backup_error='' WHERE job_id=?", (identifier,))
            if row["state"] == "complete":
                stem = Path(original).stem
                result = json.loads(row["result"])
                copy_verified(directory / "result.txt", target / (stem + ".txt"), result["text_sha256"])
                copy_verified(directory / "result.transcript.json", target / (stem + ".transcript.json"), result["json_sha256"])
                with self.connect() as db:
                    db.execute("UPDATE jobs SET result_backup='staged_locally',backup_error='' WHERE job_id=?", (identifier,))
        except (OSError, WorkerError, sqlite3.Error):
            with self.connect() as db:
                db.execute("UPDATE jobs SET backup_error='backup_staging_failed' WHERE job_id=?", (identifier,))
