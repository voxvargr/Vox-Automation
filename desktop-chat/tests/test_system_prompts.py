from __future__ import annotations

import datetime
import json
import os
import sqlite3
from pathlib import Path

import pytest

from vox_chat.common import (ChatError, PREFIX, digest, json_bytes, validate_run,
                             validate_system_prompt)
from vox_chat.engine import bounded_context, evidence_budget, request_instructions, WEB_LABEL
from vox_chat.prompts import DEFAULT_PROMPTS, PromptSettings
from vox_chat.server import ENGINE, PROMPTS, STORE
from vox_chat.store import Store

from conftest import run_body, uid
from test_protocol import FakeLM, FakeResearch, client_for, session, wait_status


def write_prompts(path: Path, **updates):
    path.write_text(json.dumps({**DEFAULT_PROMPTS, **updates}, ensure_ascii=False), encoding="utf-8")


@pytest.mark.parametrize("prompt", ["", "Be concise.", "x" * 2000, "😀" * 2000])
def test_optional_prompt_accepts_explicit_empty_and_exact_limits(prompt):
    body = run_body(uid(), system_prompt=prompt)
    assert validate_run(body) == body
    assert validate_system_prompt(prompt) == prompt
    assert len(prompt.encode("utf-8")) <= 8000


@pytest.mark.parametrize("prompt", [None, 2, [], "x" * 2001, "before\x00after", "\ud800"])
def test_invalid_prompt_rejected_before_admission(prompt):
    with pytest.raises(ChatError, match="invalid_system_prompt"):
        validate_run(run_body(uid(), system_prompt=prompt))


def test_desktop_prompt_file_is_created_once_reloaded_and_strict(config):
    settings = PromptSettings(config)
    settings.initialize()
    assert settings.load() == DEFAULT_PROMPTS
    write_prompts(settings.path, general="Use plain language.", research="Compare the evidence.")
    settings.initialize()
    assert settings.load()["general"] == "Use plain language."
    assert settings.resolve({"preset": "general"}) == "Use plain language."
    assert settings.resolve({"preset": "general", "system_prompt": ""}) == ""
    settings.path.write_text('{"general":"first","general":"second","research":"","code":"","photo":""}',
                             encoding="utf-8")
    with pytest.raises(ChatError, match="desktop_prompts_invalid"):
        settings.load()
    settings.path.unlink()
    with pytest.raises(ChatError, match="desktop_prompts_unavailable"):
        settings.load()


@pytest.mark.parametrize("raw", ["{partial", "{}", '[]', '{"general":null,"research":"","code":"","photo":""}',
                                 json.dumps({**DEFAULT_PROMPTS, "photo": "x" * 2001}), " " * 65537])
def test_invalid_desktop_settings_do_not_fall_back_to_defaults(config, raw):
    settings = PromptSettings(config)
    settings.initialize()
    settings.path.write_text(raw, encoding="utf-8")
    with pytest.raises(ChatError, match="desktop_prompts_invalid"):
        settings.resolve({"preset": "general", "system_prompt": "Phone override"})


def test_editor_save_preserves_other_presets_detects_stale_values_and_invalid_file(config):
    settings = PromptSettings(config)
    settings.initialize()
    settings.save_one("research", "Compare sources.", "")
    saved = settings.save_one("general", "Be concise.", "")
    assert saved == {**DEFAULT_PROMPTS, "research": "Compare sources.", "general": "Be concise."}
    before = settings.path.read_bytes()
    with pytest.raises(ChatError, match="desktop_prompts_conflict"):
        settings.save_one("general", "Stale change", "")
    assert settings.path.read_bytes() == before
    settings.path.write_text("{invalid", encoding="utf-8")
    with pytest.raises(ChatError, match="desktop_prompts_invalid"):
        settings.save_one("general", "New text", "Be concise.")
    assert settings.path.read_text(encoding="utf-8") == "{invalid"


