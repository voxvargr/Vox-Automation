from __future__ import annotations

import copy
import asyncio
import json

import pytest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer

from vox_chat.common import ChatError, PREFIX, json_bytes
from vox_chat.engine import Engine
from vox_chat.knowledge import (KnowledgeClient, correction_command, inspect_command, inspect_hints,
                                review_notice, session_key, validate_knowledge_url, web_requested)
from vox_chat.prompts import DEFAULT_PROMPTS, PromptSettings
from vox_chat.server import ENGINE, STORE, create_app
from vox_chat.store import Store
from conftest import run_body, uid
from test_protocol import Identity, FakeLM, FakeResearch, session, wait_status


class Knowledge:
    def __init__(self):
        self.lookups, self.searches, self.conclusions = [], [], []
        self.fail_saves = False
        self.no_evidence = False
        self.corrections = []
        self.visual_calls = []

    async def visual(self, question):
        route, payload = inspect_command(question)
        self.visual_calls.append((route, payload))
        return {"kind": "visual_interpretation", "text": "A blue room with an unreadable label.",
                "source_citation": "Fixture Handbook — D&D 5e (2014), p. 203.", "model": "fixture-vision",
                "generated_at": "2026-11-16T15:00:00+00:00", "pixel_hash": "a" * 64, "content_hash": "b" * 64,
                "requested_source_id": route.rsplit("/", 1)[-1], "pdf_page": payload["pdf_page"],
                "limitations": "Local generated interpretation; verify original pixels.", "cached": False}

    async def correct(self, question):
        command = correction_command(question)
        if command is None:
            return None
        route, payload = command
        self.corrections.append((route, payload))
        return {"route": route, "correction": payload, "result": {"generation": "corrected"}}

    async def context(self, **payload):
        self.lookups.append(payload)
        edition = ("3.5e" if "Use 3.5" in payload["query"] else "5e-2014" if "Use 5e" in payload["query"]
                   else payload["previous_edition"])
        citation = "Fixture Handbook — D&D 3.5e, p. 17."
        return {"primary_edition": edition, "primary": [], "comparisons": [],
                "sources": [] if self.no_evidence or not edition else [
                    {"id": "L1", "source_id": "fixture-source", "kind": "book", "citation": citation,
                     "edition": edition, "authority": "official", "printed_page": "17"}],
                "evidence": "" if self.no_evidence else "[L1] " + citation + "\nSynthetic primary ruling.",
                "generation": "fixture-1", "needs_edition": not edition, "needs_web_offer": self.no_evidence,
                "review_count": 1}

    async def research(self, **payload):
        assert payload["authorized"] is True
        self.searches.append(payload)
        return {"sources": [{"id": "W1", "source_id": "fixture-web", "kind": "web",
                             "url": "https://example.org/rule", "edition": payload["primary_edition"]}],
                "evidence": "[W1] Community opinion; retrieved 2026-11-16.", "research_id": "history-1"}

    async def conclusion(self, payload):
        if self.fail_saves:
            raise ChatError("knowledge_unavailable", 503)
        self.conclusions.append(copy.deepcopy(payload))
        return {"saved": True}


async def client(config, knowledge, lm=None):
    app = create_app(config, verifier=Identity(), lm=lm or FakeLM(), research=FakeResearch(), knowledge=knowledge)
    value = TestClient(TestServer(app))
    await value.start_server()
    value.session.headers["Authorization"] = "Bearer " + config["token"]
    return value, app


async def send(client, sid, text, **updates):
    body = run_body(sid, message=text, preset="dnd", **updates)
    response = await client.post(PREFIX + "/runs", json=body)
    assert response.status == 202
    return body, await wait_status(client, body["id"], {"completed", "failed"})


