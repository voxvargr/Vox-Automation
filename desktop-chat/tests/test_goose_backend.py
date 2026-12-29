import asyncio
import json
import sys

import pytest

from vox_chat.common import ChatError
from vox_chat.config import validate_config
from vox_chat.goose_backend import GooseClient


def client(config):
    return GooseClient({**config, "goose_executable": sys.executable})


def wire(text):
    return json.dumps({"type": "message", "message": {"role": "assistant",
                       "content": [{"type": "text", "text": text}]}})


async def substitute(monkeypatch, source):
    spawn = asyncio.create_subprocess_exec
    calls = []
    async def launch(*args, **kwargs):
        calls.append((args, kwargs))
        return await spawn(sys.executable, "-c", source, **kwargs)
    monkeypatch.setattr(asyncio, "create_subprocess_exec", launch)
    return calls


async def test_stream_filters_thinking_and_keeps_phone_content_on_stdin(config, monkeypatch):
    events = ["Goose banner", json.dumps({"type": "message", "message": {"role": "assistant",
              "content": [{"type": "thinking", "thinking": "private reasoning"}]}}),
              wire("Hello "), wire("world"), '{"type":"complete"}']
    calls = await substitute(monkeypatch, "import sys; assert 'SECRET_USER_TEXT' in sys.stdin.read(); "
                             + "print(" + repr("\n".join(events)) + ")")
    lm = client(config)
    parts = []
    async def progress(text): parts.append(text)
    result = await lm.generate("chosen-model", [{"role": "system", "content": "Be accurate"},
                               {"role": "user", "content": "SECRET_USER_TEXT"}], progress)
    assert result == "Hello world"
    assert parts == ["Hello ", "Hello world"]
    args, options = calls[0]
    assert "SECRET_USER_TEXT" not in str(args)
    assert "--no-profile" in args and "--no-session" in args and "--quiet" in args
    assert args[args.index("--model") + 1] == "chosen-model"
    assert options["env"]["LMSTUDIO_HOST"] == "http://127.0.0.1:1234"
    assert options["env"]["GOOSE_MAX_TOKENS"] == "8192"
    assert lm.inference_uncertain is False


@pytest.mark.parametrize("output", [wire("partial"), '{bad json', '{"type":"error"}',
                                     '[]'])
async def test_missing_terminal_or_malformed_stream_stays_uncertain(config, monkeypatch, output):
    await substitute(monkeypatch, "import sys; sys.stdin.read(); print(" + repr(output) + ")")
    lm = client(config)
    async def progress(text): pass
    with pytest.raises(ChatError):
        await lm.generate("chosen-model", [{"role": "user", "content": "test"}], progress)
    assert lm.inference_uncertain is True


async def test_completed_reasoning_only_response_does_not_retain_a_gpu_reservation(config, monkeypatch):
    await substitute(monkeypatch, 'import sys; sys.stdin.read(); print(\'{"type":"complete"}\')')
    lm=client(config)
    async def progress(text):pass
    with pytest.raises(ChatError,match='goose_empty_response'):
        await lm.generate('chosen-model',[{'role':'user','content':'test'}],progress)
    assert lm.inference_uncertain is False


async def test_cancel_kills_cli_but_does_not_claim_gpu_idle(config, monkeypatch):
    await substitute(monkeypatch, "import sys,time; sys.stdin.read(); time.sleep(60)")
    lm = client(config)
    async def progress(text): pass
    task = asyncio.create_task(lm.generate("chosen-model", [{"role": "user", "content": "test"}], progress))
    for _ in range(100):
        if lm.inference_uncertain: break
        await asyncio.sleep(.01)
    task.cancel()
    with pytest.raises(asyncio.CancelledError): await task
    assert lm.inference_uncertain is True


async def test_images_and_strict_json_keep_native_lmstudio(config, monkeypatch):
    from vox_chat.lm import LMClient
    seen = []
    async def native(self, *args, **kwargs):
        seen.append(kwargs)
        return "native"
    monkeypatch.setattr(LMClient, "generate", native)
    lm = client(config)
    assert await lm.generate("vision", [{"content": []}], None) == "native"
    assert await lm.generate("text", [{"content": "review"}], None, response_format={"type": "json_object"}) == "native"
    assert len(seen) == 2


def test_config_rejects_proxy_and_missing_binary(config):
    value = {**config, "text_backend": "goose", "goose_executable": sys.executable}
    assert validate_config(value)["text_backend"] == "goose"
    for update in [{"goose_executable": "missing.exe"}, {"inference_coordination": "request-proxy"},
                   {"lmstudio_url": "http://127.0.0.1:1235/foreground/v1"}]:
        with pytest.raises(ChatError): validate_config({**value, **update})


async def test_explicit_legacy_alias_preserves_request_id_and_uses_native_model(config, monkeypatch):
    from vox_chat.lm import LMClient
    async def models(self):
        self.capabilities["gpt-oss-20b"] = {"context_tokens": 65536}
        return [{"id": "gpt-oss-20b", "context_tokens": 65536}]
    monkeypatch.setattr(LMClient, "models", models)
    lm = GooseClient({**config, "goose_executable": sys.executable,
                      "goose_model_aliases": {"gpt-oss-20b-64k": "gpt-oss-20b"}})
    assert (await lm.models())[-1]["id"] == "gpt-oss-20b-64k"
    assert lm.context_tokens("gpt-oss-20b-64k") == 65536
    assert lm.resolve_model("gpt-oss-20b-64k") == "gpt-oss-20b"
    calls = await substitute(monkeypatch, 'import sys; sys.stdin.read(); print(' +
                             repr(wire("alias accepted") + '\n{"type":"complete"}') + ')')
    async def progress(text): pass
    assert await lm.generate("gpt-oss-20b-64k", [{"role": "user", "content": "test"}], progress) == "alias accepted"
    args = calls[0][0]
    assert args[args.index("--model") + 1] == "gpt-oss-20b"