def test_editor_uses_protected_fsynced_same_directory_atomic_write_and_cleans_only_own_temp(config, monkeypatch):
    import vox_chat.prompts as module
    settings = PromptSettings(config)
    settings.initialize()
    original_protect, original_sync, original_replace = module.protect, os.fsync, os.replace
    calls = []

    def protected(path):
        calls.append(("protect", path))
        original_protect(path)

    def synced(fd):
        calls.append(("fsync", fd))
        original_sync(fd)

    def replaced(source, destination):
        assert source.parent == destination.parent == settings.path.parent
        assert calls[0] == ("protect", source)
        assert any(kind == "fsync" for kind, _ in calls)
        assert settings.load()["photo"] == ""
        assert json.loads(source.read_text(encoding="utf-8"))["photo"] == "Describe visible details."
        original_replace(source, destination)

    monkeypatch.setattr(module, "protect", protected)
    monkeypatch.setattr(os, "fsync", synced)
    monkeypatch.setattr(os, "replace", replaced)
    settings.save_one("photo", "Describe visible details.", "")
    assert settings.load()["photo"] == "Describe visible details."
    unrelated = settings.path.parent / ".unrelated.tmp"
    unrelated.write_text("Keep this file", encoding="utf-8")
    before = settings.path.read_bytes()

    def failed_replace(source, destination):
        raise OSError("Fixture blocked replacement")

    monkeypatch.setattr(os, "replace", failed_replace)
    with pytest.raises(ChatError, match="desktop_prompts_write_failed"):
        settings.save_one("photo", "Another style", "Describe visible details.")
    assert settings.path.read_bytes() == before and unrelated.read_text() == "Keep this file"
    assert list(settings.path.parent.glob(".chat-prompts.json.*.tmp")) == []


def test_editor_refuses_manual_edit_that_happens_during_save(config, monkeypatch):
    settings = PromptSettings(config)
    settings.initialize()
    original_load = settings.load
    calls = 0

    def load_with_external_change():
        nonlocal calls
        calls += 1
        if calls == 2:
            write_prompts(settings.path, research="An external editor changed this.")
        return original_load()

    monkeypatch.setattr(settings, "load", load_with_external_change)
    with pytest.raises(ChatError, match="desktop_prompts_conflict"):
        settings.save_one("general", "Do not overwrite other edits.", "")
    assert original_load()["research"] == "An external editor changed this."
    assert original_load()["general"] == ""
    assert list(settings.path.parent.glob(".chat-prompts.json.*.tmp")) == []


async def test_presets_live_reload_and_admission_prompt_snapshot_survives_edits(config):
    client, app, _ = await client_for(config, worker=False)
    try:
        sid = await session(client)
        initial = await (await client.get(PREFIX + "/presets")).json()
        assert initial["system_prompt_max_chars"] == 2000
        assert initial["system_prompt_max_bytes"] == 8000
        assert {row["id"]: row["system_prompt"] for row in initial["presets"]} == {key: DEFAULT_PROMPTS[key] for key in ("general", "dnd")}
        path = app[PROMPTS].path
        write_prompts(path, general="First desktop role")
        updated = await (await client.get(PREFIX + "/presets")).json()
        assert updated["presets"][0]["system_prompt"] == "First desktop role"
        body = run_body(sid)
        first = await client.post(PREFIX + "/runs", json=body)
        assert first.status == 202
        accepted = await first.json()
        assert app[STORE].run_prompt("phone-a", body["id"]) == "First desktop role"
        write_prompts(path, general="Second desktop role")
        retry = await client.post(PREFIX + "/runs", json=body)
        assert retry.status == 202 and await retry.json() == accepted
        assert app[STORE].run_prompt("phone-a", body["id"]) == "First desktop role"
        row = app[STORE].db.execute("SELECT body,body_hash FROM runs WHERE id=?", (body["id"],)).fetchone()
        assert json.loads(row["body"]) == body and row["body_hash"] == digest(json_bytes(body))
        assert (await client.post(PREFIX + "/runs", json={**body, "system_prompt": ""})).status == 409
        new = run_body(sid, system_prompt="")
        assert (await client.post(PREFIX + "/runs", json=new)).status == 202
        assert app[STORE].run_prompt("phone-a", new["id"]) == ""
        path.write_text("{invalid", encoding="utf-8")
        assert (await client.get(PREFIX + "/presets")).status == 503
        rejected = await client.post(PREFIX + "/runs", json=run_body(sid))
        assert rejected.status == 503 and (await rejected.json())["error"] == "desktop_prompts_invalid"
        assert (await client.post(PREFIX + "/runs", json=body)).status == 202
        assert (await client.get(PREFIX + "/health")).status == 200
        assert len(app[STORE].history("phone-a", sid)) == 2
    finally:
        await client.close()


async def test_phone_overrides_are_per_run_and_do_not_modify_desktop_or_other_peer(config):
    client, app, identity = await client_for(config, worker=False)
    try:
        sid = await session(client)
        override = run_body(sid, preset="code", system_prompt="Act as a patient Java tutor.")
        assert (await client.post(PREFIX + "/runs", json=override)).status == 202
        assert app[STORE].run_prompt("phone-a", override["id"]) == override["system_prompt"]
        assert app[PROMPTS].load() == DEFAULT_PROMPTS
        identity.peer = "phone-b"
        sid_b = await session(client)
        desktop = run_body(sid_b, preset="code")
        assert (await client.post(PREFIX + "/runs", json=desktop)).status == 202
        assert app[STORE].run_prompt("phone-b", desktop["id"]) == DEFAULT_PROMPTS["code"]
        with pytest.raises(ChatError, match="not_found"):
            app[STORE].run_prompt("phone-b", override["id"])
    finally:
        await client.close()