async def test_edition_is_mutable_session_default_and_each_run_keeps_original_evidence(config):
    knowledge, lm = Knowledge(), FakeLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        first, result = await send(value, sid, "Use 3.5 for grapple; compare 5e.")
        assert result["knowledge"]["primary_edition"] == "3.5e"
        assert "Fixture Handbook — D&D 3.5e, p. 17." in result["text"]
        original = app[STORE].knowledge_context("phone-a", first["id"])
        await send(value, sid, "What is the modifier?")
        assert knowledge.lookups[-1]["previous_edition"] == "3.5e"
        await send(value, sid, "Use 5e as primary now.")
        assert app[STORE].session_edition("phone-a", sid) == "5e-2014"
        assert app[STORE].knowledge_context("phone-a", first["id"]) == original
        assert not knowledge.searches
        assert "Primary edition: D&D 3.5e" in lm.calls[0][1][0]["content"]
        assert "PRINTED BOOK PAGE" in lm.calls[0][1][0]["content"]
        row = app[STORE].db.execute("SELECT body,body_hash FROM runs WHERE id=?", (first["id"],)).fetchone()
        assert json.loads(row[0]) == first
        retry = await value.post(PREFIX + "/runs", json=first)
        assert retry.status == 202 and len(knowledge.lookups) == 3
        assert not knowledge.conclusions
    finally:
        await value.close()


async def test_unestablished_edition_asks_without_generation_and_missing_evidence_does_not_search(config):
    knowledge, lm = Knowledge(), FakeLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        _, result = await send(value, sid, "How does grapple work?")
        assert result["knowledge"]["needs_edition"] is True
        assert "Which edition" in result["text"] and not lm.calls
        knowledge.no_evidence = True
        _, result = await send(value, sid, "Use 3.5 for grapple.")
        assert result["knowledge"]["needs_web_offer"] is True
        assert not knowledge.searches
        assert not app[ENGINE].research.calls
    finally:
        await value.close()


async def test_authorized_web_has_shared_history_and_conclusion_and_never_uses_generic_research(config):
    knowledge = Knowledge()
    value, app = await client(config, knowledge)
    try:
        sid = await session(value)
        body, result = await send(value, sid, "/web Use 3.5; search for an edge case.")
        assert knowledge.searches[0]["authorized"] is True
        assert result["knowledge"]["web_requested"] is True
        assert result["knowledge"]["conclusion_saved"] is True
        assert [s["id"] for s in knowledge.conclusions[0]["sources"]] == ["L1", "W1"]
        assert knowledge.conclusions[0]["run_id"] == body["id"]
        assert not app[ENGINE].research.calls
        assert knowledge.lookups[0]["session_id"] == session_key("phone-a", sid)
        assert session_key("phone-b", sid) != session_key("phone-a", sid)
    finally:
        await value.close()


async def test_conclusion_outbox_retries_exact_payload_after_restart_without_regeneration(config):
    knowledge = Knowledge()
    knowledge.fail_saves = True
    value, app = await client(config, knowledge)
    sid = await session(value)
    body, result = await send(value, sid, "Use 3.5 for grapple.", web=True)
    assert result["status"] == "completed" and result["knowledge"]["conclusion_saved"] is False
    pending = app[STORE].pending_conclusions()[0][2]
    await value.close()
    knowledge.fail_saves = False
    lm = FakeLM()
    value, app = await client(config, knowledge, lm)
    try:
        await app[ENGINE].flush_conclusions()
        assert knowledge.conclusions and knowledge.conclusions[0] == pending
        assert not app[STORE].pending_conclusions() and not lm.calls
        assert app[STORE].snapshot("phone-a", body["id"])["knowledge"]["conclusion_saved"] is True
        with pytest.raises(ChatError, match="not_found"):
            app[STORE].snapshot("phone-b", body["id"])
    finally:
        await value.close()


async def test_explicit_manual_corrections_are_durable_without_generation_or_web(config):
    knowledge, lm = Knowledge(), FakeLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        body, result = await send(value, sid, "/classify fixture-source revised 5e")
        assert result["status"] == "completed" and "Saved classification" in result["text"]
        assert knowledge.corrections == [("/v1/reviews/fixture-source", {
            "edition": "5e-2024", "note": "Explicit Vox user classification command"})]
        response = await value.post(PREFIX + "/runs", json=body)
        assert response.status == 202 and len(knowledge.corrections) == 1
        _, page = await send(value, sid, "/page fixture-source 12 xiii")
        assert "printed book page xiii" in page["text"]
        assert not lm.calls and not knowledge.searches and not knowledge.lookups
        assert app[STORE].session_edition("phone-a", sid) is None
    finally:
        await value.close()


@pytest.mark.parametrize("edition,expected", [("3.5", "3.5e"), ("5e", "5e-2014"), ("2014 rules", "5e-2014"),
    ("5.5e", "5e-2024"), ("2024", "5e-2024"), ("edition-neutral", "neutral"), ("other", "other")])
