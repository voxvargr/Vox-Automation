"""Real bounded-worker smoke checks and isolated subprocess failure fixtures."""
from __future__ import annotations

import asyncio
import sys
import time

import pytest
from pypdf import PdfWriter
from pypdf.generic import DecodedStreamObject, DictionaryObject, NameObject

from vox_chat.common import ChatError
from vox_chat.media_sandbox import MAX_OUTPUT, _run_worker, validate


@pytest.mark.asyncio
async def test_real_text_worker(tmp_path):
    document = tmp_path / "fixture.txt"
    document.write_text("Only this harmless sandbox fixture: snow 雪.", encoding="utf-8")
    text = await validate(document, "text/plain", "fixture.txt")
    assert "harmless sandbox fixture: snow 雪" in text
    assert "extracted locally" in text


@pytest.mark.asyncio
async def test_real_pdf_worker(tmp_path):
    document = tmp_path / "fixture.pdf"
    writer = PdfWriter()
    page = writer.add_blank_page(width=612, height=792)
    font = DictionaryObject({NameObject("/Type"): NameObject("/Font"),
                             NameObject("/Subtype"): NameObject("/Type1"),
                             NameObject("/BaseFont"): NameObject("/Helvetica")})
    page[NameObject("/Resources")] = DictionaryObject({
        NameObject("/Font"): DictionaryObject({NameObject("/F1"): writer._add_object(font)})})
    content = DecodedStreamObject()
    content.set_data(b"BT /F1 12 Tf 20 700 Td (harmless sandbox PDF fixture) Tj ET")
    page[NameObject("/Contents")] = writer._add_object(content)
    with document.open("wb") as stream:
        writer.write(stream)
    assert "harmless sandbox PDF fixture" in await validate(document, "application/pdf", "fixture.pdf")


@pytest.mark.asyncio
async def test_real_worker_preserves_validation_error(tmp_path):
    document = tmp_path / "fixture.pdf"
    document.write_bytes(b"this is not a PDF")
    with pytest.raises(ChatError, match="mime_mismatch"):
        await validate(document, "application/pdf", "fixture.pdf")


@pytest.mark.asyncio
async def test_timeout_kills_and_reaps_worker():
    started = time.monotonic()
    with pytest.raises(ChatError, match="media_validation_timeout"):
        await _run_worker({}, timeout=0.15, command=(sys.executable, "-c", "import time; time.sleep(20)"))
    assert time.monotonic() - started < 5


@pytest.mark.asyncio
async def test_malformed_worker_output_fails_closed():
    with pytest.raises(ChatError, match="media_worker_failed"):
        await _run_worker({}, command=(sys.executable, "-c", "print('not-json')"))


@pytest.mark.asyncio
async def test_oversized_worker_output_is_bounded():
    code = "import sys; sys.stdout.buffer.write(b'x' * " + str(MAX_OUTPUT + 4096) + "); sys.stdout.flush()"
    with pytest.raises(ChatError, match="sandbox_output_too_large"):
        await _run_worker({}, command=(sys.executable, "-c", code))


@pytest.mark.asyncio
async def test_cancel_kills_and_reaps_worker():
    task = asyncio.create_task(_run_worker({}, command=(sys.executable, "-c", "import time; time.sleep(20)")))
    await asyncio.sleep(0.1)
    task.cancel()
    with pytest.raises(asyncio.CancelledError):
        await asyncio.wait_for(task, timeout=5)


@pytest.mark.asyncio
async def test_fragmented_stdout_is_collected():
    code = "import sys,time; sys.stdout.write('{\\\"ok\\\":true,'); sys.stdout.flush(); time.sleep(.05); sys.stdout.write('\\\"extracted\\\":\\\"fixture\\\"}'); sys.stdout.flush()"
    assert await _run_worker({}, command=(sys.executable, "-c", code)) == "fixture"


@pytest.mark.asyncio
async def test_limit_setup_failure_never_imports_decoder():
    code = (
        "import sys; import vox_chat.media_sandbox as sandbox\n"
        "def fail(): raise RuntimeError('fixture setup failure')\n"
        "sandbox._limit_worker=fail\n"
        "status=sandbox._worker()\n"
        "assert 'vox_chat.media' not in sys.modules\n"
        "raise SystemExit(status)\n"
    )
    with pytest.raises(ChatError, match="sandbox_limits_unavailable") as error:
        await _run_worker({}, command=(sys.executable, "-c", code))
    assert error.value.status == 503


@pytest.mark.asyncio
async def test_actual_worker_memory_limit():
    code = (
        "from vox_chat.media_sandbox import _limit_worker\n"
        "_limit_worker()\n"
        "try:\n"
        "    value=bytearray(600*1024*1024)\n"
        "except MemoryError:\n"
        "    print('{\"ok\":true,\"extracted\":\"memory limit enforced\"}')\n"
        "else:\n"
        "    raise SystemExit(7)\n"
    )
    assert await _run_worker({}, command=(sys.executable, "-c", code)) == "memory limit enforced"