async def test_queued_run_uses_admission_prompt_after_restart_not_current_file(config):
    client, app, _ = await client_for(config, worker=False)
    sid = await session(client)
    write_prompts(app[PROMPTS].path, general="Original queued role")
    body = run_body(sid)
    assert (await client.post(PREFIX + "/runs", json=body)).status == 202
    await client.close()
    write_prompts(PromptSettings(config).path, general="Changed after admission")
    lm = FakeLM()
    client, app, _ = await client_for(config, lm=lm)
    try:
        assert (await wait_status(client, body["id"], {"completed"}))["status"] == "completed"
        system = lm.calls[0][1][0]["content"]
        assert "Original queued role" in system and "Changed after admission" not in system
        assert "no tool execution or PC filesystem authority" in system
        assert "fixed authority, evidence and request-time instructions above take precedence" in system
    finally:
        await client.close()


async def test_resource_busy_run_keeps_admission_prompt_until_reservation_available(config):
    marker = Path(config["coordination_lock"])
    marker.write_text('{"owner":"fixture-other-owner"}', encoding="utf-8")
    lm = FakeLM()
    client, app, _ = await client_for(config, lm=lm)
    try:
        sid = await session(client)
        write_prompts(app[PROMPTS].path, general="Saved before resource wait")
        body = run_body(sid)
        assert (await client.post(PREFIX + "/runs", json=body)).status == 202
        await wait_status(client, body["id"], {"resource_busy"})
        write_prompts(app[PROMPTS].path, general="Changed during resource wait")
        assert lm.calls == []
        marker.unlink()  # This is only the fixture's temporary reservation.
        app[ENGINE].wake.set()
        await wait_status(client, body["id"], {"completed"})
        system = lm.calls[0][1][0]["content"]
        assert "Saved before resource wait" in system and "Changed during resource wait" not in system
    finally:
        await client.close()


def test_legacy_database_migration_preserves_raw_body_hash_and_previous_preset_style(tmp_path):
    store = Store(tmp_path)
    sid = uid()
    store.create_session("peer", sid, "Legacy")
    body = run_body(sid, preset="code")
    store.create_run("peer", body)
    before = tuple(store.db.execute("SELECT body,body_hash FROM runs").fetchone())
    store.close()
    with sqlite3.connect(tmp_path / "chat.sqlite") as db:
        db.execute("ALTER TABLE runs DROP COLUMN resolved_prompt")
    restored = Store(tmp_path)
    try:
        assert tuple(restored.db.execute("SELECT body,body_hash FROM runs").fetchone()) == before
        assert restored.run_prompt("peer", body["id"]) == DEFAULT_PROMPTS["code"]
    finally:
        restored.close()


def test_custom_prompt_is_counted_in_web_context_with_fixed_instructions_and_clock():
    clock = datetime.datetime(2026, 11, 6, tzinfo=datetime.timezone.utc)
    style = "Be direct. " + "é" * 1800
    standard = evidence_budget("Question", [], 16384, clock)
    budget = evidence_budget("Question", [], 16384, clock, system_prompt=style)
    extra = len(request_instructions(clock, system_prompt=style).encode("utf-8")) - len(request_instructions(clock).encode("utf-8"))
    assert standard - budget == extra
    result = bounded_context([], "Question", WEB_LABEL + "e" * budget, limit=16384,
                             now=clock, system_prompt=style)
    assert sum(len(item["content"].encode("utf-8")) for item in result) <= 16384 - 8000
    assert result[0]["content"].startswith("You are Vox")
    assert style in result[0]["content"] and "2026-11-06T00:00:00+00:00" in result[0]["content"]
    with pytest.raises(ChatError, match="context_too_large"):
        evidence_budget("Question", [], 16384, clock, system_prompt="😀" * 2000)


async def test_oversized_prompt_context_fails_before_web_or_inference(config):
    lm, research = FakeLM(), FakeResearch()
    lm.context_tokens = lambda model: 16384
    client, app, _ = await client_for(config, lm=lm, researcher=research)
    try:
        sid = await session(client)
        body = run_body(sid, web=True, system_prompt="😀" * 2000)
        assert (await client.post(PREFIX + "/runs", json=body)).status == 202
        result = await wait_status(client, body["id"], {"failed"})
        assert result["error"] == "context_too_large"
        assert lm.calls == [] and research.calls == []
        assert not Path(config["coordination_lock"]).exists()
    finally:
        await client.close()