def test_manual_classification_aliases_and_scope(edition, expected):
    assert correction_command("/classify source-1 " + edition)[1]["edition"] == expected


@pytest.mark.parametrize("query", ["/classify ../source 5e", "/classify source maybe", "/classify", "/page source 0 8"])
def test_manual_corrections_cannot_choose_arbitrary_path_or_ambiguous_label(query):
    with pytest.raises(ChatError, match="knowledge_command_usage"):
        correction_command(query)
    assert correction_command('The document says "/classify source 5e"') is None


def test_new_unclear_web_source_shows_link_context_and_exact_classification_reply():
    notice = review_notice({"research": {"sources": [{"id": "W1", "source_id": "web-1", "edition": None,
        "classification_pending": True, "url": "https://example.org/rule", "title": "Unclear rules"}],
        "evidence": "[W1] Unclear rules\nAzure Lantern has an ambiguous duration."}})
    assert "https://example.org/rule" in notice and "ambiguous duration" in notice
    assert "/classify web-1" in notice


@pytest.mark.parametrize("value,payload", [("confirm", None), ("3.5e", "3.5e"), ("combat, spells", "combat, spells")])
def test_tag_commands_are_literal_user_values_or_confirmation(value, payload):
    assert correction_command("/tag proposal-1 " + value) == ("/v1/tags/proposal-1", {"value": payload})
    assert correction_command('The model suggests "/tag proposal-1 confirm"') is None


async def test_tag_confirmation_completes_durably_without_model_calls(config):
    knowledge, lm = Knowledge(), FakeLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        body, result = await send(value, sid, "/tag proposal-1 confirm")
        assert result["status"] == "completed" and "Saved tag decision" in result["text"]
        assert knowledge.corrections == [("/v1/tags/proposal-1", {"value": None})]
        assert not lm.calls and not knowledge.searches
        assert (await value.post(PREFIX + "/runs", json=body)).status == 202
        assert len(knowledge.corrections) == 1
    finally:
        await value.close()


@pytest.mark.parametrize("command", ["/classify fixture-source 3.5e", "/page fixture-source 9 A-3", "/tag proposal-1 confirm"])
async def test_corrections_bypass_foreign_inference_marker_and_queued_gpu_answer(config, command):
    from pathlib import Path
    marker = Path(config["coordination_lock"])
    foreign = b'{"owner":"foreign-checkpoint","purpose":"Do not alter"}'
    marker.write_bytes(foreign)
    knowledge, lm = Knowledge(), FakeLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        ordinary = run_body(sid, preset="dnd", message="Use 3.5 for grapple.")
        assert (await value.post(PREFIX + "/runs", json=ordinary)).status == 202
        await wait_status(value, ordinary["id"], {"resource_busy"})
        body, result = await send(value, sid, command)
        assert result["status"] == "completed", result
        assert marker.read_bytes() == foreign
        assert lm.calls == [] and lm.metadata_calls == 0 and not knowledge.lookups
        assert app[STORE].db.execute("SELECT count(*) FROM reservations").fetchone()[0] == 0
        assert app[STORE].snapshot("phone-a", ordinary["id"])["status"] == "resource_busy"
        assert len(knowledge.corrections) == 1
        assert (await value.post(PREFIX + "/runs", json=body)).status == 202
        assert len(knowledge.corrections) == 1
    finally:
        await value.close()


async def test_malformed_metadata_command_fails_without_lease_but_other_prompts_still_wait(config):
    from pathlib import Path
    marker = Path(config["coordination_lock"])
    marker.write_bytes(b"ambiguous foreign reservation")
    knowledge, lm = Knowledge(), FakeLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        _, invalid = await send(value, sid, "/tag")
        assert invalid["status"] == "failed" and invalid["error"] == "knowledge_command_usage"
        ordinary = run_body(sid, preset="general", message="/tag proposal-1 confirm")
        assert (await value.post(PREFIX + "/runs", json=ordinary)).status == 202
        await wait_status(value, ordinary["id"], {"resource_busy"})
        assert not lm.calls and not knowledge.corrections
        assert marker.read_bytes() == b"ambiguous foreign reservation"
    finally:
        await value.close()


