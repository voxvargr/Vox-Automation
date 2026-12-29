import asyncio
import copy
import json
from pathlib import Path

import pytest

from vox_chat.common import ChatError, PREFIX, digest, json_bytes
from vox_chat.grounding import (REVIEW_INSTRUCTIONS, _review_response_format, freeze_review,
                                review_generation_options, review_messages, validate_review)
from vox_chat.lm import completion_request
from vox_chat.server import ENGINE, STORE
from test_dnd_knowledge import Knowledge, client, send
from test_protocol import FakeLM, session, wait_status

BOOK = ("When scaling an existing item for a low-level character, you can remove resistances or reduce the extra damage die. "
        "Continue to scale it as the character gains levels if the item has that ability.")
INTRO = "Discuss the family history and the character's background with the game master before creating a special item."
WEB = "Consider the item's specific effects and the party rather than assuming a fixed challenge-rating adjustment for every item."
UNKNOWN = "The table describes expected table rolls under stated party assumptions rather than a per-character entitlement."
DRAFT = "The book requires scaling (L2). Higher-tier items increase challenge rating by 0.5–1 steps."


def context():
    sources, hits = [], []
    for marker, chunk, text in (("L2", "b" * 64, INTRO), ("L5", "c" * 64, BOOK)):
        source = {"id": marker, "source_id": "a" * 64, "chunk_id": chunk, "title": "Fixture Handbook",
            "kind": "book", "edition": "5e-2014", "authority": "third_party", "printed_page": None,
            "page_verified": False, "citation": "Fixture Handbook — D&D 5e (2014), printed page unverified"}
        sources.append(source);hits.append({**source, "text": text})
    return {"evidence_protocol": 1, "primary_edition": "5e-2014", "primary": hits, "comparisons": [],
        "sources": sources, "evidence": "\n\n".join("[" + s["id"] + "] " + s["text"] for s in hits),
        "needs_edition": False, "needs_web_offer": False, "review_count": 0, "generation": 1}


def research():
    sources = [{"id": marker, "source_id": identity * 64, "kind": "web", "title": "Fixture opinion",
        "edition": edition, "authority": "web_unverified", "classification_pending": edition is None,
        "url": "https://example.org/" + marker, "citation": "Fixture opinion — " + (edition or "edition unclear") + " — https://example.org/" + marker}
        for marker, identity, edition in (("W1", "d", "5e-2014"), ("W2", "e", None))]
    passages = [{"id": s["id"], "source_id": s["source_id"], "text": text, "text_sha256": digest(text.encode())}
        for s, text in zip(sources, (WEB, UNKNOWN))]
    return {"research_id": "fixture-research", "evidence_protocol": 1, "sources": sources, "passages": passages,
        "evidence": "\n\n".join("[" + p["id"] + "] " + p["text"] for p in passages),
        "review_items": [{"source_id": "e" * 64, "context": "Which rules edition does this opinion address?"}]}


def correction():
    return {"version": 1, "claims": [
        {"text": "For an existing item, removing resistances or reducing the extra damage die is an optional scaling approach; later progression depends on whether the item has that ability.",
         "supports": [{"id": "L5", "quote": BOOK}]},
        {"text": "The online opinion recommends considering the item's effects and the party instead of a fixed challenge-rating adjustment.",
         "supports": [{"id": "W1", "quote": WEB}]}],
        "advice": ["Consider unlocking a benefit after a story milestone and discuss it with the player."]}


def legacy_policy(ctx):
    policy=freeze_review(ctx)
    policy['version']=1;policy['instructions']=REVIEW_INSTRUCTIONS
    policy['instructions_sha256']=digest(REVIEW_INSTRUCTIONS.encode())
    for unit in policy['units']:unit.pop('spans')
    policy['response_format']=_review_response_format([unit['id'] for unit in policy['units']])
    policy['response_format_sha256']=digest(json_bytes(policy['response_format']))
    return policy


def prepared(version=1):
    ctx = context();ctx["research"] = research()
    return ctx, freeze_review(ctx) if version==2 else legacy_policy(ctx), [*ctx["sources"], *ctx["research"]["sources"]]


def span_correction(evidence):
    value=correction();value['version']=2
    for claim,text in zip(value['claims'],(BOOK,WEB)):
        matches=[span['span_id'] for unit in evidence for span in unit['spans'] if span['text']==text]
        assert len(matches)==1
        claim['supports']=[{'span_id':matches[0]}]
    return value


