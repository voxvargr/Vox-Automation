from __future__ import annotations

import datetime

import pytest

from vox_chat.common import ChatError
from vox_chat.engine import bounded_context, evidence_budget, request_instructions, WEB_LABEL
from vox_chat.store import Store

from conftest import run_body, uid


def test_queued_turns_keep_completed_pair_in_admission_order(tmp_path):
    store = Store(tmp_path)
    sid = uid()
    store.create_session("peer", sid, "Chat")
    a, b = run_body(sid, message="first"), run_body(sid, message="second")
    store.create_run("peer", a)
    store.create_run("peer", b)
    store.update("peer", a["id"], status="completed", text="first answer")
    history = store.history("peer", sid, before_run=b["id"])
    assert [(m["role"], m["content"]) for m in history] == [("user", "first"), ("assistant", "first answer")]
    assert [m["content"] for m in store.history("peer", sid)] == ["first", "first answer", "second"]
    store.close()


def test_restart_interrupts_inflight_preserves_pending_and_partial(tmp_path):
    store = Store(tmp_path)
    sid = uid()
    store.create_session("peer", sid, "Chat")
    a, b = run_body(sid), run_body(sid)
    store.create_run("peer", a)
    store.create_run("peer", b)
    store.update("peer", a["id"], status="running", text="partial answer")
    store.close()
    restored = Store(tmp_path)
    assert restored.snapshot("peer", a["id"])["status"] == "interrupted"
    assert restored.snapshot("peer", a["id"])["text"] == "partial answer"
    assert restored.pending()[1] == b["id"]
    assert restored.history("peer", sid, before_run=b["id"]) == []
    restored.close()


def test_context_omits_whole_old_turns_with_notice_and_bounds_utf8():
    history = [{"role": "user", "content": "x" * 10000}, {"role": "assistant", "content": "y" * 10000},
               {"role": "user", "content": "recent question"}, {"role": "assistant", "content": "recent answer"}]
    result = bounded_context(history, "current", "document", limit=16000)
    assert "Older complete" in result[0]["content"]
    assert [m["content"] for m in result[1:-1]] == ["recent question", "recent answer"]
    with pytest.raises(ChatError, match="context_too_large"):
        bounded_context([], "😀" * 5000, "", limit=16000)


def test_current_request_clock_and_app_retrieval_attribution_are_explicit():
    clock = datetime.datetime(2026, 11, 6, 7, 20, tzinfo=datetime.timezone(datetime.timedelta(hours=-6)))
    result = bounded_context([], "What's the weather today?", "[S1] Forecast evidence", now=clock)
    system = result[0]["content"]
    assert "2026-11-06T07:20:00-06:00" in system
    assert "retrieved by the app, not supplied as excerpts by the user" in system
    assert "forecast location's timezone" in system
    assert "not send the user to a website instead" in system
    with pytest.raises(ValueError, match="timezone"):
        bounded_context([], "today?", "", now=datetime.datetime(2026, 11, 6))


def test_web_evidence_budget_includes_system_clock_local_context_and_utf8():
    clock = datetime.datetime(2026, 11, 6, tzinfo=datetime.timezone.utc)
    local = ["Attached document: " + "é" * 100]
    question = "Find current evidence"
    budget = evidence_budget(question, local, 16384, clock)
    evidence = "e" * budget
    history = [{"role": "user", "content": "old" * 4000},
               {"role": "assistant", "content": "answer" * 4000}]
    messages = bounded_context(history, question, "\n\n".join([*local, WEB_LABEL + evidence]),
                               limit=16384, now=clock)
    assert sum(len(row["content"].encode("utf-8")) for row in messages) <= 16384 - 8000
    assert "Older complete" in messages[0]["content"]
    with pytest.raises(ChatError, match="context_too_large"):
        evidence_budget("x" * 8000, [], 16384, clock)


def test_nearly_full_nonweb_request_cannot_overflow_with_history_notice():
    clock = datetime.datetime(2026, 11, 6, tzinfo=datetime.timezone.utc)
    question = "x" * (16000 - 8000 - len(request_instructions(clock).encode("utf-8")) - 10)
    bounded_context([], question, "", limit=16000, now=clock)
    with pytest.raises(ChatError, match="context_too_large"):
        bounded_context([{"role": "user", "content": "earlier"}], question, "", limit=16000, now=clock)
