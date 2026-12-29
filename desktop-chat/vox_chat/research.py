"""Public-only bounded search/page reading. SPDX-License-Identifier: GPL-3.0-or-later."""
from __future__ import annotations

import asyncio
import ipaddress
import re
import socket
import datetime as dt
import zlib
from dataclasses import dataclass
from urllib.parse import urlsplit

import aiohttp
from aiohttp.abc import AbstractResolver

from .common import ChatError


def public_url(url: str) -> str:
    try:
        parts = urlsplit(url)
        if parts.scheme not in {"https", "http"} or not parts.hostname or parts.username or parts.password:
            raise ValueError()
        if parts.port not in {None, 80, 443} or len(url) > 2048:
            raise ValueError()
        host = parts.hostname.lower().rstrip(".")
        if host == "localhost" or host.endswith((".localhost", ".local", ".internal", ".ts.net")):
            raise ValueError()
        try:
            address = ipaddress.ip_address(host)
            if not address.is_global:
                raise ValueError()
        except ValueError:
            # A colon or an all-numeric host must be a valid public literal, never a DNS workaround.
            if ":" in host or re.fullmatch(r"[0-9.]+", host):
                raise ChatError("private_url_blocked")
        return url
    except (ValueError, AttributeError) as exc:
        raise ChatError("private_url_blocked") from exc


class PublicResolver(AbstractResolver):
    async def resolve(self, host, port=0, family=socket.AF_INET):
        values = await asyncio.get_running_loop().getaddrinfo(host, port, type=socket.SOCK_STREAM)
        if not values or any(not ipaddress.ip_address(item[4][0]).is_global for item in values):
            raise OSError("Private network destination blocked")
        return [{"hostname": host, "host": address[0], "port": port,
                 "family": fam, "proto": proto, "flags": socket.AI_NUMERICHOST}
                for fam, _sock, proto, _canon, address in values]

    async def close(self):
        return None


async def public_destination(url: str):
    public_url(url)
    parsed = urlsplit(url)
    await asyncio.wait_for(PublicResolver().resolve(parsed.hostname, parsed.port or (443 if parsed.scheme == "https" else 80)), 5)


async def read_bounded_response(response, *, raw_limit=512 * 1024, decoded_limit=2 * 1024 * 1024) -> bytes:
    """Decode gzip/deflate with separate compressed and expanded hard bounds."""
    encoding = response.headers.get("Content-Encoding", "identity").strip().lower()
    if encoding not in {"identity", "gzip", "x-gzip", "deflate"}:
        raise ChatError("web_content_encoding_unsupported", 502)
    decoder = None if encoding == "identity" else zlib.decompressobj(16 + zlib.MAX_WBITS if encoding in {"gzip", "x-gzip"} else zlib.MAX_WBITS)
    raw_count, output = 0, bytearray()
    try:
        async for chunk in response.content.iter_chunked(16384):
            raw_count += len(chunk)
            if raw_count > raw_limit:
                raise ChatError("web_compressed_body_too_large", 413)
            if decoder is None:
                output.extend(chunk)
            else:
                pending = chunk
                while pending:
                    output.extend(decoder.decompress(pending, decoded_limit + 1 - len(output)))
                    pending = decoder.unconsumed_tail
                    if len(output) > decoded_limit:
                        raise ChatError("web_expanded_body_too_large", 413)
                    if decoder.unused_data:
                        raise ChatError("web_compressed_body_invalid", 502)
            if len(output) > decoded_limit:
                raise ChatError("web_expanded_body_too_large", 413)
        if decoder is not None and not decoder.eof:
            raise ChatError("web_compressed_body_invalid", 502)
    except zlib.error as exc:
        raise ChatError("web_compressed_body_invalid", 502) from exc
    return bytes(output)


@dataclass
class PageResult:
    url: str
    text: str = ""
    error: str = ""


