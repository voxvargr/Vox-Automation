"""Fixture writes only; persistent private review/plan and handoff boundaries."""
import asyncio
import copy
import hashlib
import json
import re
import sqlite3

import pytest
from vox_chat.common import ChatError
from vox_chat.mail_context import MailContext, namespace, structured_proposal
from vox_chat.mail_reviews import DesktopReviews
from vox_chat.proton_mail import ProtonMail, READ
from test_proton_mail import MCP


def call(name, args, cid='step'):
    return {'role': 'assistant', 'content': '', 'tool_calls': [{'id': cid, 'type': 'function',
            'function': {'name': name, 'arguments': json.dumps(args)}}]}


class Completion:
    def __init__(self, *messages):
        self.messages = list(messages)
        self.requests = []
    async def __call__(self, body):
        self.requests.append(copy.deepcopy(body))
        return self.messages.pop(0)


@pytest.fixture
def owner(tmp_path):
    MCP.calls, MCP.version, MCP.fail, MCP.refusal = [], 'current full rule', False, False
    MCP.schemas = {n: {'name': n, 'inputSchema': {'type': 'object'}} for n in READ}
    return ProtonMail(tmp_path, {'proton_mail': {'enabled': True, 'allowed_peer_ids': ['phone-a', 'phone-b']}}, MCP)


@pytest.mark.asyncio
@pytest.mark.parametrize('selected', ['gpt-oss-20b-64k', 'openai-gpt-oss-20b-heretic-uncensored-neo-imatrix', 'qwen3-coder-30b-a3b-instruct-64k'])
async def test_selected_model_uses_same_mail_permissions_and_saved_context(owner, selected):
    model = Completion(call('list_messages', {'limit': 5}), {'role': 'assistant', 'content': 'Read-only findings.'})
    owner.context = MailContext(owner, model)
    result = await owner.execute('phone-a', 'chat', 'selected', '/mail review Read-only.', model=selected)
    assert all(request['model'] == selected for request in model.requests)
    assert MCP.calls == [('list_messages', {'limit': 5})]
    assert selected in result and 'No filter change' in result


@pytest.mark.asyncio
async def test_read_review_saved_and_restart_continuation(owner):
    model = Completion(call('list_messages', {'limit': 100}), {'role': 'assistant', 'content': 'Saved recommendations.'})
    owner.context = MailContext(owner, model)
    result = await owner.execute('phone-a', 'chat', 'run1', '/mail review Read-only review.')
    assert 'Saved recommendations' in result and 'No filter change' in result
    assert MCP.calls == [('list_messages', {'limit': 25})]
    assert all(x['model'] == 'qwen3-4b-instruct-2507' for x in model.requests)
    restarted = Completion({'role': 'assistant', 'content': 'Continued.'})
    owner.context = MailContext(owner, restarted)
    await owner.execute('phone-a', 'chat', 'run2', '/mail ask What did we find?')
    assert 'Saved recommendations' in str(restarted.requests[0])
    assert 'Private inbox headers' in str(restarted.requests[0])
    assert 'saved messages' in await owner.execute('phone-a', 'chat', 'run3', '/mail status')


@pytest.mark.asyncio
async def test_analysis_isolated_by_phone_and_chat(owner):
    owner.context = MailContext(owner, Completion({'role': 'assistant', 'content': 'PrivateA'}))
    await owner.execute('phone-a', 'chat', 'run1', '/mail ask Remember this.')
    assert 'PrivateA' not in str(owner.context.load('phone-b', 'chat'))
    assert 'PrivateA' not in str(owner.context.load('phone-a', 'other'))
    assert namespace('phone-a', 'chat') != namespace('phone-b', 'chat')
    assert 'not enabled' in await owner.execute('foreign', 'chat', 'run', '/mail review')


@pytest.mark.asyncio
async def test_literal_read_is_available_for_followup_without_refetch(owner):
    await owner.execute('phone-a','chat','read','/mail inbox')
    before = len(MCP.calls)
    model = Completion({'role':'assistant','content':'Discussed the saved inbox headers.'})
    owner.context.completion = model
    await owner.execute('phone-a','chat','ask','/mail ask Discuss what you read.')
    assert 'Private inbox headers' in str(model.requests[0])
    assert len(MCP.calls) == before


