from __future__ import annotations

import copy

import pytest

from vox_chat.citations import render_citations
from vox_chat.server import ENGINE, STORE
from test_dnd_knowledge import Knowledge, client, send
from test_protocol import FakeLM, session


BOOK = {"id": "L1", "kind": "book", "printed_page": "203", "page_verified": True,
        "citation": "Fixture Handbook — D&D 5e (2014), p. 203"}


@pytest.mark.parametrize("draft,valid", [
    ("A supported ruling [L1].", True),
    ("A ruling on p. 203 [L1].", True),
    ("A ruling on p. 9 [L1].", False),
    ("An invented source [L99].", False),
    ("An invented source [W2].", False),
    ("The range on pages 203–205 [L1].", False),
    ("AC 9, roll d20 and deal 203 damage [L1].", True),
])
def test_frozen_metadata_renders_known_markers_and_rejects_unvalidated_references(draft, valid):
    answer, actual = render_citations(draft, [BOOK])
    assert actual is valid
    assert BOOK["citation"] in answer
    assert "[L1]" not in answer and "[L99]" not in answer
    if not valid:
        assert answer.startswith("D&D answer withheld:")
        assert draft not in answer


def test_observed_native_gpt_citation_style_renders_the_frozen_local_reference():
    draft = "Magic Missile creates three darts, each dealing 1d4 + 1 force damage.【L1】"
    answer, valid = render_citations(draft, [BOOK])
    assert valid
    assert answer == draft.replace("【L1】", "(" + BOOK["citation"] + ")")
    assert "Evidence retrieved" not in answer


@pytest.mark.parametrize("draft", [
    "An invented source【L999】.",
    "Known ASCII [L1], unknown Unicode【L999】.",
    "Known Unicode【L1】, unknown ASCII [W999].",
])
def test_unicode_and_mixed_unknown_references_are_withheld(draft):
    answer, valid = render_citations(draft, [BOOK])
    assert not valid
    assert answer.startswith("D&D answer withheld:")
    assert BOOK["citation"] in answer
    assert "L999" not in answer and "W999" not in answer


def test_mixed_valid_brackets_keep_existing_frozen_source_id_contract():
    sources = [BOOK, *[{"id": source_id, "kind": "web", "citation": "Frozen " + source_id}
                       for source_id in ("W2", "S3", "V4")]]
    answer, valid = render_citations("Local【L1】, online [W2], summary【S3】, visual [V4].", sources)
    assert valid
    assert answer == ("Local(" + BOOK["citation"] + "), online (Frozen W2), "
                      "summary(Frozen S3), visual (Frozen V4).")
    assert "Evidence retrieved" not in answer


@pytest.mark.parametrize("draft,page_verified,valid", [
    ("See p. 203【L1】.", True, True),
    ("See p. 9【L1】.", True, False),
    ("See pages 203–205【L1】.", True, False),
    ("See p. 203【L1】.", False, False),
])
def test_unicode_markers_do_not_relax_printed_page_or_range_validation(draft, page_verified, valid):
    answer, actual = render_citations(draft, [{**BOOK, "page_verified": page_verified}])
    assert actual is valid
    assert BOOK["citation"] in answer
    if not valid:
        assert answer.startswith("D&D answer withheld:")


def test_only_paired_unicode_brackets_and_existing_id_syntax_are_normalized():
    draft = "Unpaired 【L1] and [L1】; unrelated 【X1】 and 【Lx】."
    assert render_citations(draft, []) == (draft, True)


@pytest.mark.parametrize("marker", ["[L1–L8]", "[L1-L8]", "【L1–L8】"])
def test_observed_aggregate_expands_only_complete_frozen_ranges_and_preserves_raw_input(marker):
    sources = [{**BOOK, "id": "L" + str(index), "citation": "Frozen passage " + str(index)}
               for index in range(1, 9)]
    draft = "Heirloom creation and scaling are described here " + marker + "."
    raw = draft
    answer, valid = render_citations(draft, sources)
    assert valid and draft == raw
    assert all("(Frozen passage " + str(index) + ")" in answer for index in range(1, 9))
    assert marker not in answer and "Evidence retrieved" not in answer


@pytest.mark.parametrize("marker", [
    "[L1–L8]",  # Only endpoints are frozen; intermediate IDs must not be assumed.
    "[L8–L1]", "[L1–L999999999]", "[L1–L999999999999999999999999]",
    "[L1–W8]", "[L1–X8]", "[X1–X8]", "【L1–L999】",
])
def test_invalid_or_incomplete_aggregate_ranges_are_withheld(marker):
    answer, valid = render_citations("An unsupported aggregate " + marker, [BOOK, {**BOOK, "id": "L8"}])
    assert not valid and answer.startswith("D&D answer withheld:")
    assert marker not in answer


