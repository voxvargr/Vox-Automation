from __future__ import annotations

import asyncio
import io
import json
import os
import sys
import zipfile
from pathlib import Path

import pytest

from vox_chat.cli import recover_reservation, reservation_info
from vox_chat.common import ChatError
from vox_chat.coordination import InferenceLease
from vox_chat.media import DOCX_MIME, validate_extract
from vox_chat.process_lock import FileMutex
from vox_chat.store import Store

from conftest import run_body, uid


def test_never_release_replaced_or_foreign_marker(tmp_path):
    path = tmp_path / "marker"
    path.write_text('{"owner":"AutoDev"}')
    lease = InferenceLease(path, "test")
    assert not lease.acquire()
    lease.release()
    assert json.loads(path.read_text())["owner"] == "AutoDev"
    path.unlink()
    assert lease.acquire()
    path.write_text('{"owner":"replacement"}')
    lease.release()
    assert json.loads(path.read_text())["owner"] == "replacement"


def test_recover_only_recorded_dead_owner_with_explicit_idle_confirmation(config, monkeypatch):
    root = Path(config["data_dir"])
    store = Store(root)
    sid, rid = uid(), uid()
    store.create_session("peer", sid, "Chat")
    store.create_run("peer", run_body(sid, id=rid))
    lease = InferenceLease(Path(config["coordination_lock"]), "test", data_dir=str(root.resolve()), run_id=rid)
    assert lease.acquire()
    store.reservation("peer", rid, lease.value)
    store.update("peer", rid, status="running")
    store.close()
    with pytest.raises(ChatError, match="confirm_runtime_idle_required"):
        recover_reservation(config, False)
    # A live or reused PID is deliberately refused; no same-name/process guessing.
    monkeypatch.setattr("vox_chat.cli.process_exists", lambda pid: True)
    with pytest.raises(ChatError, match="helper_still_running"):
        recover_reservation(config, True)
    assert reservation_info(config)["occupied"]
    monkeypatch.setattr("vox_chat.cli.process_exists", lambda pid: False)
    result = recover_reservation(config, True)
    assert result["released"]
    restored = Store(root)
    assert restored.snapshot("peer", rid)["status"] == "interrupted"
    restored.close()


def test_recovery_does_not_touch_foreign_owner(config):
    root = Path(config["data_dir"])
    root.mkdir()
    path = Path(config["coordination_lock"])
    original = b'{"owner":"AutoDev","purpose":"qualification"}'
    path.write_bytes(original)
    with pytest.raises(ChatError, match="foreign_reservation_refused"):
        recover_reservation(config, True)
    assert path.read_bytes() == original


async def test_os_held_mutex_recovers_after_process_crash(tmp_path):
    path = tmp_path / "instance.lock"
    # This child only acquires a temporary fixture lock; it never imports model clients.
    command = ("from pathlib import Path; from vox_chat.process_lock import FileMutex; "
               "import os,sys; lock=FileMutex(Path(sys.argv[1])); "
               "assert lock.acquire(); print('READY',flush=True); os._exit(0)")
    child = await asyncio.create_subprocess_exec(sys.executable, "-c", command, str(path), stdout=asyncio.subprocess.PIPE)
    expected = b"READY\r\n" if os.name == "nt" else b"READY\n"
    assert await child.stdout.readline() == expected
    assert await child.wait() == 0
    first, second = FileMutex(path), FileMutex(path)
    assert first.acquire()
    assert not second.acquire()
    first.release()
    assert second.acquire()
    second.release()


@pytest.mark.parametrize("mime,name", [("text/x-python", "code.py"), ("application/octet-stream", "file.log")])
def test_code_log_document_text_and_binary_rejection(tmp_path, mime, name):
    path = tmp_path / "upload"
    path.write_text("print('local')\n", encoding="utf-8")
    extracted = validate_extract(path, mime, name)
    assert "[L1] print('local')" in extracted
    path.write_bytes(b"binary\x00stuff")
    with pytest.raises(ChatError, match="binary"):
        validate_extract(path, mime, name)


def test_docx_extract_is_bounded_and_blocks_entities(tmp_path):
    path = tmp_path / "document"
    xml = b'<w:document xmlns:w="urn:word"><w:p><w:t>Local document text</w:t></w:p></w:document>'
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr("word/document.xml", xml)
    assert "[P1] Local document text" in validate_extract(path, DOCX_MIME, "document.docx")
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr("word/document.xml", b'<!DOCTYPE x [<!ENTITY x "danger">]><x/>')
    with pytest.raises(ChatError, match="invalid_docx"):
        validate_extract(path, DOCX_MIME, "document.docx")


def test_large_document_excerpt_is_explicit(tmp_path):
    path = tmp_path / "document"
    path.write_text("text " * 10000, encoding="utf-8")
    extracted = validate_extract(path, "text/plain", "large.txt")
    assert "bounded excerpt; content was omitted" in extracted
    assert len(extracted) < 24500


def test_pdf_extraction_keeps_filename_and_real_page_numbers(tmp_path):
    from pypdf import PdfWriter
    from pypdf.generic import DecodedStreamObject, DictionaryObject, NameObject

    writer = PdfWriter()
    for text in ("First page evidence", "Second page evidence"):
        page = writer.add_blank_page(width=612, height=792)
        font = DictionaryObject({NameObject("/Type"): NameObject("/Font"),
                                 NameObject("/Subtype"): NameObject("/Type1"),
                                 NameObject("/BaseFont"): NameObject("/Helvetica")})
        page[NameObject("/Resources")] = DictionaryObject({
            NameObject("/Font"): DictionaryObject({NameObject("/F1"): writer._add_object(font)})})
        content = DecodedStreamObject()
        content.set_data(f"BT /F1 12 Tf 50 700 Td ({text}) Tj ET".encode())
        page[NameObject("/Contents")] = writer._add_object(content)
    path = tmp_path / "report.pdf"
    with path.open("wb") as stream:
        writer.write(stream)
    extracted = validate_extract(path, "application/pdf", "report.pdf")
    assert "[report.pdf page 1]\nFirst page evidence" in extracted
    assert "[report.pdf page 2]\nSecond page evidence" in extracted