async def test_knowledge_mode_is_owned_by_desktop_configuration(config, monkeypatch):
    from vox_chat.knowledge import KnowledgeClient
    calls = []
    async def request(self, route, payload):
        calls.append(payload)
        return {"primary_edition": "5e-2014", "sources": [], "evidence": "", "needs_edition": False}
    monkeypatch.setattr(KnowledgeClient, "request", request)
    await KnowledgeClient({**config, "knowledge_search_mode": "standard"}).context(query="concentration", mode="deep")
    assert calls[-1]["mode"] == "standard"
    await KnowledgeClient(config).context(query="concentration")
    assert "mode" not in calls[-1]
    with pytest.raises(ChatError): validate_config({**config, "knowledge_search_mode": "invented"})


async def test_empty_natural_question_retries_verbatim_subject_without_changing_edition_or_budget(config, monkeypatch):
    from vox_chat.knowledge import KnowledgeClient
    calls = []
    async def request(self, route, payload):
        calls.append(dict(payload))
        return {"primary_edition": "5e-2014", "sources": [{"id": "L1"}] if payload["query"] == "Wild Shape" else [],
                "evidence": "source passage", "needs_edition": False}
    monkeypatch.setattr(KnowledgeClient, "request", request)
    query = "For D&D 5e 2014, can a druid maintain concentration while using Wild Shape?"
    result = await KnowledgeClient({**config, "knowledge_search_mode": "standard"}).context(
        query=query, session_id="owned-session", previous_edition=None, web_requested=False, evidence_budget=5000)
    assert len(calls) == 2
    assert calls[1] == {**calls[0], "query": "Wild Shape", "previous_edition": "5e-2014"}
    assert result["original_query"] == query and result["retrieval_query"] == "Wild Shape"


async def test_subject_retry_cannot_switch_edition(config, monkeypatch):
    from vox_chat.knowledge import KnowledgeClient
    calls = []
    async def request(self, route, payload):
        calls.append(payload)
        return {"primary_edition": "5e-2014" if len(calls) == 1 else "3.5e",
                "sources": [] if len(calls) == 1 else [{"id": "L1"}], "evidence": "", "needs_edition": False}
    monkeypatch.setattr(KnowledgeClient, "request", request)
    result = await KnowledgeClient({**config, "knowledge_search_mode": "standard"}).context(query="Can a druid use Wild Shape in 5e?")
    assert len(calls) == 2
    assert result["primary_edition"] == "5e-2014" and result["sources"] == []


async def test_goose_dnd_withholds_uncited_prose_instead_of_appending_a_book_list(config):
    from test_dnd_knowledge import Knowledge, client, send
    from test_protocol import FakeLM, session
    class UncitedLM(FakeLM):
        async def generate(self, model, messages, callback, **kwargs):
            return "An unsupported interpretation without individual supporting passages."
    knowledge = Knowledge()
    value, app = await client({**config, "text_backend": "goose", "goose_executable": sys.executable},
                              knowledge, UncitedLM())
    try:
        sid = await session(value)
        body, result = await send(value, sid, "Use 5e for Azure Lantern.")
        assert result["status"] == "failed" and result["error"] == "citation_validation_failed"
        assert result["text"].startswith("D&D answer withheld:")
        assert "unsupported interpretation" not in result["text"]
        assert knowledge.conclusions == []
    finally:
        await value.close()


async def test_local_book_answers_can_use_existing_span_review_without_saving_conclusions(config):
    from test_dnd_knowledge import Knowledge, client, send
    from test_dnd_grounded_review import context
    from test_protocol import FakeLM, session
    class LocalKnowledge(Knowledge):
        async def context(self, **payload):
            return context()
    class Reviewer(FakeLM):
        async def generate(self, model, messages, callback, **kwargs):
            self.calls.append((messages, kwargs))
            if len(self.calls) == 1:
                return "A deliberately unsupported draft."
            evidence = json.loads(messages[1]['content'])['evidence']
            span = next(span for unit in evidence for span in unit['spans'] if 'remove resistances' in span['text'])
            return json.dumps({'version':2,'claims':[{'text':'For an existing item, removing resistances is an optional scaling approach.',
                              'supports':[{'span_id':span['span_id']}]}],'advice':[]})
    lm, knowledge = Reviewer(), LocalKnowledge()
    value, app = await client({**config, 'dnd_grounding_review':True}, knowledge, lm)
    try:
        sid = await session(value)
        body, result = await send(value, sid, 'Use 5e. How can an existing item be scaled?')
        assert result['status'] == 'completed' and len(lm.calls) == 2
        assert 'unsupported draft' not in result['text']
        assert 'Fixture Handbook' in result['text'] and 'optional scaling' in result['text']
        assert lm.calls[1][1]['response_format']['type'] == 'json_schema'
        assert lm.calls[1][1]['max_tokens'] == 8192
        assert knowledge.conclusions == []
    finally:
        await value.close()


def test_installed_persona_sources_fit_the_existing_phone_prompt_contract():
    from pathlib import Path
    from vox_chat.common import validate_system_prompt
    root=Path(__file__).resolve().parents[1]/'personas'
    for name in ('general.md','dnd.md'):
        value=(root/name).read_text(encoding='utf-8')
        assert value.strip() and validate_system_prompt(value)==value