@pytest.mark.asyncio
async def test_read_only_model_cannot_prepare_or_mutate(owner):
    model = Completion(call('prepare_filter_action', {'action': 'delete_filter', 'arguments': {'id': 'EXACT_abc=='}}),
                       call('send_email', {'to': 'fake@example.invalid'}, 'step2'),
                       {'role': 'assistant', 'content': 'No changes.'})
    owner.context = MailContext(owner, model)
    await owner.execute('phone-a', 'chat', 'run', '/mail review Do not change anything.')
    assert not MCP.calls
    assert 'mail_read_only_mode' in str(model.requests[1])
    assert 'mail_model_tool_denied' in str(model.requests[2])


@pytest.mark.asyncio
async def test_plan_requires_current_reads_and_returns_preview_without_token_to_model(owner):
    prepare = {'action': 'delete_filter', 'arguments': {'id': 'EXACT_abc=='}}
    model = Completion(call('prepare_filter_action', prepare), call('list_filters', {}, 'list'),
        call('get_filters', {'ids': ['EXACT_abc==']}, 'full'), call('prepare_filter_action', prepare, 'preview'))
    owner.context = MailContext(owner, model)
    result = await owner.execute('phone-a', 'chat', 'run1', '/mail plan Delete the requested rule.')
    token = re.search(r'/mail confirm ([a-f0-9]{32})', result)[1]
    assert token not in str(owner.context.load('phone-a', 'chat'))
    assert 'mail_fresh_target_reads_required' in str(model.requests[1])
    assert all(name in READ for name, _ in MCP.calls)
    same = await owner.execute('phone-a', 'chat', 'run1', '/mail plan Delete the requested rule.')
    assert same == result and len(model.requests) == 4
    answer = await owner.execute('phone-a', 'chat', 'confirm', '/mail confirm ' + token)
    assert 'Submitted once' in answer
    assert [n for n, _ in MCP.calls].count('delete_filter') == 1
    await owner.execute('phone-a', 'chat', 'confirm-again', '/mail confirm ' + token)
    assert [n for n, _ in MCP.calls].count('delete_filter') == 1


@pytest.mark.asyncio
async def test_structured_json_plan_uses_same_preview_gates(owner):
    proposal = json.dumps({'action':'set_filter_status','arguments':{'id':'EXACT_abc==','enabled':False}})
    model = Completion(call('list_filters',{}),call('get_filters',{'ids':['EXACT_abc==']},'get'),
        {'role':'assistant','content':'Proposed action:\n```json\n'+proposal+'\n```'})
    owner.context = MailContext(owner,model)
    result = await owner.execute('phone-a','chat','r','/mail plan Disable this rule.')
    assert '/mail confirm ' in result
    assert all(n in READ for n, _ in MCP.calls)


@pytest.mark.asyncio
async def test_json_in_readonly_answer_is_not_a_plan(owner):
    proposal = json.dumps({'action':'delete_filter','arguments':{'id':'EXACT_abc=='}})
    owner.context = MailContext(owner,Completion({'role':'assistant','content':'```json\n'+proposal+'\n```'}))
    result = await owner.execute('phone-a','chat','r','/mail review')
    assert '/mail confirm' not in result and not MCP.calls


@pytest.mark.parametrize('action,args', [
    ('propose_filter', {'name':'Fixture new','sieve':'fixture script'}),
    ('propose_filter', {'name':'Fixture edit','sieve':'fixture script','replaces':'EXACT_abc=='}),
    ('delete_filter', {'id':'EXACT_abc=='}),
    ('set_filter_status', {'id':'EXACT_abc==','enabled':False}),
    ('reorder_filters', {'moves':[{'id':'EXACT_abc==','position':1}]}),
    ('apply_filter', {'id':'EXACT_abc=='})])
@pytest.mark.asyncio
async def test_each_filter_action_prepares_only_one_confirmable_preview(owner,action,args):
    model = Completion(call('list_filters',{}), call('get_filters',{'ids':['EXACT_abc==']},'get'),
        call('prepare_filter_action',{'action':action,'arguments':args},'preview'))
    owner.context = MailContext(owner,model)
    result = await owner.execute('phone-a','chat','plan','/mail plan Prepare one requested change.')
    assert '/mail confirm ' in result and 'no change submitted' in result
    assert all(n in READ for n,_ in MCP.calls)


@pytest.mark.parametrize('text', ['{"action":[],"arguments":{}}',
    '{"action":"confirm","arguments":{"token":"guessed"}}',
    '```json\n{"action":"delete_filter","arguments":{}}\n```\n```json\n{}\n```'])
def test_ambiguous_or_confirmation_json_is_not_a_preview(text):
    assert structured_proposal(text) is None