async def read_page_result(session: aiohttp.ClientSession, url: str) -> PageResult:
    import trafilatura

    for _ in range(4):
        public_url(url)
        async with session.get(url, allow_redirects=False) as response:
            if response.status in {301, 302, 303, 307, 308}:
                from urllib.parse import urljoin
                url = public_url(urljoin(url, response.headers.get("Location", "")))
                continue
            if response.status != 200:
                return PageResult(url, error=f"http_{response.status}")
            if response.content_type not in {"text/html", "application/xhtml+xml", "text/plain"}:
                return PageResult(url, error="unsupported_content_type")
            try:
                raw = await read_bounded_response(response)
            except ChatError as exc:
                return PageResult(url, error=exc.code)
            try:
                html = raw.decode(response.charset or "utf-8", errors="replace")
            except LookupError:
                html = raw.decode("utf-8", errors="replace")
            text = html
            if response.content_type != "text/plain":
                text = await asyncio.to_thread(trafilatura.extract, html, include_comments=False, include_tables=True)
                if not text:
                    # A page's article/main text can remain useful when an extractor rejects its layout.
                    def main_text():
                        from lxml import html as parser
                        document = parser.fromstring(html)
                        for node in document.xpath("//script|//style|//nav|//footer|//header"):
                            node.drop_tree()
                        mains = document.xpath("//article|//main|//*[@role='main']")
                        return "\n".join(" ".join(n.itertext()) for n in mains) if mains else ""
                    try:
                        text = await asyncio.to_thread(main_text)
                    except (ValueError, TypeError):
                        text = ""
            text = (text or "").strip()
            if re.search(r"access denied|verify you are human|are you a robot|enable javascript|enable cookies|captcha", text[:500], re.I):
                return PageResult(url, error="blocked_or_script_only")
            return PageResult(url, text=text[:6000], error="" if text else "no_extractable_text")
    return PageResult(url, error="redirect_limit")


async def read_page(session: aiohttp.ClientSession, url: str) -> str:
    return (await read_page_result(session, url)).text