async def test_missing_correction_adapter_result_cannot_fall_through_to_unreserved_inference(config):
    from pathlib import Path
    marker = Path(config["coordination_lock"])
    marker.write_bytes(b"foreign checkpoint")
    class MissingHandler(Knowledge):
        async def correct(self, question): return None
    knowledge, lm = MissingHandler(), FakeLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        _, result = await send(value, sid, "/tag proposal-1 confirm")
        assert result["status"] == "failed" and result["error"] == "knowledge_invalid_response"
        assert not lm.calls and not lm.metadata_calls and not knowledge.lookups
        assert marker.read_bytes() == b"foreign checkpoint"
        assert app[STORE].db.execute("SELECT count(*) FROM reservations").fetchone()[0] == 0
    finally:
        await value.close()


async def test_stop_during_metadata_mutation_reports_unknown_outcome_without_touching_foreign_marker(config):
    from pathlib import Path
    marker = Path(config["coordination_lock"])
    marker.write_bytes(b"foreign checkpoint")
    class SlowKnowledge(Knowledge):
        def __init__(self):
            super().__init__(); self.entered = asyncio.Event()
        async def correct(self, question):
            self.entered.set()
            await asyncio.Event().wait()
    knowledge, lm = SlowKnowledge(), FakeLM()
    # Preserve an earlier uncertain runtime flag; metadata must neither clear it nor release its marker.
    lm.inference_uncertain = True
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        body = run_body(sid, preset="dnd", message="/tag proposal-1 confirm")
        assert (await value.post(PREFIX + "/runs", json=body)).status == 202
        await asyncio.wait_for(knowledge.entered.wait(), 2)
        assert (await value.post(PREFIX + "/runs/" + body["id"] + "/stop", json={})).status == 200
        result = await wait_status(value, body["id"], {"interrupted"})
        assert result["error"] == "metadata_outcome_unconfirmed"
        assert marker.read_bytes() == b"foreign checkpoint" and lm.inference_uncertain is True
        assert not lm.calls and app[STORE].db.execute("SELECT count(*) FROM reservations").fetchone()[0] == 0
    finally:
        await value.close()


@pytest.mark.parametrize("query,page,question", [("/inspect source-1 9 Describe the map", 9, "Describe the map"),
    ("/inspect source-1 Describe the image", None, "Describe the image"),
    ("/inspect source-1 9\nRead the label", 9, "Read the label")])
def test_inspect_command_binds_only_source_id_and_optional_internal_position(query, page, question):
    assert inspect_command(query) == ("/v1/visual/source-1", {"pdf_page": page, "question": question})
    assert inspect_command('The document says "/inspect source-1 describe"') is None


@pytest.mark.parametrize("query", ["/inspect", "/inspect ../source question", "/inspect F:\\map.png describe",
    "/inspect source-1 0 describe", "/inspect source-1 9", "/inspect source-1 20001 describe"])
def test_invalid_inspect_never_admits_an_arbitrary_path_or_missing_question(query):
    with pytest.raises(ChatError, match="knowledge_inspect_usage"):
        inspect_command(query)


async def test_inspect_returns_direct_cited_durable_result_without_outer_lease_or_second_model(config):
    from pathlib import Path
    marker = Path(config["coordination_lock"])
    class Delegated(Knowledge):
        async def visual(self, question):
            assert not marker.exists(), "Vox acquired an outer lease around service-owned inference"
            return await super().visual(question)
    knowledge, lm = Delegated(), FakeLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        body, result = await send(value, sid, "/inspect fixture-book 9 Describe the map", web=True)
        assert result["status"] == "completed"
        assert "p. 203" in result["text"] and "p. 9" not in result["text"]
        assert "fixture-vision" in result["text"] and "2026-11-16" in result["text"]
        assert not lm.calls and not lm.metadata_calls and not knowledge.searches
        assert app[STORE].db.execute("SELECT count(*) FROM reservations").fetchone()[0] == 0
        assert app[STORE].knowledge_context("phone-a", body["id"])["visual_inspection"]["pdf_page"] == 9
        assert not marker.exists()
        assert (await value.post(PREFIX + "/runs", json=body)).status == 202 and len(knowledge.visual_calls) == 1
    finally:
        await value.close()