@pytest.mark.asyncio
async def test_old_context_is_not_fresh_filter_authority(owner):
    owner.context = MailContext(owner, Completion(call('list_filters', {}),
        call('get_filters', {'ids': ['EXACT_abc==']}, 'get'), {'role': 'assistant', 'content': 'Reviewed.'}))
    await owner.execute('phone-a', 'chat', 'review', '/mail review')
    model = Completion(call('prepare_filter_action', {'action': 'apply_filter', 'arguments': {'id': 'EXACT_abc=='}}),
                       {'role': 'assistant', 'content': 'Need current reads.'})
    owner.context.completion = model
    await owner.execute('phone-a', 'chat', 'plan', '/mail plan Apply retroactively.')
    assert 'mail_fresh_target_reads_required' in str(model.requests[1])
    assert all(n in READ for n, _ in MCP.calls)


@pytest.mark.asyncio
async def test_filter_changed_while_model_planned_blocks_preview(owner):
    responses = [call('list_filters', {}), call('get_filters', {'ids':['EXACT_abc==']}, 'get'),
        call('prepare_filter_action', {'action':'delete_filter','arguments':{'id':'EXACT_abc=='}}, 'plan'),
        {'role':'assistant','content':'Current rule changed; need a new read.'}]
    model = Completion(*responses)
    async def completion(body):
        if len(model.requests) == 2:
            MCP.version = 'new desktop version'
        return await model(body)
    owner.context = MailContext(owner, completion)
    result = await owner.execute('phone-a','chat','r','/mail plan Delete rule.')
    assert 'mail_filter_target_stale' in str(model.requests[-1])
    assert '/mail confirm' not in result
    assert all(n in READ for n, _ in MCP.calls)


@pytest.mark.asyncio
async def test_cancellation_saves_reads_and_marks_unknown_inference(owner):
    entered = asyncio.Event()
    async def blocked(payload):
        entered.set()
        await asyncio.Event().wait()
    owner.context = MailContext(owner, blocked)
    task = asyncio.create_task(owner.execute('phone-a', 'chat', 'r', '/mail review'))
    await entered.wait()
    task.cancel()
    with pytest.raises(asyncio.CancelledError): await task
    assert owner.context_uncertain('phone-a', 'r')
    assert not owner.context_uncertain('phone-b', 'r')
    assert 'saved' in await owner.execute('phone-a', 'chat', 'r', '/mail review')
    assert len(owner.context.load('phone-a', 'chat')) == 2


@pytest.mark.asyncio
async def test_completed_read_survives_interruption_of_next_parallel_read(owner):
    entered = asyncio.Event()
    class InterruptedMCP(MCP):
        async def call(self, tool, args):
            if tool == 'get_message':
                entered.set()
                await asyncio.Event().wait()
            return await super().call(tool, args)
    owner.client = InterruptedMCP
    batch = call('list_messages', {})
    batch['tool_calls'].extend(call('get_message', {'messageId':'fixture'}, 'later')['tool_calls'])
    owner.context = MailContext(owner, Completion(batch))
    task = asyncio.create_task(owner.execute('phone-a','chat','r','/mail review'))
    await entered.wait()
    task.cancel()
    with pytest.raises(asyncio.CancelledError): await task
    history = owner.context.load('phone-a','chat')
    assert any(m.get('content') == 'Private inbox headers' for m in history)
    assert history[-1]['role'] == 'tool'
    assert len(history[-2]['tool_calls']) == 1


@pytest.mark.asyncio
async def test_repeated_bad_tool_request_stops(owner):
    bad = call('delete_filter', {'id': 'EXACT_abc=='})
    owner.context = MailContext(owner, Completion(bad, bad))
    with pytest.raises(ChatError, match='mail_repeated_tool_failure'):
        await owner.execute('phone-a', 'chat', 'r', '/mail review')
    assert not MCP.calls


def desktop_db(path, *, running=False, write=False):
    db = sqlite3.connect(path)
    db.executescript('CREATE TABLE sessions(id TEXT,started_at REAL);'
        'CREATE TABLE messages(id INTEGER PRIMARY KEY,session_id TEXT,role TEXT,content TEXT,'
        'tool_calls TEXT,tool_name TEXT,timestamp REAL,finish_reason TEXT);')
    db.execute('INSERT INTO sessions VALUES(?,?)', ('desktop', 1))
    name = 'mcp__proton_mail__delete_filter' if write else 'mcp__proton_mail__get_filters'
    db.executemany('INSERT INTO messages VALUES(?,?,?,?,?,?,?,?)', [
        (1, 'desktop', 'user', 'Read-only review of current filters.', None, None, 1, None),
        (2, 'desktop', 'assistant', '', json.dumps(call(name, {'ids':['EXACT_abc==']})['tool_calls']), None, 2, 'tool_calls'),
        (3, 'desktop', 'tool', 'FULL_HISTORICAL_RULE', None, name, 3, None),
        (4, 'desktop', 'assistant', 'Historical recommendation: consider newsletters label.', None, None, 4, 'stop')])
    if running:
        db.execute('INSERT INTO messages VALUES(?,?,?,?,?,?,?,?)', (5, 'desktop', 'user', 'Review more now.', None, None, 5, None))
    db.commit(); db.close()


