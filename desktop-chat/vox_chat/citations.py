"""Bounded citation validation against frozen trusted source metadata."""
from __future__ import annotations

import re


_MARKER = re.compile(r"\[((?:L|W|S|V)\d+)\]")
_UNICODE_MARKER = re.compile(r"【((?:L|W|S|V)\d+)】")
_UNICODE_RANGE = re.compile(r"【([A-Za-z]\d+\s*[-–—]\s*[A-Za-z]\d+)】")
_MARKER_RANGE = re.compile(r"\[([A-Za-z])(\d+)\s*[-–—]\s*([A-Za-z])(\d+)\]")
_MAX_MARKER_RANGE = 64
_LABEL = r"(?:[A-Za-z]{1,3}[-–—]\d+[A-Za-z]?|\d+[A-Za-z]?|[ivxlcdmIVXLCDM]+)"
_PAGE = re.compile(r"\b(?:pp?\.\s*|pages?\s+)(?P<label>" + _LABEL +
                   r"(?:\s*(?:[-–—]|to)\s*" + _LABEL + r")?)(?![\w–—-])", re.I)


def _page_label(value):
    return re.sub(r"\s+", "", str(value)).replace("–", "-").replace("—", "-").casefold()


def citation_text(source):
    return str(source.get("citation") or source.get("url") or "")


def render_citations(draft: str, sources: list[dict], *, require_inline: bool = False) -> tuple[str, bool]:
    """Render trusted markers, withholding a draft with unsupported references.

    This checks the supported marker/page-label syntax, not factual entailment.
    Page ranges must be a single verified supplied label; endpoints do not prove
    every intervening page. Legacy frozen records trust non-null printed_page;
    an explicit page_verified=False always prevents it authorizing a page claim.
    """
    # GPT-oss can emit these paired brackets for the same frozen source IDs.
    draft = _UNICODE_MARKER.sub(r"[\1]", draft)
    draft = _UNICODE_RANGE.sub(r"[\1]", draft)
    indexed = {str(source["id"]): source for source in sources
               if source.get("id") and citation_text(source)}
    invalid_range = False

    def expand_range(match):
        nonlocal invalid_range
        prefix, first, last_prefix, last = match.groups()
        if prefix not in {"L", "W", "S", "V"} or prefix != last_prefix or max(len(first), len(last)) > 9:
            invalid_range = True
            return match[0]
        start, end = int(first), int(last)
        if end < start or end - start + 1 > _MAX_MARKER_RANGE:
            invalid_range = True
            return match[0]
        ids = [prefix + str(number) for number in range(start, end + 1)]
        if first != str(start) or last != str(end) or any(source_id not in indexed for source_id in ids):
            invalid_range = True
            return match[0]
        return " ".join("[" + source_id + "]" for source_id in ids)

    draft = _MARKER_RANGE.sub(expand_range, draft)
    unknown = invalid_range or any(match[1] not in indexed for match in _MARKER.finditer(draft))
    book_evidence = any(source.get("kind") == "book" or source.get("printed_page") is not None
                        or source.get("kind") == "visual_interpretation" and source.get("pdf_page") is not None
                        for source in sources)
    verified_pages = {_page_label(source["printed_page"]) for source in sources
                      if source.get("printed_page") is not None and source.get("page_verified") is not False}
    bad_page = book_evidence and any(_page_label(match["label"]) not in verified_pages
                                     for match in _PAGE.finditer(draft))
    if unknown or bad_page or require_inline and not _MARKER.search(draft):
        answer = ("D&D answer withheld: the generated draft contained an unvalidated source reference or printed-page claim. "
                  "The draft was not saved as a researched conclusion. Please use the trusted references below or ask a new question.")
        citations = list(dict.fromkeys(citation_text(source) for source in sources if citation_text(source)))
        if citations:
            answer += "\n\nTrusted evidence for this run:\n" + "\n".join("- " + value for value in citations)
        return answer, False
    cited = set()

    def replace(match):
        cited.add(match[1])
        return "(" + citation_text(indexed[match[1]]) + ")"

    answer = _MARKER.sub(replace, draft)
    if indexed and not cited:
        answer += ("\n\nEvidence retrieved for this question (the answer did not identify individual supporting passages):\n"
                   + "\n".join("- " + citation_text(source) for source in indexed.values()))
    return answer, True