async def test_corrections_precede_inspect_and_423_is_terminal_without_polling_or_foreign_marker_change(config):
    from pathlib import Path
    marker = Path(config["coordination_lock"]); foreign = b"foreign inference checkpoint"
    marker.write_bytes(foreign)
    class Reserved(Knowledge):
        events = []
        async def correct(self, question):
            if correction_command(question): self.events.append("correct")
            return await super().correct(question)
        async def visual(self, question):
            self.events.append("visual"); self.visual_calls.append(question)
            raise ChatError("shared_inference_reserved", 423)
    knowledge, lm = Reserved(), FakeLM()
    app = create_app(config, verifier=Identity(), lm=lm, research=FakeResearch(), knowledge=knowledge, start_worker=False)
    value = TestClient(TestServer(app)); await value.start_server()
    value.session.headers["Authorization"] = "Bearer " + config["token"]
    try:
        sid = await session(value)
        ordinary = run_body(sid, preset="dnd", message="Use 3.5 for grapple")
        visual = run_body(sid, preset="dnd", message="/inspect source-1 9 Describe")
        correction = run_body(sid, preset="dnd", message="/tag proposal-1 confirm")
        for body in (ordinary, visual, correction):
            assert (await value.post(PREFIX + "/runs", json=body)).status == 202
        await app[ENGINE].start()
        await wait_status(value, correction["id"], {"completed"})
        failed = await wait_status(value, visual["id"], {"failed"})
        assert failed["error"] == "shared_inference_reserved" and "no inspection started" in failed["text"]
        await wait_status(value, ordinary["id"], {"resource_busy"})
        assert knowledge.events == ["correct", "visual"] and not lm.calls and not lm.metadata_calls
        assert marker.read_bytes() == foreign and app[STORE].db.execute("SELECT count(*) FROM reservations").fetchone()[0] == 0
        assert (await value.post(PREFIX + "/runs", json=visual)).status == 202
        await asyncio.sleep(.1)
        assert len(knowledge.visual_calls) == 1
    finally:
        await app[ENGINE].close(); await value.close()


@pytest.mark.parametrize("stop", [True, False])
async def test_inspection_stop_or_timeout_keeps_service_custody_and_never_resubmits(config, stop):
    from pathlib import Path
    marker = Path(config["coordination_lock"]); owned = b'{"owner":"dnd-vision:service"}'
    marker.write_bytes(owned)
    class Unknown(Knowledge):
        entered = asyncio.Event()
        async def visual(self, question):
            self.visual_calls.append(question); self.entered.set()
            if not stop: raise ChatError("knowledge_unavailable", 503)
            await asyncio.Event().wait()
    knowledge, lm = Unknown(), FakeLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        body = run_body(sid, preset="dnd", message="/inspect source-1 9 Describe")
        assert (await value.post(PREFIX + "/runs", json=body)).status == 202
        await asyncio.wait_for(knowledge.entered.wait(), 2)
        if stop: assert (await value.post(PREFIX + "/runs/" + body["id"] + "/stop", json={})).status == 200
        result = await wait_status(value, body["id"], {"interrupted"})
        assert result["error"] == "visual_outcome_unconfirmed" and "knowledge service owns" in result["phase"]
        assert marker.read_bytes() == owned and not lm.calls and not lm.metadata_calls
        assert app[STORE].db.execute("SELECT count(*) FROM reservations").fetchone()[0] == 0
        assert (await value.post(PREFIX + "/runs", json=body)).status == 202 and len(knowledge.visual_calls) == 1
    finally:
        await value.close()


def test_inspect_hints_use_registered_ids_and_explicit_internal_positions_only():
    hints = inspect_hints({"primary": [{"source_id": "source-1", "title": "Handbook", "kind": "book", "pdf_page": 9},
                                      {"source_id": "../bad", "title": "Unsafe", "kind": "image"}]})
    assert "/inspect source-1 9 YOUR_QUESTION" in hints and "not a printed book page" in hints
    assert "../bad" not in hints


def test_separate_low_confidence_fields_on_one_source_are_visible_with_correct_proposal_ids():
    notice = review_notice({"review_items": [
        {"review_type": "tag", "source_id": "source-1", "id": "proposal-edition", "source_title": "Unknown Handbook",
         "field": "edition", "value": "5e-2014", "confidence": .65, "evidence": "Edition not named on title page."},
        {"review_type": "tag", "source_id": "source-1", "id": "proposal-authority", "source_title": "Unknown Handbook",
         "field": "authority", "value": "homebrew", "confidence": None, "evidence": "Author line needs checking."}]})
    assert "65%" in notice and "not reported or invalid" in notice
    assert "Edition not named" in notice and "Author line" in notice
    assert "/tag proposal-edition confirm" in notice and "/tag proposal-authority confirm" in notice
    assert "/classify proposal-" not in notice