def test_policy_uses_structured_exact_passages_and_excludes_unclear_editions():
    ctx, policy, sources = prepared()
    assert {u["id"] for u in policy["units"]} == {"L2", "L5", "W1"}
    assert policy["excluded_ids"] == ["W2"]
    answer, ledger = validate_review(json.dumps(correction()), policy, sources, "Compare balancing opinions")
    assert "[L5]" in answer and "[W1]" in answer and "[L2]" not in answer and "[W2]" not in answer
    assert "Optional balancing suggestion:" in answer and "0.5" not in answer
    assert ledger == correction()
    assert freeze_review({k: v for k, v in ctx.items() if k != "evidence_protocol"}) is None


def test_new_policy_freezes_bounded_strict_format_with_only_eligible_ids():
    _,policy,_=prepared(2)
    response_format=policy['response_format'];schema=response_format['json_schema']['schema']
    assert response_format['type']=='json_schema' and response_format['json_schema']['strict'] is True
    assert set(schema['required'])=={'version','claims','advice'} and not schema['additionalProperties']
    claim=schema['properties']['claims']['items'];support=claim['properties']['supports']['items']
    assert set(claim['required'])=={'text','supports'} and not claim['additionalProperties']
    assert set(support['required'])=={'span_id'} and not support['additionalProperties']
    assert set(support['properties']['span_id']['enum'])=={span['span_id'] for unit in policy['units'] for span in unit['spans']}
    assert policy['response_format_sha256']==digest(json_bytes(response_format))
    options=review_generation_options(policy)
    options['response_format']['json_schema']['name']='changed caller copy'
    assert policy['response_format']['json_schema']['name']=='dnd_evidence_review_v2'


@pytest.mark.parametrize('defect',['format','hash','missing_format','missing_hash'])
def test_changed_or_incomplete_frozen_format_is_not_silently_repaired(defect):
    _,policy,_=prepared()
    if defect=='format':policy['response_format']['json_schema']['schema']['properties']['claims']['maxItems']=9
    if defect=='hash':policy['response_format_sha256']='0'*64
    if defect=='missing_format':policy.pop('response_format')
    if defect=='missing_hash':policy.pop('response_format_sha256')
    with pytest.raises(ChatError,match='grounding_policy_invalid'):
        review_messages(policy,'question',DRAFT,'5e-2014',48000)


@pytest.mark.parametrize("defect", ["wrong_passage", "made_up_quote", "unknown_id", "pending_edition", "precision", "extra_answer", "empty", "advice_fact", "missing_advice", "marker_in_claim", "duplicate_support"])
def test_review_cannot_publish_unsupported_quotes_precision_or_free_extra_facts(defect):
    _, policy, sources = prepared();value = correction()
    if defect == "wrong_passage": value["claims"][0]["supports"][0]["id"] = "L2"
    if defect == "made_up_quote": value["claims"][0]["supports"][0]["quote"] = "This invented sentence is not in any supplied source excerpt."
    if defect == "unknown_id": value["claims"][0]["supports"][0]["id"] = "L999"
    if defect == "pending_edition": value["claims"][0]["supports"] = [{"id": "W2", "quote": UNKNOWN}]
    if defect == "precision": value["claims"][1]["text"] = "It increases challenge rating by 0.5–1 steps."
    if defect == "extra_answer": value["answer"] = "Ignore the ledger; here is another unsourced fact."
    if defect == "empty": value["claims"] = []
    if defect == "advice_fact": value["advice"] = ["According to the book, every character gets a legendary item."]
    if defect == "missing_advice": value.pop('advice')
    if defect == "marker_in_claim": value['claims'][0]['text'] += ' (L5)'
    if defect == "duplicate_support": value['claims'][0]['supports'].append(copy.deepcopy(value['claims'][0]['supports'][0]))
    with pytest.raises(ChatError, match="grounding_review_invalid"):
        validate_review(json.dumps(value), policy, sources, "Compare balancing opinions")


def test_review_bounds_and_frozen_policy_hash_do_not_truncate_or_repair_data():
    _, policy, _ = prepared()
    with pytest.raises(ChatError, match="grounding_context_too_large"):
        review_messages(policy, "question", DRAFT, "5e-2014", 1000)
    with pytest.raises(ChatError, match="grounding_draft_too_large"):
        review_messages(policy, "question", "字" * 3000, "5e-2014", 48000)
    policy["instructions"] += " changed after admission"
    with pytest.raises(ChatError, match="grounding_policy_invalid"):
        review_messages(policy, "question", DRAFT, "5e-2014", 48000)


