from __future__ import annotations

import asyncio
import json
import socket

import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from vox_chat.common import ChatError
from vox_chat.lm import LMClient, MAX_RESPONSE_FORMAT_BYTES, completion_request, validate_endpoint
from vox_chat.research import PublicResolver, public_url, read_page


async def test_real_adapter_streams_against_fake_http_server_only(config):
    received = []

    async def models(request):
        response = web.StreamResponse(headers={"Content-Type": "application/json"})
        await response.prepare(request)
        body = json.dumps({"models": [
            {"key": "text-model", "type": "llm", "capabilities": {"vision": False},
             "loaded_instances": [{"config": {"context_length": 32768}}]},
            {"key": "vision-model", "type": "llm", "capabilities": {"vision": True}, "loaded_instances": []},
            {"key": "embed", "type": "embedding"}]}).encode()
        await response.write(body[:9])
        await asyncio.sleep(0.01)
        await response.write(body[9:])
        return response

    async def chat(request):
        received.append(await request.json())
        response = web.StreamResponse(headers={"Content-Type": "text/event-stream"})
        await response.prepare(request)
        await response.write(b": heartbeat\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"Hello \"}}]}\n\n")
        await response.write(b"data: {\"choices\":[{\"delta\":{\"content\":\"world\"},\"finish_reason\":\"stop\"}]}\n\n")
        await response.write(b"data: [DONE]\n\n")
        return response

    app = web.Application()
    app.add_routes([web.get("/api/v1/models", models), web.post("/v1/chat/completions", chat)])
    server = TestServer(app)
    await server.start_server()
    try:
        lm = LMClient({**config, "lmstudio_url": str(server.make_url("/v1"))})
        catalogue = await lm.models()
        assert len(catalogue) == 2
        assert lm.context_tokens("text-model") == 32768
        assert lm.context_tokens("vision-model") == 16384
        assert catalogue[1]["vision"] is True
        chunks = []

        async def progress(text):
            chunks.append(text)

        result = await lm.generate("text-model", [{"role": "user", "content": "Question"}], progress)
        assert result == "Hello world"
        assert chunks == ["Hello ", "Hello world"]
        assert received[0] == {"model": "text-model", "messages": [{"role": "user", "content": "Question"}],
                               "stream": True, "temperature": 0.3, "max_tokens": 2048}
        assert lm.inference_uncertain is False
    finally:
        await server.close()


async def test_optional_bounded_json_schema_uses_the_same_stream_adapter_and_exact_wire_body(config):
    received = []
    schema = {"type": "json_schema", "json_schema": {"name": "fixture", "strict": True,
        "schema": {"type": "object", "properties": {"answer": {"type": "string", "maxLength": 30}},
                   "required": ["answer"], "additionalProperties": False}}}

    async def chat(request):
        received.append(await request.json())
        response = web.StreamResponse(headers={"Content-Type": "text/event-stream"})
        await response.prepare(request)
        for fragment, finish in [('{"answer":', None), ('"supported"}', "stop")]:
            await response.write(("data: " + json.dumps({"choices": [{"delta": {"content": fragment},
                                                                       "finish_reason": finish}]}) + "\n\n").encode())
        await response.write(b"data: [DONE]\n\n")
        return response

    app = web.Application();app.router.add_post("/v1/chat/completions", chat)
    server = TestServer(app);await server.start_server()
    try:
        lm = LMClient({**config, "lmstudio_url": str(server.make_url("/v1"))})
        chunks = []
        async def progress(text):chunks.append(text)
        messages = [{"role": "user", "content": "Review only supplied evidence"}]
        result = await lm.generate("fixture", messages, progress, max_tokens=4096, response_format=schema)
        assert json.loads(result) == {"answer": "supported"} and len(received) == 1
        assert received[0] == {"model": "fixture", "messages": messages, "stream": True,
                               "temperature": 0.3, "max_tokens": 4096, "response_format": schema}
        assert received[0]["response_format"] == schema and chunks[-1] == result
        assert not lm.inference_uncertain
    finally:
        await server.close()


@pytest.mark.parametrize("refused", [False, True])
async def test_schema_refusal_or_incomplete_stream_never_downgrades_or_retries(config, refused):
    calls = []
    schema = {"type": "json_schema", "json_schema": {"name": "fixture", "strict": True,
        "schema": {"type": "object", "properties": {}, "additionalProperties": False}}}
    async def chat(request):
        calls.append(await request.json())
        if refused:return web.json_response({"error": "Schema unsupported"}, status=400)
        return web.Response(text='data: {"choices":[{"delta":{"content":"{"}}]}\n\n',
                            content_type="text/event-stream")
    app=web.Application();app.router.add_post("/v1/chat/completions",chat)
    server=TestServer(app);await server.start_server()
    try:
        lm=LMClient({**config,"lmstudio_url":str(server.make_url("/v1"))})
        async def progress(text):pass
        with pytest.raises(ChatError,match="lmstudio_request_failed" if refused else "model_stream_interrupted"):
            await lm.generate("fixture",[],progress,response_format=schema)
        assert len(calls)==1 and calls[0]["response_format"]==schema
        assert lm.inference_uncertain is (not refused)
    finally:await server.close()