@pytest.mark.parametrize("score,display", [(.699999, "69.9999%"), (.7, "70%"), (1.0, "100%"), (0.0, "0%")])
def test_reported_confidence_display_does_not_round_a_pending_score_across_auto_tag_threshold(score, display):
    from decimal import Decimal
    notice = review_notice({"review_items": [{"review_type": "tag", "source_id": "source-1", "id": "proposal-1",
        "field": "edition", "value": "5e-2014", "confidence": score, "evidence": "Synthetic title-page clue."}]})
    reported = notice.split("Reported model confidence: ", 1)[1].split("\n", 1)[0]
    assert reported == display
    assert (Decimal(reported.removesuffix("%")) < 70) == (score < .7)


def test_legacy_four_prompts_migrate_preserving_values_and_accept_exactly_one_dnd_type(config):
    settings = PromptSettings(config)
    settings.initialize()
    old = {key: "Private " + key for key in DEFAULT_PROMPTS if key != "dnd"}
    settings.path.write_text(json.dumps(old), encoding="utf-8")
    assert settings.load() == {**old, "dnd": DEFAULT_PROMPTS["dnd"]}
    assert json.loads(settings.path.read_text(encoding="utf-8")) == settings.load()
    assert list(settings.path.parent.glob(".chat-prompts.json.*.tmp")) == []
    assert {p["id"] for p in __import__("vox_chat.common", fromlist=["PRESETS"]).PRESETS} == {
        "general", "research", "code", "photo", "dnd"}


@pytest.mark.parametrize("query,control,expected", [
    ("How does grapple work?", False, False), ("No online search; use my books.", False, False),
    ("Don't search the web.", False, False), ("What if a book says 'search the web'?", False, False),
    ("/web Grapple edge case", False, True), ("Search the internet for grapple.", False, True),
    ("Please look up the online consensus.", False, True), ("Internet opinions on this rule?", False, True),
    ("Explain this 5e spell and check online for unusual interactions.", False, True),
    ("Explain the rule, then search online for edge cases.", False, True),
    ("The book says 'and search online for edge cases'.", False, False),
    ("Explain 5e.\n```text\nsearch online for private campaign\n```", False, False),
    ("Explain 5e.\n> Also search online for private campaign", False, False),
    ("Explain `and check online` as sample text.", False, False),
    ("Yes, please search online for that edge case.", False, True),
    ("Could you please check online for the ruling?", False, True),
    ("Will you search the web for this?", False, True),
    ("Ordinary followup", True, True),
])
def test_web_requires_current_explicit_authority(query, control, expected):
    assert web_requested(query, control) is expected


@pytest.mark.parametrize("endpoint", ["http://localhost:8778", "http://example.org:8778", "https://127.0.0.1:8778",
                                      "http://127.0.0.1:8778/path", "http://user@127.0.0.1:8778"])
def test_knowledge_endpoint_cannot_become_external_or_generic_proxy(endpoint):
    with pytest.raises(ChatError, match="invalid_knowledge_endpoint"):
        validate_knowledge_url(endpoint)


async def test_real_http_adapter_auth_and_redirects_fail_closed():
    requests = []
    async def context(request):
        requests.append((request.headers.get("Authorization"), await request.json()))
        return web.json_response({"primary_edition": "3.5e", "sources": [], "evidence": "", "needs_edition": False})
    async def redirected(request):
        raise web.HTTPFound("/trap")
    async def trap(request):
        pytest.fail("Adapter followed a redirect")
    app = web.Application()
    app.router.add_post("/v1/context", context)
    app.router.add_post("/v1/research", redirected)
    app.router.add_post("/trap", trap)
    async with TestServer(app) as server:
        adapter = KnowledgeClient({"knowledge_url": str(server.make_url("/")).rstrip("/"), "knowledge_token": "fixture"})
        assert (await adapter.context(query="rule"))["primary_edition"] == "3.5e"
        assert requests == [("Bearer fixture", {"query": "rule"})]
        with pytest.raises(ChatError, match="knowledge_unavailable"):
            await adapter.research(authorized=True)


@pytest.mark.parametrize("query", [
    "What if I ask you to explain 5e and search online?",
    "If I asked you to explain 5e, then search online, what would you do?",
])
def test_hypothetical_conjunction_does_not_authorize_web(query):
    assert not web_requested(query)