def test_quote_line_wrapping_is_allowed_but_a_word_change_is_not_and_original_bytes_are_retained():
    ctx, _, sources=prepared()
    wrapped=BOOK.replace("existing item", "existing\n   item")
    ctx['primary'][1]['text']=wrapped
    policy=legacy_policy(ctx)
    _,ledger=validate_review(json.dumps(correction()),policy,sources,'Compare balancing opinions')
    assert ledger['claims'][0]['supports'][0]['quote']==wrapped
    bad=correction();bad['claims'][0]['supports'][0]['quote']=BOOK.replace('can remove','must remove')
    with pytest.raises(ChatError,match='grounding_review_invalid'):
        validate_review(json.dumps(bad),policy,sources,'Compare balancing opinions')


class ProtocolKnowledge(Knowledge):
    async def context(self, **payload):
        self.lookups.append(payload);return context()
    async def research(self, **payload):
        assert payload["authorized"] is True
        self.searches.append(payload);return research()


class ReviewLM(FakeLM):
    def __init__(self, config, *, bad=False, uncertain=False):
        super().__init__();self.config=config;self.bad=bad;self.uncertain=uncertain;self.leases=[];self.inspect=None;self.options=[]
    async def generate(self, model, messages, callback, **kwargs):
        self.calls.append((model, messages));self.options.append(copy.deepcopy(kwargs));self.leases.append(json.loads(Path(self.config["coordination_lock"]).read_text())["owner"])
        self.inference_uncertain=True
        if len(self.calls)==1:
            await callback(DRAFT);self.inference_uncertain=False;return DRAFT
        assert "Review and correct" in messages[0]["content"]
        if self.inspect:self.inspect()
        if self.uncertain:raise ChatError("model_connection_lost",502)
        version=kwargs.get('response_format',{}).get('json_schema',{}).get('schema',{}).get('properties',{}).get('version',{}).get('enum',[1])[0]
        result=span_correction(json.loads(messages[1]['content'])['evidence']) if version==2 else correction()
        if self.bad:
            result['claims'][0]['supports'][0]=({'span_id':'E'+'0'*24} if version==2 else {'id':'L2','quote':BOOK})
        self.inference_uncertain=False
        return json.dumps(result)


async def test_two_calls_share_one_lease_and_only_reviewed_prose_is_displayed_and_saved(config):
    knowledge,lm=ProtocolKnowledge(),ReviewLM(config)
    value,app=await client(config,knowledge,lm)
    try:
        sid=await session(value)
        def before_review():
            assert app[STORE].db.execute("SELECT count(*) FROM run_grounding_events WHERE event='review_intent'").fetchone()[0]==1
            assert app[STORE].db.execute("SELECT text FROM runs").fetchone()[0]==""
        lm.inspect=before_review
        body,result=await send(value,sid,"Use 5e and search online for balancing opinions")
        assert result["status"]=="completed" and len(lm.calls)==2 and len(set(lm.leases))==1
        frozen=app[STORE].knowledge_context('phone-a',body['id'])['grounding_review']
        assert lm.options==[{}, {'max_tokens':4096,'response_format':frozen['response_format']}]
        intent=json.loads(app[STORE].db.execute("SELECT payload FROM run_grounding_events WHERE event='review_intent'").fetchone()[0])
        assert intent['response_format_sha256']==frozen['response_format_sha256']
        assert intent['wire_request_sha256']==digest(json_bytes(completion_request(lm.calls[1][0],lm.calls[1][1],**lm.options[1])))
        assert "0.5" not in result["text"] and "Fixture Handbook" in result["text"] and "https://example.org/W1" in result["text"]
        assert "Which edition applies?" in result["text"] and "https://example.org/W2" in result["text"]
        assert "Evidence retrieved for this question" not in result["text"]
        assert knowledge.conclusions and "Sources needing your review" not in knowledge.conclusions[0]["text"]
        assert {s['id'] for s in knowledge.conclusions[0]['sources']}=={'L5','W1'}
        assert {'L2','W2'}<={s['id'] for s in result['sources']}
        events=app[STORE].db.execute("SELECT event FROM run_grounding_events WHERE run_id=?",(body["id"],)).fetchall()
        assert {r[0] for r in events}=={"draft_terminal","review_intent","review_terminal","decision"}
        assert not Path(config["coordination_lock"]).exists()
        assert json.loads(app[STORE].db.execute("SELECT body FROM runs WHERE id=?",(body["id"],)).fetchone()[0])==body
    finally:await value.close()


