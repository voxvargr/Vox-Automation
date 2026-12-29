"""Durable per-peer chat state. SPDX-License-Identifier: GPL-3.0-or-later."""
from __future__ import annotations

import datetime
import json
import sqlite3
from pathlib import Path
from collections.abc import Callable

from .common import ChatError, TERMINAL, digest, json_bytes, validate_system_prompt
from .prompts import DEFAULT_PROMPTS
from .consent import is_model_question, resolve_permission


def now() -> str:
    return datetime.datetime.now(datetime.timezone.utc).isoformat()


class Store:
    def __init__(self, root: Path):
        self.root = Path(root)
        self.root.mkdir(parents=True, exist_ok=True)
        self.upload_dir = self.root / "uploads"
        self.upload_dir.mkdir(exist_ok=True)
        self.db = sqlite3.connect(self.root / "chat.sqlite")
        self.db.row_factory = sqlite3.Row
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("PRAGMA foreign_keys=ON")
        self.db.executescript("""
        CREATE TABLE IF NOT EXISTS sessions (
            peer TEXT NOT NULL,id TEXT NOT NULL,title TEXT NOT NULL,
            created_at TEXT NOT NULL,updated_at TEXT NOT NULL,PRIMARY KEY(peer,id));
        CREATE TABLE IF NOT EXISTS uploads (
            peer TEXT NOT NULL,id TEXT NOT NULL,session_id TEXT NOT NULL,
            metadata TEXT NOT NULL,path TEXT NOT NULL,extracted TEXT NOT NULL,
            PRIMARY KEY(peer,id),FOREIGN KEY(peer,session_id) REFERENCES sessions(peer,id));
        CREATE TABLE IF NOT EXISTS runs (
            peer TEXT NOT NULL,id TEXT NOT NULL,session_id TEXT NOT NULL,
            body TEXT NOT NULL,body_hash TEXT NOT NULL,status TEXT NOT NULL,
            phase TEXT NOT NULL,text TEXT NOT NULL DEFAULT '',sources TEXT NOT NULL DEFAULT '[]',
            error TEXT NOT NULL DEFAULT '',seq INTEGER NOT NULL DEFAULT 1,
            created_at TEXT NOT NULL,updated_at TEXT NOT NULL,PRIMARY KEY(peer,id),
            FOREIGN KEY(peer,session_id) REFERENCES sessions(peer,id));
        CREATE TABLE IF NOT EXISTS messages (
            ordinal INTEGER PRIMARY KEY AUTOINCREMENT,peer TEXT NOT NULL,session_id TEXT NOT NULL,
            run_id TEXT NOT NULL,role TEXT NOT NULL,content TEXT NOT NULL,sources TEXT NOT NULL,
            attachments TEXT NOT NULL,UNIQUE(peer,run_id,role),
            FOREIGN KEY(peer,session_id) REFERENCES sessions(peer,id));
        CREATE INDEX IF NOT EXISTS pending_runs ON runs(status,created_at);
        CREATE TABLE IF NOT EXISTS reservations (
            owner TEXT PRIMARY KEY,peer TEXT NOT NULL,run_id TEXT NOT NULL,
            marker TEXT NOT NULL,released INTEGER NOT NULL DEFAULT 0);
        CREATE TABLE IF NOT EXISTS run_knowledge (
            peer TEXT NOT NULL,run_id TEXT NOT NULL,context TEXT NOT NULL,
            PRIMARY KEY(peer,run_id),FOREIGN KEY(peer,run_id) REFERENCES runs(peer,id));
        CREATE TABLE IF NOT EXISTS session_knowledge (
            peer TEXT NOT NULL,session_id TEXT NOT NULL,primary_edition TEXT,
            PRIMARY KEY(peer,session_id),FOREIGN KEY(peer,session_id) REFERENCES sessions(peer,id));
        CREATE TABLE IF NOT EXISTS conclusion_outbox (
            peer TEXT NOT NULL,run_id TEXT NOT NULL,payload TEXT NOT NULL,saved INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(peer,run_id),FOREIGN KEY(peer,run_id) REFERENCES runs(peer,id));
        CREATE TABLE IF NOT EXISTS search_offers (
            peer TEXT NOT NULL,session_id TEXT NOT NULL,run_id TEXT NOT NULL,body TEXT NOT NULL,
            PRIMARY KEY(peer,session_id),FOREIGN KEY(peer,session_id) REFERENCES sessions(peer,id));
        CREATE TABLE IF NOT EXISTS run_web_permission (
            peer TEXT NOT NULL,run_id TEXT NOT NULL,body TEXT NOT NULL,
            PRIMARY KEY(peer,run_id),FOREIGN KEY(peer,run_id) REFERENCES runs(peer,id));
        CREATE TABLE IF NOT EXISTS run_grounding_events (
            peer TEXT NOT NULL,run_id TEXT NOT NULL,event TEXT NOT NULL,payload TEXT NOT NULL,created_at TEXT NOT NULL,
            PRIMARY KEY(peer,run_id,event),FOREIGN KEY(peer,run_id) REFERENCES runs(peer,id));
        """)
        if "diagnostic" not in {row[1] for row in self.db.execute("PRAGMA table_info(runs)")}:
            with self.db:
                self.db.execute("ALTER TABLE runs ADD COLUMN diagnostic TEXT NOT NULL DEFAULT '{}'")
        if "resolved_prompt" not in {row[1] for row in self.db.execute("PRAGMA table_info(runs)")}:
            # Older runs retain the styles the earlier helper used, not today's settings.
            # Raw request bodies/hashes remain untouched for durable retry comparison.
            with self.db:
                self.db.execute("ALTER TABLE runs ADD COLUMN resolved_prompt TEXT NOT NULL DEFAULT ''")
                for row in self.db.execute("SELECT peer,id,body FROM runs"):
                    preset = json.loads(row["body"])["preset"]
                    self.db.execute("UPDATE runs SET resolved_prompt=? WHERE peer=? AND id=?",
                                    (DEFAULT_PROMPTS[preset], row["peer"], row["id"]))
        # Accepted pending work survives restart; an interrupted inference is never replayed.
        self.db.execute("UPDATE runs SET status='interrupted',phase='interrupted',"
                        "error='helper_restarted',seq=seq+1,updated_at=? "
                        "WHERE status IN ('running','stopping')", (now(),))
        self.db.commit()

    def close(self):
        self.db.close()

    def session(self, peer: str, sid: str) -> dict:
        row = self.db.execute("SELECT id,title,created_at,updated_at FROM sessions WHERE peer=? AND id=?",
                              (peer, sid)).fetchone()
        if row is None:
            raise ChatError("not_found", 404)
        return {**dict(row), "primary_edition": self.session_edition(peer, sid), "preset": self.session_preset(peer, sid)}

    def create_session(self, peer: str, sid: str, title: str) -> dict:
        existing = self.db.execute("SELECT title FROM sessions WHERE peer=? AND id=?", (peer, sid)).fetchone()
        if existing:
            if existing[0] != title:
                raise ChatError("session_conflict", 409)
        else:
            stamp = now()
            with self.db:
                self.db.execute("INSERT INTO sessions VALUES(?,?,?,?,?)", (peer, sid, title, stamp, stamp))
        return self.session(peer, sid)

    def sessions(self, peer: str) -> list[dict]:
        return [{**dict(r), "primary_edition": self.session_edition(peer, r["id"]), "preset": self.session_preset(peer, r["id"])} for r in self.db.execute(
            "SELECT id,title,updated_at FROM sessions WHERE peer=? ORDER BY updated_at DESC LIMIT 100", (peer,))]

    def session_preset(self, peer: str, sid: str) -> str:
        # Read-only classification of historical runs; never migrate frozen body/hash/prompt data.
        row = self.db.execute("SELECT body FROM runs WHERE peer=? AND session_id=? ORDER BY rowid DESC LIMIT 1", (peer, sid)).fetchone()
        return "dnd" if row and json.loads(row["body"]).get("preset") == "dnd" else "general"

    def session_edition(self, peer: str, sid: str) -> str | None:
        row = self.db.execute("SELECT primary_edition FROM session_knowledge WHERE peer=? AND session_id=?",
                              (peer, sid)).fetchone()
        return row[0] if row else None

    def search_offer(self, peer: str, sid: str) -> dict | None:
        row = self.db.execute("SELECT body FROM search_offers WHERE peer=? AND session_id=?", (peer, sid)).fetchone()
        return json.loads(row[0]) if row else None

    def latest_question(self, peer: str, sid: str) -> str | None:
        for row in self.db.execute("SELECT id,body FROM runs WHERE peer=? AND session_id=? ORDER BY rowid DESC", (peer, sid)):
            if is_model_question(json.loads(row["body"])):
                return row["id"]
        return None

    def web_permission(self, peer: str, rid: str) -> dict:
        row = self.db.execute("SELECT body FROM run_web_permission WHERE peer=? AND run_id=?", (peer, rid)).fetchone()
        if row:
            return json.loads(row[0])
        # Legacy queued runs have no application-created offer to accept. Freeze explicit authority only.
        row = self.db.execute("SELECT body FROM runs WHERE peer=? AND id=?", (peer, rid)).fetchone()
        if not row:
            raise ChatError("not_found", 404)
        body = json.loads(row[0])
        permission = resolve_permission(body["message"], body["web"]) if body["preset"] == "dnd" else {"authorized": False, "via": "none", "query": body["message"]}
        with self.db:
            self.db.execute("INSERT OR IGNORE INTO run_web_permission VALUES(?,?,?)", (peer, rid, json_bytes(permission).decode()))
        return permission

    def knowledge_context(self, peer: str, rid: str) -> dict | None:
        row = self.db.execute("SELECT context FROM run_knowledge WHERE peer=? AND run_id=?", (peer, rid)).fetchone()
        return json.loads(row[0]) if row else None

    def record_knowledge(self, peer: str, rid: str, context: dict):
        """Freeze resolved evidence separately from the original idempotent request."""
        run = self.snapshot(peer, rid)
        encoded = json_bytes(context).decode()
        previous = self.knowledge_context(peer, rid)
        if previous is not None:
            if previous != context:
                raise ChatError("knowledge_context_conflict", 409)
            return
        with self.db:
            self.db.execute("INSERT INTO run_knowledge VALUES(?,?,?)", (peer, rid, encoded))
            if context.get("primary_edition"):
                self.db.execute("INSERT INTO session_knowledge VALUES(?,?,?) ON CONFLICT(peer,session_id) "
                                "DO UPDATE SET primary_edition=excluded.primary_edition",
                                (peer, run["session_id"], context["primary_edition"]))
            self.db.execute("UPDATE runs SET seq=seq+1 WHERE peer=? AND id=?", (peer, rid))

    def stage_conclusion(self, peer: str, rid: str, payload: dict):
        encoded = json_bytes(payload).decode()
        row = self.db.execute("SELECT payload FROM conclusion_outbox WHERE peer=? AND run_id=?", (peer, rid)).fetchone()
        if row and row[0] != encoded:
            raise ChatError("conclusion_conflict", 409)
        with self.db:
            self.db.execute("INSERT OR IGNORE INTO conclusion_outbox(peer,run_id,payload) VALUES(?,?,?)", (peer, rid, encoded))

    def record_grounding_event(self, peer: str, rid: str, event: str, payload: dict):
        """Append immutable review evidence, separate from accepted requests/context."""
        self.snapshot(peer, rid)  # The exact peer/run must already exist.
        if event not in {"draft_terminal", "review_intent", "review_terminal", "decision"}:
            raise ChatError("grounding_event_invalid")
        encoded = json_bytes(payload).decode()
        if len(encoded.encode()) > 65536:
            raise ChatError("grounding_event_too_large")
        old = self.db.execute("SELECT payload FROM run_grounding_events WHERE peer=? AND run_id=? AND event=?",
                              (peer, rid, event)).fetchone()
        if old and old[0] != encoded:
            raise ChatError("grounding_event_conflict", 409)
        with self.db:
            self.db.execute("INSERT OR IGNORE INTO run_grounding_events VALUES(?,?,?,?,?)", (peer, rid, event, encoded, now()))

    def pending_conclusions(self) -> list[tuple[str, str, dict]]:
        return [(r["peer"], r["run_id"], json.loads(r["payload"])) for r in self.db.execute(
            "SELECT peer,run_id,payload FROM conclusion_outbox WHERE saved=0 ORDER BY rowid LIMIT 10")]

    def conclusion_saved(self, peer: str, rid: str):
        with self.db:
            self.db.execute("UPDATE conclusion_outbox SET saved=1 WHERE peer=? AND run_id=?", (peer, rid))
            self.db.execute("UPDATE runs SET seq=seq+1 WHERE peer=? AND id=?", (peer, rid))

    def upload(self, peer: str, aid: str, sid: str | None = None) -> dict:
        row = self.db.execute("SELECT * FROM uploads WHERE peer=? AND id=?", (peer, aid)).fetchone()
        if row is None or (sid is not None and row["session_id"] != sid):
            raise ChatError("not_found", 404)
        result = dict(row)
        result["attachment"] = {k: v for k, v in json.loads(row["metadata"]).items() if k != "session_id"}
        return result

    def existing_upload(self, peer: str, metadata: dict) -> dict | None:
        try:
            value = self.upload(peer, metadata["id"])
        except ChatError:
            return None
        if json.loads(value["metadata"]) != metadata:
            raise ChatError("attachment_conflict", 409)
        return value["attachment"]

    def upload_bytes(self, peer: str) -> int:
        return sum(json.loads(row[0])["size"] for row in self.db.execute("SELECT metadata FROM uploads WHERE peer=?", (peer,)))

    def save_upload(self, peer: str, metadata: dict, path: Path, extracted: str) -> dict:
        old = self.existing_upload(peer, metadata)
        if old:
            return old
        with self.db:
            self.db.execute("INSERT INTO uploads VALUES(?,?,?,?,?,?)", (
                peer, metadata["id"], metadata["session_id"], json_bytes(metadata).decode(), str(path), extracted))
        return self.upload(peer, metadata["id"])["attachment"]

    def snapshot(self, peer: str, rid: str) -> dict:
        row = self.db.execute("SELECT * FROM runs WHERE peer=? AND id=?", (peer, rid)).fetchone()
        if row is None:
            raise ChatError("not_found", 404)
        value = {"id": row["id"], "session_id": row["session_id"], "status": row["status"],
                "phase": row["phase"], "text": row["text"], "sources": json.loads(row["sources"]),
                "error": row["error"], "seq": row["seq"]}
        report = json.loads(row["diagnostic"])
        if report:
            value["diagnostic"] = report
        context = self.knowledge_context(peer, rid)
        if context is not None:
            value["knowledge"] = {key: context.get(key) for key in (
                "primary_edition", "generation", "needs_edition", "needs_web_offer", "review_count", "web_requested")}
            saved = self.db.execute("SELECT saved FROM conclusion_outbox WHERE peer=? AND run_id=?", (peer, rid)).fetchone()
            if saved:
                value["knowledge"]["conclusion_saved"] = bool(saved[0])
        return value

    def create_run(self, peer: str, value: dict, *, resolve_prompt: Callable[[], str] | None = None) -> dict:
        sid, rid = value["session_id"], value["id"]
        body = json_bytes(value)
        row = self.db.execute("SELECT body_hash FROM runs WHERE peer=? AND id=?", (peer, rid)).fetchone()
        if row:
            if row[0] != digest(body):
                raise ChatError("run_conflict", 409)
            return self.snapshot(peer, rid)
        resolved_prompt = validate_system_prompt(resolve_prompt() if resolve_prompt else
                                                value.get("system_prompt", DEFAULT_PROMPTS[value["preset"]]))
        self.session(peer, sid)
        attachments = [self.upload(peer, aid, sid)["attachment"] for aid in value["attachments"]]
        if sum(item["size"] for item in attachments) > 50 * 1024 * 1024:
            raise ChatError("attachments_too_large", 413)
        stamp = now()
        with self.db:
            # Bound one conversation's pending queue and overall disk admission per phone.
            count = self.db.execute("SELECT count(*) FROM runs WHERE peer=? AND status NOT IN "
                                    "('completed','failed','interrupted','cancelled')", (peer,)).fetchone()[0]
            if count >= 20:
                raise ChatError("queue_full", 429)
            self.db.execute("INSERT INTO runs(peer,id,session_id,body,body_hash,status,phase,created_at,updated_at,resolved_prompt) "
                            "VALUES(?,?,?,?,?,'queued','queued',?,?,?)", (
                                peer, rid, sid, body.decode(), digest(body), stamp, stamp, resolved_prompt))
            if is_model_question(value):
                offer = self.search_offer(peer, sid) if value["preset"] == "dnd" and not value["attachments"] else None
                permission = resolve_permission(value["message"], value["web"], edition=self.session_edition(peer, sid), offer=offer)
                if value["preset"] != "dnd":
                    permission = {"authorized": False, "via": "none", "query": value["message"]}
                self.db.execute("INSERT INTO run_web_permission VALUES(?,?,?)", (peer, rid, json_bytes(permission).decode()))
                self.db.execute("DELETE FROM search_offers WHERE peer=? AND session_id=?", (peer, sid))
            self.db.execute("INSERT INTO messages(peer,session_id,run_id,role,content,sources,attachments) "
                            "VALUES(?,?,?,'user',?,'[]',?)", (peer, sid, rid, value["message"], json_bytes(attachments).decode()))
            self.db.execute("UPDATE sessions SET updated_at=? WHERE peer=? AND id=?", (stamp, peer, sid))
        return self.snapshot(peer, rid)

    def run_prompt(self, peer: str, rid: str) -> str:
        row = self.db.execute("SELECT resolved_prompt FROM runs WHERE peer=? AND id=?", (peer, rid)).fetchone()
        if row is None:
            raise ChatError("not_found", 404)
        return row[0]

    def pending(self, *, predicate: Callable[[dict], bool] | None = None):
        rows = self.db.execute("SELECT peer,id,body FROM runs WHERE status IN ('queued','resource_busy') "
                               "ORDER BY created_at,id")
        for row in rows:
            body = json.loads(row["body"])
            if predicate is None or predicate(body):
                return row["peer"], row["id"], body
        return None

    def pending_control(self):
        row = self.db.execute("SELECT r.peer,r.id,r.body FROM runs r JOIN run_web_permission p ON p.peer=r.peer AND p.run_id=r.id "
                              "WHERE r.status IN ('queued','resource_busy') AND json_extract(p.body,'$.via')='declined_offer' "
                              "ORDER BY r.created_at,r.id LIMIT 1").fetchone()
        return (row["peer"], row["id"], json.loads(row["body"])) if row else None

    def update(self, peer: str, rid: str, *, search_offer=None, **values) -> dict:
        if not values or not set(values) <= {"status", "phase", "text", "sources", "error", "diagnostic"}:
            raise ValueError("Invalid run update")
        prior = self.snapshot(peer, rid)
        if prior["status"] in TERMINAL:
            return prior
        if all(prior.get(k) == v for k, v in values.items()):
            return prior
        data = {k: json_bytes(v).decode() if k in {"sources", "diagnostic"} else v for k, v in values.items()}
        with self.db:
            columns = ",".join(k + "=?" for k in data)
            self.db.execute(f"UPDATE runs SET {columns},seq=seq+1,updated_at=? WHERE peer=? AND id=?",
                            (*data.values(), now(), peer, rid))
            if values.get("status") == "completed":
                row = self.snapshot(peer, rid)
                self.db.execute("INSERT OR IGNORE INTO messages(peer,session_id,run_id,role,content,sources,attachments) "
                                "VALUES(?,?,?,'assistant',?,?,'[]')", (
                                    peer, row["session_id"], rid, row["text"], json_bytes(row["sources"]).decode()))
                self.db.execute("UPDATE sessions SET updated_at=? WHERE peer=? AND id=?", (now(), peer, row["session_id"]))
                if search_offer is not None and self.latest_question(peer, row["session_id"]) == rid:
                    self.db.execute("INSERT INTO search_offers VALUES(?,?,?,?) ON CONFLICT(peer,session_id) DO UPDATE SET run_id=excluded.run_id,body=excluded.body",
                                    (peer, row["session_id"], rid, json_bytes(search_offer).decode()))
        return self.snapshot(peer, rid)

    def history(self, peer: str, sid: str, *, before_run: str | None = None) -> list[dict]:
        boundary = None
        if before_run:
            row = self.db.execute("SELECT rowid FROM runs WHERE peer=? AND id=?", (peer, before_run)).fetchone()
            if not row:
                raise ChatError("not_found", 404)
            boundary = row[0]
        rows = self.db.execute(
            "SELECT m.*,r.status AS run_status,r.run_order FROM messages m JOIN "
            "(SELECT rowid AS run_order,id,peer,status FROM runs WHERE peer=? AND session_id=? "
            "AND (? IS NULL OR rowid<?) AND (?=0 OR status='completed') ORDER BY rowid DESC LIMIT 100) r "
            "ON r.peer=m.peer AND r.id=m.run_id ORDER BY r.run_order,CASE m.role WHEN 'user' THEN 0 ELSE 1 END",
            (peer, sid, boundary, boundary, int(before_run is not None)))
        result = []
        for row in rows:
            if boundary is not None and row["run_order"] >= boundary:
                break
            # Unfinished/failed user turns remain visible, but never become model history.
            if before_run and row["run_status"] != "completed":
                continue
            result.append({"role": row["role"], "content": row["content"], "sources": json.loads(row["sources"]),
                           "attachments": json.loads(row["attachments"])})
        return result

    def session_detail(self, peer: str, sid: str) -> dict:
        session = self.session(peer, sid)
        all_messages = self.history(peer, sid)
        messages, budget = [], 350000
        for item in reversed(all_messages):
            size = len(json_bytes(item))
            if size > budget:
                break
            messages.insert(0, item)
            budget -= size
        runs, budget = [], 450000
        for row in self.db.execute("SELECT id FROM runs WHERE peer=? AND session_id=? ORDER BY created_at DESC LIMIT 20", (peer, sid)):
            item = self.snapshot(peer, row[0])
            size = len(json_bytes(item))
            if size > budget:
                break
            runs.append(item)
            budget -= size
        total_messages = self.db.execute("SELECT count(*) FROM messages WHERE peer=? AND session_id=?", (peer, sid)).fetchone()[0]
        return {"session": session, "messages": messages, "runs": runs,
                "history_truncated": len(messages) != total_messages}

    def latest_attachments(self, peer: str, sid: str, before_run: str) -> list[str]:
        """Server-derived recent attachment context; never a model-selected file/path."""
        row = self.db.execute(
            "SELECT m.attachments FROM messages m JOIN runs r ON r.peer=m.peer AND r.id=m.run_id "
            "WHERE m.peer=? AND m.session_id=? AND m.role='user' AND m.attachments!='[]' "
            "AND r.status='completed' AND r.rowid<(SELECT rowid FROM runs WHERE peer=? AND id=?) "
            "ORDER BY r.rowid DESC LIMIT 1", (peer, sid, peer, before_run)).fetchone()
        return [item["id"] for item in json.loads(row[0])] if row else []

    def save_vision(self, peer: str, aid: str, description: str, model: str) -> None:
        record = self.upload(peer, aid)
        memory = {"kind": "image_description", "model": model, "sha256": record["attachment"]["sha256"],
                  "description": description, "limitations": "Lossy local image description; reattach the original for new visual details."}
        with self.db:
            self.db.execute("UPDATE uploads SET extracted=? WHERE peer=? AND id=?", (json_bytes(memory).decode(), peer, aid))

    def reservation(self, peer: str, rid: str, marker: dict):
        with self.db:
            self.db.execute("INSERT INTO reservations(owner,peer,run_id,marker) VALUES(?,?,?,?)", (
                marker["owner"], peer, rid, json_bytes(marker).decode()))

    def release_reservation(self, owner: str):
        with self.db:
            self.db.execute("UPDATE reservations SET released=1 WHERE owner=?", (owner,))
