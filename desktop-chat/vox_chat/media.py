"""Bounded local media validation and extraction; no document cloud service.

SPDX-License-Identifier: GPL-3.0-or-later.
"""
from __future__ import annotations

import io
import warnings
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

from PIL import Image, ImageOps, UnidentifiedImageError
from pypdf import PdfReader, filters

from .common import ChatError

MAX_DOCUMENT_CHARS = 24000
Image.MAX_IMAGE_PIXELS = 25000000
IMAGE_MIMES = {"image/jpeg": "JPEG", "image/png": "PNG", "image/webp": "WEBP"}
DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
TEXT_MIMES = {"text/plain", "text/markdown", "text/csv", "application/json"}
TEXT_SUFFIXES = frozenset({".txt", ".log", ".py", ".java", ".kt", ".js", ".ts", ".json", ".xml", ".md",
                           ".csv", ".c", ".cpp", ".h", ".hpp", ".yaml", ".yml", ".ini", ".gradle", ".ps1",
                           ".sh", ".kts", ".html", ".css", ".toml", ".properties", ".sql", ".rs", ".go"})
if hasattr(filters, "ZLIB_MAX_OUTPUT_LENGTH"):
    filters.ZLIB_MAX_OUTPUT_LENGTH = 8 * 1024 * 1024


def normalized_image(path: Path) -> bytes:
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("error", Image.DecompressionBombWarning)
            with Image.open(path) as image:
                if image.format not in IMAGE_MIMES.values():
                    raise ChatError("unsupported_image")
                image.load()
                image = ImageOps.exif_transpose(image)
                image.thumbnail((2048, 2048))
                if image.mode in {"RGBA", "LA"}:
                    background = Image.new("RGB", image.size, "white")
                    background.paste(image, mask=image.getchannel("A"))
                    image = background
                else:
                    image = image.convert("RGB")
                out = io.BytesIO()
                image.save(out, "JPEG", quality=88, optimize=True)
                result = out.getvalue()
                if len(result) > 3 * 1024 * 1024:
                    raise ChatError("normalized_image_too_large", 413)
                return result
    except ChatError:
        raise
    except (OSError, ValueError, UnidentifiedImageError, Image.DecompressionBombError,
            Image.DecompressionBombWarning) as exc:
        raise ChatError("invalid_image") from exc


def _excerpt(text: str, label: str, *, limited: bool = False) -> str:
    text = text.replace("\x00", "").strip()
    if not text:
        raise ChatError("document_has_no_extractable_text")
    clipped = len(text) > MAX_DOCUMENT_CHARS
    result = text[:MAX_DOCUMENT_CHARS]
    if clipped or limited:
        return f"[{label}: bounded excerpt; content was omitted. Original uploaded bytes are retained.]\n" + result
    return f"[{label}: extracted locally; layout and non-text content may be missing.]\n" + result


def validate_extract(path: Path, mime: str, name: str) -> str:
    """Validate declared MIME against real bytes. Return bounded text, empty for images."""
    mime = mime.split(";", 1)[0].strip().lower()
    if mime in IMAGE_MIMES:
        try:
            with Image.open(path) as image:
                if image.format != IMAGE_MIMES[mime]:
                    raise ChatError("mime_mismatch")
        except (OSError, ValueError, Image.DecompressionBombError) as exc:
            raise ChatError("invalid_image") from exc
        normalized_image(path)
        return ""
    if (mime.startswith("text/") or mime in TEXT_MIMES or
            (mime == "application/octet-stream" and Path(name).suffix.lower() in TEXT_SUFFIXES)):
        raw = path.read_bytes()
        if len(raw) > 2 * 1024 * 1024:
            raise ChatError("text_document_too_large", 413)
        try:
            text = raw.decode("utf-8-sig")
        except UnicodeDecodeError as exc:
            raise ChatError("text_requires_utf8") from exc
        if "\x00" in text or any(ord(c) < 9 or 13 < ord(c) < 32 for c in text):
            raise ChatError("binary_document_unsupported")
        numbered = "\n".join(f"[L{number}] {line}" for number, line in enumerate(text.splitlines(), 1))
        return _excerpt(numbered, name)
    if mime == "application/pdf":
        try:
            with path.open("rb") as stream:
                if stream.read(5) != b"%PDF-":
                    raise ChatError("mime_mismatch")
            reader = PdfReader(path, strict=True)
            if reader.is_encrypted:
                raise ChatError("encrypted_pdf_unsupported")
            if len(reader.pages) > 200:
                raise ChatError("pdf_too_many_pages", 413)
            texts = []
            for number, page in enumerate(list(reader.pages)[:30], 1):
                # Large uncompressed streams can exhaust memory before text extraction.
                content = page.get_contents()
                if content is not None and len(content.get_data()) > 8 * 1024 * 1024:
                    raise ChatError("pdf_page_too_large", 413)
                page_text = page.extract_text() or ""
                if page_text.strip():
                    texts.append(f"[{name} page {number}]\n{page_text}")
                if sum(len(t) for t in texts) > MAX_DOCUMENT_CHARS:
                    break
            return _excerpt("\n\n".join(texts), name, limited=len(texts) < len(reader.pages))
        except ChatError:
            raise
        except Exception as exc:
            raise ChatError("invalid_pdf") from exc
    if mime == DOCX_MIME:
        try:
            with zipfile.ZipFile(path) as archive:
                entries = archive.infolist()
                if len(entries) > 2000 or sum(item.file_size for item in entries) > 64 * 1024 * 1024:
                    raise ChatError("docx_expansion_too_large", 413)
                target = archive.getinfo("word/document.xml")
                if target.file_size > 8 * 1024 * 1024 or target.flag_bits & 1:
                    raise ChatError("invalid_docx")
                raw = archive.read(target)
                if b"<!DOCTYPE" in raw or b"<!ENTITY" in raw:
                    raise ChatError("invalid_docx")
                document = ET.fromstring(raw)
                texts = []
                for number, paragraph in enumerate((n for n in document.iter() if n.tag.endswith("}p")), 1):
                    text = "".join(node.text or "" for node in paragraph.iter() if node.tag.endswith("}t"))
                    if text.strip():
                        texts.append(f"[P{number}] {text}")
                return _excerpt("\n".join(texts), name)
        except ChatError:
            raise
        except (OSError, ValueError, KeyError, zipfile.BadZipFile, ET.ParseError) as exc:
            raise ChatError("invalid_docx") from exc
    raise ChatError("unsupported_mime", 415)