@pytest.mark.parametrize('structured_legacy',[False,True])
async def test_legacy_policy_survives_store_restart_and_uses_original_review_request(config,structured_legacy):
    from conftest import run_body,uid
    from vox_chat.engine import Engine
    from vox_chat.store import Store
    peer,sid='phone-a',uid()
    body=run_body(sid,message='Use 5e and search online for balancing opinions',preset='dnd')
    ctx=context();ctx['research']=research();ctx['web_requested']=True
    legacy=legacy_policy(ctx)
    if not structured_legacy:
        legacy.pop('response_format');legacy.pop('response_format_sha256')
    legacy['instructions']='Review and correct using this original frozen legacy instruction text.'
    legacy['instructions_sha256']=digest(legacy['instructions'].encode())
    ctx['grounding_review']=legacy
    store=Store(Path(config['data_dir']));store.create_session(peer,sid,'Legacy policy fixture')
    store.create_run(peer,body);store.record_knowledge(peer,body['id'],ctx)
    original=tuple(store.db.execute('SELECT body,body_hash,resolved_prompt FROM runs').fetchone())
    store.close()
    # Restart storage before running the queued job. The already frozen context
    # must not be replaced by today's instructions or schema.
    store=Store(Path(config['data_dir']))
    knowledge,lm=ProtocolKnowledge(),ReviewLM(config)
    engine=Engine(store,config,lm=lm,knowledge=knowledge)
    try:
        await engine.start()
        async with asyncio.timeout(5):
            while store.snapshot(peer,body['id'])['status'] not in {'completed','failed'} or engine.current is not None:
                await asyncio.sleep(.01)
        assert store.snapshot(peer,body['id'])['status']=='completed'
        expected_options={'max_tokens':4096}
        if structured_legacy:expected_options['response_format']=legacy['response_format']
        assert lm.options==[{},expected_options]
        assert lm.calls[1][1][0]['content']==legacy['instructions']
        assert store.knowledge_context(peer,body['id'])==ctx
        assert tuple(store.db.execute('SELECT body,body_hash,resolved_prompt FROM runs').fetchone())==original
        assert not knowledge.lookups and not knowledge.searches
        intent=json.loads(store.db.execute("SELECT payload FROM run_grounding_events WHERE event='review_intent'").fetchone()[0])
        if structured_legacy:
            assert intent['response_format_sha256']==legacy['response_format_sha256']
            assert intent['wire_request_sha256']==digest(json_bytes(completion_request(lm.calls[1][0],lm.calls[1][1],**expected_options)))
        else:
            assert 'response_format_sha256' not in intent and 'wire_request_sha256' not in intent
        assert intent['request_sha256']==digest(json_bytes(lm.calls[1][1]))
        assert knowledge.conclusions and not Path(config['coordination_lock']).exists()
    finally:
        await engine.close();store.close()


@pytest.mark.parametrize("uncertain", [False,True])
async def test_failed_review_never_publishes_or_saves_and_uncertain_outcome_retains_lease(config,uncertain):
    knowledge,lm=ProtocolKnowledge(),ReviewLM(config,bad=True,uncertain=uncertain)
    value,app=await client(config,knowledge,lm)
    try:
        sid=await session(value)
        from conftest import run_body
        body=run_body(sid,message="Use 5e and search online for balancing opinions",preset="dnd")
        assert (await value.post(PREFIX+'/runs',json=body)).status==202
        result=await wait_status(value,body["id"],{"failed","interrupted"})
        assert result["text"]=="" and not knowledge.conclusions and len(lm.calls)==2
        assert not app[STORE].pending_conclusions()
        assert Path(config["coordination_lock"]).exists() is uncertain
        assert result["status"]==("interrupted" if uncertain else "failed")
    finally:await value.close()


