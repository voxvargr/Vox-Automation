from __future__ import annotations

import gzip
import zlib

import pytest

from vox_chat.common import ChatError
from vox_chat.research import PageResult, Researcher, read_bounded_response
from test_lm_research import FakeResponse

EVIDENCE = "A primary source reports actual tested facts with explicit measurements, qualifications and dates. " * 3


@pytest.mark.parametrize("encoding,compress", [("gzip", gzip.compress), ("deflate", zlib.compress)])
async def test_compressed_html_decodes_fragmented_with_hard_expansion_bound(encoding, compress):
    wire = compress(EVIDENCE.encode())
    response = FakeResponse(headers={"Content-Encoding": encoding}, pieces=[wire[:6], wire[6:]])
    assert (await read_bounded_response(response)).decode() == EVIDENCE
    bomb = FakeResponse(headers={"Content-Encoding": encoding}, pieces=[compress(b"a" * 100000)])
    with pytest.raises(ChatError, match="expanded_body_too_large"):
        await read_bounded_response(bomb, decoded_limit=1000)


class NoWeather:
    async def gather(self, message, *, context=None):
        return None


async def test_supplied_link_retrieved_before_search_and_survives_search_failure(monkeypatch):
    calls = []

    async def destination(url):
        return None

    async def read(session, url):
        calls.append("read")
        return PageResult(url, text=EVIDENCE)

    async def search(query):
        calls.append("search")
        raise OSError("fixture offline")

    monkeypatch.setattr("vox_chat.research.public_destination", destination)
    monkeypatch.setattr("vox_chat.research.read_page_result", read)
    researcher = Researcher(weather=NoWeather())
    monkeypatch.setattr(researcher, "_search", search)
    sources, text = await researcher.gather("Read https://example.org/report please")
    assert calls == ["read", "search"]
    assert sources[0]["url"] == "https://example.org/report"
    assert EVIDENCE in text and "search_unavailable" in text


async def test_unreadable_titles_are_failure_and_fallback_tries_later_hosts(monkeypatch):
    calls = []

    async def destination(url):
        return None

    async def read(session, url):
        calls.append(url)
        return PageResult(url, text=EVIDENCE) if "four.example" in url else PageResult(url, error="http_403")

    async def search(query):
        return [{"title": f"Title {n}", "href": f"https://{host}/report", "body": "This page has an answer."}
                for n, host in enumerate(["one.example", "two.example", "three.example", "four.example"])]

    monkeypatch.setattr("vox_chat.research.public_destination", destination)
    monkeypatch.setattr("vox_chat.research.read_page_result", read)
    researcher = Researcher(weather=NoWeather())
    monkeypatch.setattr(researcher, "_search", search)
    sources, text = await researcher.gather("Find the original report")
    assert len(calls) == 4 and sources[0]["url"] == "https://four.example/report"
    assert "http_403" in text and "App-retrieved page excerpt" in text
    async def all_blocked(session, url):
        return PageResult(url, error="http_403")
    monkeypatch.setattr("vox_chat.research.read_page_result", all_blocked)
    with pytest.raises(ChatError, match="web_research_no_readable_sources"):
        await researcher.gather("Find the original report")


async def test_primary_distinct_sources_prioritized_and_max_three_successes(monkeypatch):
    calls = []

    async def destination(url):
        return None

    async def read(session, url):
        calls.append(url)
        return PageResult(url, text=EVIDENCE)

    async def search(query):
        return [{"title": "Article", "href": url} for url in ["https://ads.example/a", "https://ads.example/b",
               "https://agency.gov/data", "https://university.edu/study", "https://four.example/report"]]

    monkeypatch.setattr("vox_chat.research.public_destination", destination)
    monkeypatch.setattr("vox_chat.research.read_page_result", read)
    researcher = Researcher(weather=NoWeather())
    monkeypatch.setattr(researcher, "_search", search)
    sources, _ = await researcher.gather("Find independent original evidence")
    assert calls[:2] == ["https://agency.gov/data", "https://university.edu/study"]
    assert len(sources) == len(calls) == 3


async def test_evidence_budget_counts_utf8_headers_and_omission_labels(monkeypatch):
    async def destination(url):
        return None
    async def read(session, url):
        return PageResult(url, text=("測定された正確な資料 with facts and measurements. " * 150))
    async def search(query):
        return [{"title": "Measured evidence", "href": f"https://source{i}.example/report"} for i in range(6)]
    monkeypatch.setattr("vox_chat.research.public_destination", destination)
    monkeypatch.setattr("vox_chat.research.read_page_result", read)
    researcher = Researcher(weather=NoWeather())
    monkeypatch.setattr(researcher, "_search", search)
    sources, text = await researcher.gather("Find measured evidence", evidence_budget=1400)
    assert len(text.encode("utf-8")) <= 1400
    assert "shortened" in text
    assert all(f"[{source['id']}] App-retrieved" in text for source in sources)
    with pytest.raises(ChatError, match="context_too_large"):
        await researcher.gather("Find measured evidence", evidence_budget=100)