def test_running_and_mutating_desktop_turns_not_offered(tmp_path):
    for name, running, write in [('running', True, False), ('write', False, True)]:
        path = tmp_path / name
        desktop_db(path, running=running, write=write)
        assert DesktopReviews(path).completed() == []


def test_completed_review_survives_trailing_runtime_metadata(tmp_path):
    path = tmp_path / 'desktop-meta.sqlite'
    desktop_db(path)
    db = sqlite3.connect(path)
    db.execute('INSERT INTO messages VALUES(?,?,?,?,?,?,?,?)', (5, 'desktop', 'session_meta', '{}', None, None, 5, None))
    db.commit(); db.close()
    assert len(DesktopReviews(path).completed()) == 1


def test_partial_stream_is_not_a_completed_desktop_review(tmp_path):
    path = tmp_path / 'desktop-stream.sqlite'
    desktop_db(path)
    db = sqlite3.connect(path)
    db.execute('UPDATE messages SET finish_reason=NULL WHERE id=4')
    db.commit(); db.close()
    assert DesktopReviews(path).completed() == []


@pytest.mark.asyncio
async def test_desktop_import_is_explicit_scoped_durable_and_source_hash_checked(owner, tmp_path):
    path = tmp_path / 'native.sqlite'
    desktop_db(path)
    desktop = DesktopReviews(path)
    review = desktop.completed()[0]
    model = Completion(call('read_review_evidence', {'review_id':review['id'], 'index':0}),
                       {'role':'assistant','content':'Discussed saved recommendation.'})
    owner.context = MailContext(owner, model, desktop)
    result = await owner.execute('phone-a','chat','list','/mail desktop-reviews')
    assert review['id'] in result
    assert 'Historical recommendation' not in str(owner.context.load('phone-a','chat'))
    result = await owner.execute('phone-a','chat','import','/mail import '+review['id'])
    assert 'Historical recommendation' in result and 'not approval' in result
    await owner.execute('phone-a','chat','ask','/mail ask Discuss it.')
    assert 'FULL_HISTORICAL_RULE' in str(model.requests[1])
    assert 'Historical recommendation' not in str(owner.context.load('phone-b','chat'))
    # Imported evidence never becomes a current tool read for plan authorization.
    model2 = Completion(call('read_review_evidence', {'review_id':review['id'], 'index':0}),
                        {'role':'assistant','content':'Not imported here.'})
    owner.context.completion = model2
    await owner.execute('phone-b','chat','other','/mail ask Read a desktop record.')
    assert 'mail_review_not_imported' in str(model2.requests[1])
    db=sqlite3.connect(path); db.execute("UPDATE messages SET content='CHANGED' WHERE id=3");db.commit();db.close()
    with pytest.raises(ChatError, match='mail_review_evidence_changed'):
        desktop.evidence(review['source'],0)


@pytest.mark.asyncio
async def test_http_cancel_preserves_unknown_inference_authority(config):
    from test_protocol import client_for, session, wait_status
    from conftest import run_body
    from vox_chat.server import ENGINE, STORE
    from vox_chat.common import PREFIX
    config['proton_mail'] = {'enabled':True,'allowed_peer_ids':['phone-a']}
    client, app, _ = await client_for(config)
    entered = asyncio.Event()
    async def pending(body):
        entered.set()
        await asyncio.Event().wait()
    owner = app[ENGINE].mail
    owner.client = MCP
    owner.context = MailContext(owner, pending)
    try:
        sid = await session(client)
        body = run_body(sid,message='/mail ask Review saved notes.')
        await client.post(PREFIX+'/runs',json=body)
        await entered.wait()
        await client.post(PREFIX+'/runs/'+body['id']+'/stop',json={})
        result = await wait_status(client,body['id'],{'interrupted','cancelled'})
        assert result['status']=='interrupted'
        assert result['error']=='mail_inference_outcome_unconfirmed'
        assert app[STORE].db.execute('SELECT count(*) FROM reservations').fetchone()[0]==0
    finally:
        await client.close()