def test_optional_format_is_copied_and_oversized_format_is_rejected_before_admission():
    schema={"type":"json_schema","json_schema":{"name":"fixture","schema":{"type":"object"}}}
    request=completion_request("fixture",[],response_format=schema)
    schema['json_schema']['schema']['type']='string'
    assert request['response_format']['json_schema']['schema']['type']=='object'
    with pytest.raises(ChatError,match='model_response_format_invalid'):
        completion_request('fixture',[],response_format={'padding':'x'*MAX_RESPONSE_FORMAT_BYTES})


async def test_incomplete_model_stream_is_uncertain_and_never_retried(config):
    calls = 0

    async def incomplete(request):
        nonlocal calls
        calls += 1
        return web.Response(text='data: {"choices":[{"delta":{"content":"partial"}}]}\n\n',
                            content_type="text/event-stream")

    app = web.Application()
    app.router.add_post("/v1/chat/completions", incomplete)
    server = TestServer(app)
    await server.start_server()
    try:
        lm = LMClient({**config, "lmstudio_url": str(server.make_url("/v1"))})

        async def progress(text):
            pass

        with pytest.raises(ChatError, match="model_stream_interrupted"):
            await lm.generate("test", [{"role": "user", "content": "Question"}], progress)
        assert lm.inference_uncertain and calls == 1
    finally:
        await server.close()


async def test_definite_preconnect_refusal_is_not_uncertain(config):
    sock = socket.socket()
    sock.bind(("127.0.0.1", 0))
    port = sock.getsockname()[1]
    sock.close()
    lm = LMClient({**config, "lmstudio_url": f"http://127.0.0.1:{port}/v1"})

    async def progress(text):
        raise AssertionError("Refused port cannot produce a model delta")

    with pytest.raises(ChatError, match="lmstudio_unavailable"):
        await lm.generate("fixture", [{"role": "user", "content": "fixture"}], progress)
    assert lm.inference_uncertain is False


@pytest.mark.parametrize("url", ["https://example.org/v1", "http://100.64.0.1:1234/v1",
                                  "http://127.0.0.1:1234/other", "http://user:pass@127.0.0.1:1234/v1"])
def test_model_endpoint_cannot_escape_loopback(url):
    with pytest.raises(ChatError):
        validate_endpoint(url)


@pytest.mark.parametrize("url", ["http://127.0.0.1/", "http://100.64.1.2/", "http://192.168.1.1/",
                                  "http://[::1]/", "file:///private", "https://peer.tail.ts.net/",
                                  "http://localhost/", "https://example.org:1234/", "https://user:pass@example.org/"])
def test_private_urls_rejected_without_request(url):
    with pytest.raises(ChatError):
        public_url(url)


async def test_dns_mixed_public_private_rejected(monkeypatch):
    async def answers(*args, **kwargs):
        return [(socket.AF_INET, socket.SOCK_STREAM, 6, "", ("8.8.8.8", 443)),
                (socket.AF_INET, socket.SOCK_STREAM, 6, "", ("127.0.0.1", 443))]
    monkeypatch.setattr(asyncio.get_running_loop(), "getaddrinfo", answers)
    with pytest.raises(OSError, match="Private"):
        await PublicResolver().resolve("example.org", 443)


class FakeContent:
    def __init__(self, pieces):
        self.pieces = pieces

    async def iter_chunked(self, size):
        for piece in self.pieces:
            yield piece


class FakeResponse:
    def __init__(self, *, status=200, headers=None, pieces=None):
        self.status, self.headers = status, headers or {}
        self.content_type, self.charset = "text/plain", "utf-8"
        self.content = FakeContent(pieces or [])

    async def __aenter__(self):
        return self

    async def __aexit__(self, *args):
        pass


class FakePages:
    def __init__(self, responses):
        self.responses, self.calls = iter(responses), []

    def get(self, url, **kwargs):
        self.calls.append(url)
        return next(self.responses)


async def test_page_fragmentation_redirect_and_compression_bounds():
    page = FakePages([FakeResponse(pieces=[b"first ", b"second ", b"third"])])
    assert await read_page(page, "https://example.org/") == "first second third"
    compressed = FakePages([FakeResponse(headers={"Content-Encoding": "gzip"}, pieces=[b"danger"] )])
    assert await read_page(compressed, "https://example.org/") == ""
    oversized = FakePages([FakeResponse(pieces=[b"x" * 300000, b"y" * 300000])])
    assert await read_page(oversized, "https://example.org/") == ""
    redirect = FakePages([FakeResponse(status=302, headers={"Location": "http://127.0.0.1/private"})])
    with pytest.raises(ChatError):
        await read_page(redirect, "https://example.org/")
    assert len(redirect.calls) == 1