@pytest.mark.parametrize("page_claim", ["p. 9", "pages 203–205"])
def test_source_id_range_expansion_cannot_authorize_a_new_book_page_or_range(page_claim):
    sources = [BOOK, {**BOOK, "id": "L2"}]
    assert not render_citations("See " + page_claim + " [L1–L2].", sources)[1]


def test_corrected_appendix_mapping_does_not_rewrite_frozen_old_run():
    old = copy.deepcopy(BOOK)
    corrected = {**BOOK, "printed_page": "A-3", "citation": "Fixture Handbook — D&D 5e (2014), p. A-3"}
    assert render_citations("Use page A-3 [L1]", [corrected])[1]
    assert not render_citations("Use page 203 [L1]", [corrected])[1]
    assert render_citations("Use page 203 [L1]", [old])[1]
    assert "p. 203" in render_citations("Use [L1]", [old])[0]
    assert "p. A-3" in render_citations("Use [L1]", [corrected])[0]


def test_unverified_page_cannot_authorize_claim_but_legacy_verified_label_can():
    assert not render_citations("See p. 203 [L1]", [{**BOOK, "page_verified": False}])[1]
    assert not render_citations("See p. 203 [L1]", [{**BOOK, "printed_page": None}])[1]
    legacy = {key: value for key, value in BOOK.items() if key != "page_verified"}
    assert render_citations("See p. 203 [L1]", [legacy])[1]
    assert render_citations("See page iv [L1]", [{**BOOK, "printed_page": "IV"}])[1]


@pytest.mark.parametrize("draft", ["A fabricated page 9 [L1].", "A fabricated source【L999】.",
                                  "A fabricated aggregate [L1–L8].", "A fabricated range [L8–L1].",
                                  "A fabricated aggregate [L1–L999999999].", "A fabricated range [L1–W8]."])
async def test_bad_model_reference_is_withheld_before_draft_or_conclusion_is_saved(config, draft):
    class BadLM(FakeLM):
        async def generate(self, model, messages, callback, **kwargs):
            self.calls.append((model, messages))
            await callback(draft)
            self.provisional = store.snapshot("phone-a", run_id)["text"]
            return draft

    knowledge, lm = Knowledge(), BadLM()
    value, app = await client(config, knowledge, lm)
    store = app[STORE]
    try:
        sid = await session(value)
        # Stop scheduling just long enough to observe the exact admitted UUID.
        app[ENGINE].task.cancel()
        import asyncio
        await asyncio.gather(app[ENGINE].task, return_exceptions=True)
        from conftest import run_body
        from vox_chat.common import PREFIX
        from test_protocol import wait_status
        body = run_body(sid, message="Use 5e and search online for the edge case", preset="dnd")
        run_id = body["id"]
        response = await value.post(PREFIX + "/runs", json=body)
        assert response.status == 202
        app[ENGINE].task = asyncio.create_task(app[ENGINE].loop())
        result = await wait_status(value, run_id, {"completed", "failed"})
        assert result["error"] == "citation_validation_failed"
        assert result["text"].startswith("D&D answer withheld:")
        assert "p. 17" in result["text"] and "fabricated" not in result["text"]
        assert lm.provisional == "" and len(lm.calls) == 1
        assert knowledge.conclusions == []
        assert store.search_offer("phone-a", sid) is None
    finally:
        await value.close()


async def test_engine_renders_observed_complete_range_before_saving_a_conclusion_and_keeps_raw_draft(config):
    class RangeKnowledge(Knowledge):
        async def context(self, **payload):
            context = await super().context(**payload)
            context["sources"] = [{**context["sources"][0], "id": "L" + str(index),
                "citation": "Frozen local passage " + str(index) + ", p. 17."} for index in range(1, 9)]
            context["evidence"] = "\n".join("[" + source["id"] + "] " + source["citation"]
                                             for source in context["sources"])
            return context

    class RangeLM(FakeLM):
        async def generate(self, model, messages, callback, **kwargs):
            self.calls.append((model, messages))
            self.raw_draft = "Heirloom items grow with their owners [L1–L8]."
            await callback(self.raw_draft)
            return self.raw_draft

    knowledge, lm = RangeKnowledge(), RangeLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid = await session(value)
        body, result = await send(value, sid, "Use 5e and search online for heirloom opinions")
        assert result["status"] == "completed" and not result["error"]
        assert lm.raw_draft == "Heirloom items grow with their owners [L1–L8]."
        main_answer = result["text"].split("\n\nLocal evidence consulted:\n", 1)[0]
        assert all("(Frozen local passage " + str(index) + ", p. 17.)" in main_answer for index in range(1, 9))
        assert "[L1–L8]" not in result["text"] and "Evidence retrieved" not in result["text"]
        assert len(knowledge.conclusions) == 1
        assert knowledge.conclusions[0]["text"] == main_answer
        assert "Local evidence consulted:" in result["text"]
        assert app[STORE].db.execute("SELECT saved FROM conclusion_outbox WHERE run_id=?", (body["id"],)).fetchone()[0] == 1
    finally:
        await value.close()
