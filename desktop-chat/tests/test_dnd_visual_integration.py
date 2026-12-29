"""Run with the isolated knowledge environment and both project sources on PYTHONPATH.

Uses real PDF rendering and authenticated local HTTP, with a fake vision model.
"""
import hashlib
import json
from pathlib import Path

import pytest
from aiohttp.test_utils import TestClient, TestServer

pytest.importorskip("dnd_knowledge.vision")
pytest.importorskip("pypdfium2")
from reportlab.pdfgen.canvas import Canvas
from dnd_knowledge.catalog import Catalog
from dnd_knowledge.server import create_app as knowledge_app
from dnd_knowledge.service import KnowledgeService
from dnd_knowledge.vision import VisionService
from vox_chat.common import PREFIX
from vox_chat.server import STORE, create_app
from conftest import run_body
from test_protocol import FakeLM, FakeResearch, Identity, session, wait_status


@pytest.mark.asyncio
async def test_vox_inspect_uses_service_owned_lease_original_pixels_and_printed_citation(config, tmp_path):
    assert tmp_path.drive.upper() == "F:", "Visual integration fixtures must live on F:"
    original = tmp_path / "synthetic-map.pdf"
    writer = Canvas(str(original))
    for position in range(1, 10):
        writer.setFillColorRGB(0, 0, 1); writer.rect(50, 50, 300, 200, fill=1)
        writer.drawString(80, 700, "Printed book page 203" if position == 9 else "Front matter")
        writer.showPage()
    writer.save()
    catalog = Catalog(tmp_path / "library")
    source = catalog.ingest_source(content_hash=hashlib.sha256(original.read_bytes()).hexdigest(),
        title="Synthetic Map Handbook", edition="5e-2014", authority="synthetic", path=str(original),
        sections=[{"text": "Azure Lantern map", "pdf_page": 9, "printed_page": "203", "page_verified": True}])
    marker = Path(config["coordination_lock"])
    class VisionLM:
        inference_uncertain = False
        calls = 0
        def generate(self, model, messages, *, max_tokens):
            assert json.loads(marker.read_text())["owner"].startswith("dnd-vision:")
            assert messages[1]["content"][1]["image_url"]["url"].startswith("data:image/jpeg;base64,")
            self.calls += 1
            return "A blue room; small labels are unreadable."
    vision_lm, answer_lm = VisionLM(), FakeLM()
    service = KnowledgeService(catalog, tmp_path)
    service.vision = VisionService(tmp_path, inference_lock=marker, client=vision_lm)
    try:
        async with TestServer(knowledge_app(service, "fixture-token")) as local:
            settings = {**config, "knowledge_url": str(local.make_url("/")).rstrip("/"), "knowledge_token": "fixture-token"}
            app = create_app(settings, verifier=Identity(), lm=answer_lm, research=FakeResearch())
            async with TestClient(TestServer(app)) as phone:
                phone.session.headers["Authorization"] = "Bearer " + config["token"]
                sid = await session(phone)
                body = run_body(sid, preset="dnd", message="/inspect " + source["id"] + " 9 Describe the map")
                assert (await phone.post(PREFIX + "/runs", json=body)).status == 202
                result = await wait_status(phone, body["id"], {"completed", "failed", "interrupted"})
                assert result["status"] == "completed", result
                assert "p. 203" in result["text"] and "p. 9" not in result["text"]
                assert "qwen3.8-27b" in result["text"]
                provenance = app[STORE].knowledge_context("phone-a", body["id"])["visual_inspection"]
                assert len(provenance["pixel_hash"]) == 64 and provenance["content_hash"] == source["content_hash"]
                assert vision_lm.calls == 1 and not answer_lm.calls and not answer_lm.metadata_calls
                assert not marker.exists() and app[STORE].db.execute("SELECT count(*) FROM reservations").fetchone()[0] == 0
                assert (await phone.post(PREFIX + "/runs", json=body)).status == 202 and vision_lm.calls == 1
                foreign = b'{"owner":"foreign-checkpoint"}'
                marker.write_bytes(foreign)
                blocked = run_body(sid, preset="dnd", message="/inspect " + source["id"] + " 9 Read the northern labels")
                assert (await phone.post(PREFIX + "/runs", json=blocked)).status == 202
                refused = await wait_status(phone, blocked["id"], {"failed", "interrupted"})
                assert refused["status"] == "failed" and refused["error"] == "shared_inference_reserved"
                assert marker.read_bytes() == foreign and vision_lm.calls == 1
    finally:
        service.close()