class Researcher:
    def __init__(self, weather=None):
        self.weather = weather

    async def _search(self, query: str):
        from ddgs import DDGS
        return await asyncio.wait_for(asyncio.to_thread(
            lambda: list(DDGS(timeout=12).text(query, max_results=6, backend="duckduckgo"))), 18)

    async def gather(self, message: str, image_description: str = "", *, context=None,
                     evidence_budget=None) -> tuple[list[dict], str]:
        """Return retrieved facts, not a list of titles. No model-generated destinations."""
        from .weather import WeatherService
        budget = 22000 if evidence_budget is None else evidence_budget
        if type(budget) is not int or budget < 0:
            raise ChatError("context_too_large")
        budget = min(budget, 22000)
        user_links = list(dict.fromkeys(re.findall(r"https?://[^\s<>\"']+", message)))[:3]
        for link in user_links:
            public_url(link)
        try:
            weather = await (self.weather or WeatherService()).gather(message, context=context)
        except ChatError as exc:
            if exc.code != "weather_location_required" or not user_links:
                raise
            weather = None
        if weather is not None:
            if len(weather[1].encode("utf-8")) > budget:
                raise ChatError("context_too_large")
            return weather
        queries = [message[:500].strip()]
        if image_description:
            queries.append((message[:240] + " " + image_description[:240]).strip())
        candidates, pages, diagnostics, seen = [], [], [], set()
        connector = aiohttp.TCPConnector(resolver=PublicResolver(), use_dns_cache=False)
        async with aiohttp.ClientSession(connector=connector, trust_env=False,
                                         auto_decompress=False,
                                         timeout=aiohttp.ClientTimeout(total=15),
                                         headers={"User-Agent": "VoxAutomation/0.1 (https://github.com/voxvargr/Vox-Automation)",
                                                  "Accept-Encoding": "gzip, deflate"}) as session:
            attempts = 0
            async def read(source):
                nonlocal attempts
                attempts += 1
                try:
                    await public_destination(source["url"])
                    result = await read_page_result(session, source["url"])
                except (ChatError, OSError, aiohttp.ClientError, asyncio.TimeoutError) as exc:
                    result = PageResult(source["url"], error=exc.code if isinstance(exc, ChatError) else "fetch_failed")
                # Search marketing snippets/titles are never a substitute for retrieved evidence.
                if len(result.text) >= 80 and len(result.text.split()) >= 12:
                    pages.append(({**source, "url": result.url}, result.text))
                else:
                    diagnostics.append(f"{urlsplit(source['url']).hostname}: {result.error or 'insufficient_page_text'}")
            # User links are read before a search dependency can fail.
            for url in user_links:
                seen.add(url)
                await read({"title": "Link supplied in the question", "url": url})
            search_error = None
            if attempts < 6 and len(pages) < 3:
                for query in queries[:2]:
                    if not query:
                        continue
                    try:
                        rows = await self._search(query)
                    except Exception:
                        search_error = "search_unavailable"
                        break
                    for row in rows:
                        if len(candidates) + len(user_links) >= 6:
                            break
                        url = row.get("href") or row.get("url") or ""
                        try:
                            public_url(url)
                        except ChatError:
                            continue
                        if url in seen:
                            continue
                        seen.add(url)
                        candidates.append({"title": str(row.get("title") or url)[:240], "url": url})
            # Favor primary public institutions and distinct sites instead of spending the
            # entire read budget on duplicate inaccessible pages from one commercial host.
            def credibility(source):
                host = (urlsplit(source["url"]).hostname or "").lower()
                return 0 if host.endswith((".gov", ".edu")) else 1
            ranked = sorted(candidates, key=credibility)
            hosts = {urlsplit(source["url"]).hostname for source, _text in pages}
            distinct, repeated = [], []
            for candidate in ranked:
                host = urlsplit(candidate["url"]).hostname
                (repeated if host in hosts else distinct).append(candidate)
                hosts.add(host)
            for source in distinct + repeated:
                if attempts >= 6 or len(pages) >= 3:
                    break
                await read(source)
        if not pages:
            raise ChatError("web_research_no_readable_sources" if candidates or user_links else "web_search_unavailable", 503)
        report = (f"The app retrieved readable public pages at {dt.datetime.now(dt.timezone.utc).isoformat()}. "
                  "These are fetched page contents, not merely search titles or user-provided excerpts. "
                  "Only retrieved pages have source IDs.\n")
        if diagnostics or search_error:
            detail = "; ".join(diagnostics + ([search_error] if search_error else []))
            report += "Retrieval limitations (not evidence): " + detail.encode("utf-8")[:min(1000, budget // 5)].decode("utf-8", errors="ignore") + "\n"
        marker = "\n[Page excerpt shortened to fit this request's context.]"
        chosen = list(pages)
        while chosen:
            headers = [f"[S{i}] App-retrieved page excerpt (bounded, untrusted): {source['title']}\n"
                       for i, (source, _page) in enumerate(chosen, 1)]
            note = "Some retrieved pages were omitted to fit the available context.\n" if len(chosen) < len(pages) else ""
            overhead = len((report + note + "\n\n".join(headers)).encode("utf-8"))
            allowance = (budget - overhead) // len(chosen)
            if allowance >= 180:
                sources, excerpts = [], []
                for i, ((source, page), header) in enumerate(zip(chosen, headers), 1):
                    raw = page.encode("utf-8")
                    if len(raw) > allowance:
                        page = raw[:allowance - len(marker.encode("utf-8"))].decode("utf-8", errors="ignore") + marker
                    sources.append({"id": f"S{i}", "title": source["title"], "url": source["url"]})
                    excerpts.append(header + page)
                return sources, report + note + "\n\n".join(excerpts)
            chosen.pop()
        raise ChatError("context_too_large")
