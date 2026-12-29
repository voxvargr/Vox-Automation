"""Opt-in integration: put the standalone knowledge project's src on PYTHONPATH.

Uses its actual catalog/service/HTTP adapter, synthetic F: data, and a fake LM/web provider.
"""
import hashlib

import pytest
from aiohttp.test_utils import TestClient, TestServer

pytest.importorskip("dnd_knowledge.service")
from dnd_knowledge.catalog import Catalog
from dnd_knowledge.research import ResearchStore
from dnd_knowledge.server import create_app as knowledge_app
from dnd_knowledge.service import KnowledgeService
from vox_chat.common import PREFIX
from vox_chat.server import ENGINE, STORE, create_app
from test_dnd_knowledge import send
from test_protocol import FakeLM, FakeResearch, Identity, session


class FixtureWeb:
    calls = 0
    async def search(self, query):
        self.calls += 1
        return [{"href": "https://example.org/rule"}]
    async def fetch(self, url):
        return {"url": url, "title": "Synthetic D&D 5e 2014 discussion", "published_at": "2025-01-01",
                "text": "This D&D 5e 2014 Azure Lantern community opinion discusses concentration. " * 15}


@pytest.mark.asyncio
async def test_actual_service_through_vox_has_shared_corrections_printed_pages_and_research(config, tmp_path):
    assert tmp_path.drive.upper() == "F:", "Run integration with --basetemp on F:"
    catalog = Catalog(tmp_path / "library")
    originals = {}
    for edition, text, page in (("5e-2014", "Azure Lantern lasts one minute and uses concentration.", "203"),
                                ("3.5e", "Azure Lantern lasts ten rounds.", "67")):
        originals[edition] = catalog.ingest_source(content_hash=hashlib.sha256((edition + text).encode()).hexdigest(),
            title="Synthetic Handbook", edition=edition, authority="official", path=str(tmp_path / (edition + ".pdf")),
            sections=[{"text": text, "pdf_page": 9, "printed_page": page, "page_verified": True, "heading": "Azure Lantern"}])
    pending = catalog.ingest_source(content_hash=hashlib.sha256(b"unknown-source").hexdigest(), title="Unknown Lantern Notes",
        edition=None, authority="homebrew", path=str(tmp_path / "unknown.txt"), kind="text",
        sections=[{"text": "Azure Lantern duration needs identification.", "heading": "Azure Lantern"}])
    web = FixtureWeb()
    service = KnowledgeService(catalog, tmp_path, research=ResearchStore(tmp_path, catalog, web=web))
    lm = FakeLM()
    try:
        async with TestServer(knowledge_app(service, "fixture-service-token")) as server:
            config = {**config, "knowledge_url": str(server.make_url("/")).rstrip("/"), "knowledge_token": "fixture-service-token"}
            app = create_app(config, verifier=Identity(), lm=lm, research=FakeResearch())
            async with TestClient(TestServer(app)) as phone:
                phone.session.headers["Authorization"] = "Bearer " + config["token"]
                sid = await session(phone)
                first, answer = await send(phone, sid, "Explain Azure Lantern in 5e and compare 3.5e.")
                assert answer["knowledge"]["primary_edition"] == "5e-2014"
                assert "p. 203" in answer["text"] and "p. 9" not in answer["text"]
                assert any(s["edition"] == "3.5e" and s["comparison"] for s in answer["sources"])
                assert not web.calls and not service.research.history()
                old = app[STORE].knowledge_context("phone-a", first["id"])
                before = len(lm.calls)
                _, corrected = await send(phone, sid, "/classify " + pending["id"] + " 3.5")
                assert corrected["status"] == "completed"
                assert catalog.get_source(pending["id"])["edition"] == "3.5e"
                _, mapped = await send(phone, sid, "/page " + originals["5e-2014"]["id"] + " 9 A-3")
                assert mapped["status"] == "completed" and len(lm.calls) == before
                proposal = service.tags.propose(pending["id"], [{"field": "topics", "value": ["lanterns"],
                    "confidence": .5, "evidence": "Synthetic heading only; needs confirmation."}])["proposals"][0]
                assert proposal["status"] == "pending"
                _, tagged = await send(phone, sid, "/tag " + proposal["id"] + " combat, spells")
                assert tagged["status"] == "completed" and len(lm.calls) == before
                assert catalog.get_source(pending["id"])["metadata"]["topics"] == ["combat", "spells"]
                assert catalog.get_source(pending["id"])["metadata"]["tagging"]["topics"]["origin"] == "user"
                _, followup = await send(phone, sid, "How long does Azure Lantern last?")
                assert "p. A-3" in followup["text"]
                assert app[STORE].knowledge_context("phone-a", first["id"]) == old
                _, researched = await send(phone, sid, "/web Explain Azure Lantern in 5e.")
                assert researched["status"] == "completed", researched
                assert researched["knowledge"]["conclusion_saved"] is True
                assert web.calls == 1 and len(service.research.history()) == 1
                assert service.research.db.execute("SELECT count(*) FROM conclusions").fetchone()[0] == 1
                assert not app[ENGINE].research.calls
    finally:
        service.close()