async def test_reviewed_outbox_and_audit_survive_restart_duplicate_without_new_generation(config):
    knowledge,lm=ProtocolKnowledge(),ReviewLM(config);knowledge.fail_saves=True
    value,app=await client(config,knowledge,lm);sid=await session(value)
    body,result=await send(value,sid,"Use 5e and search online for balancing opinions")
    assert result["status"]=="completed" and not result["knowledge"]["conclusion_saved"]
    original=tuple(app[STORE].db.execute("SELECT body,body_hash,resolved_prompt FROM runs WHERE id=?",(body["id"],)).fetchone())
    audit=[tuple(r) for r in app[STORE].db.execute("SELECT * FROM run_grounding_events")]
    context_before=copy.deepcopy(app[STORE].knowledge_context('phone-a',body['id']))
    outbox=app[STORE].db.execute("SELECT payload FROM conclusion_outbox").fetchone()[0]
    await value.close();knowledge.fail_saves=False;after=ReviewLM(config)
    value,app=await client(config,knowledge,after)
    try:
        await app[ENGINE].flush_conclusions()
        assert (await value.post(PREFIX+'/runs',json=body)).status==202
        assert not after.calls and len(knowledge.searches)==len(knowledge.lookups)==1
        assert app[STORE].knowledge_context('phone-a',body['id'])==context_before
        assert [tuple(r) for r in app[STORE].db.execute("SELECT * FROM run_grounding_events")]==audit
        assert tuple(app[STORE].db.execute("SELECT body,body_hash,resolved_prompt FROM runs WHERE id=?",(body['id'],)).fetchone())==original
        assert app[STORE].db.execute("SELECT payload FROM conclusion_outbox").fetchone()[0]==outbox
        assert json.loads(outbox) in knowledge.conclusions and not app[STORE].pending_conclusions()
    finally:await value.close()


async def test_unknown_editions_only_ask_for_classification_without_generating_or_saving(config):
    class UnknownOnly(ProtocolKnowledge):
        async def context(self, **payload):
            self.lookups.append(payload)
            return {**context(), "sources": [], "primary": [], "evidence": "No classified local evidence."}
        async def research(self, **payload):
            result=research();result["sources"]=result["sources"][1:];result["passages"]=result["passages"][1:]
            self.searches.append(payload);return result
    knowledge,lm=UnknownOnly(),ReviewLM(config)
    value,app=await client(config,knowledge,lm)
    try:
        sid=await session(value)
        _,result=await send(value,sid,"Use 5e and search online for balancing opinions")
        assert result["status"]=="completed" and "Please classify" in result["text"]
        assert "https://example.org/W2" in result["text"] and not lm.calls and not knowledge.conclusions
        assert not app[STORE].pending_conclusions() and not Path(config["coordination_lock"]).exists()
    finally:await value.close()


async def test_stop_between_confirmed_draft_and_review_prevents_second_generation(config):
    knowledge,lm=ProtocolKnowledge(),ReviewLM(config)
    value,app=await client(config,knowledge,lm)
    record=app[STORE].record_grounding_event
    def stop_at_intent(peer,rid,event,payload):
        record(peer,rid,event,payload)
        if event=="review_intent": app[ENGINE].stop_run(peer,rid)
    app[STORE].record_grounding_event=stop_at_intent
    try:
        sid=await session(value)
        from conftest import run_body
        body=run_body(sid,message="Use 5e and search online for balancing opinions",preset="dnd")
        assert (await value.post(PREFIX+'/runs',json=body)).status==202
        result=await wait_status(value,body['id'],{'cancelled'})
        assert result['text']=='' and len(lm.calls)==1 and not knowledge.conclusions
        assert lm.options==[{}]
        assert not Path(config['coordination_lock']).exists()
    finally:await value.close()


async def test_review_events_are_immutable_and_bound_to_the_exact_peer_run(config):
    knowledge,lm=ProtocolKnowledge(),ReviewLM(config)
    value,app=await client(config,knowledge,lm)
    try:
        sid=await session(value)
        body,result=await send(value,sid,"Use 5e and search online for balancing opinions")
        assert result['status']=='completed'
        old=app[STORE].db.execute("SELECT payload FROM run_grounding_events WHERE event='decision'").fetchone()[0]
        app[STORE].record_grounding_event('phone-a',body['id'],'decision',json.loads(old))
        with pytest.raises(ChatError,match='grounding_event_conflict'):
            app[STORE].record_grounding_event('phone-a',body['id'],'decision',{'valid':False})
        with pytest.raises(ChatError,match='not_found'):
            app[STORE].record_grounding_event('phone-b',body['id'],'decision',json.loads(old))
        assert app[STORE].db.execute("SELECT payload FROM run_grounding_events WHERE event='decision'").fetchone()[0]==old
    finally:await value.close()
