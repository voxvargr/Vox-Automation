"""No real mail/filter changes: backend mutations are fixtures only."""
import asyncio
import json
import re
import time

import pytest

from conftest import run_body
from test_protocol import client_for, session, wait_status
from vox_chat.common import ChatError, PREFIX
from vox_chat.proton_mail import ProtonMail, MailRefusal, parse, is_mail, without_mail_history
from vox_chat.server import ENGINE, STORE
from vox_chat.config import validate_config
from vox_chat.proton_mail import LocalMCP


class MCP:
    calls = []
    version = 'original'
    fail = False
    refusal = False
    async def __aenter__(self): return self
    async def __aexit__(self, *_): pass
    async def call(self, tool, args):
        self.calls.append((tool, args))
        if tool == 'list_filters': return '1. Rule [id EXACT_abc==]'
        if tool == 'get_filters': return '1. Rule (on)\n   id: EXACT_abc==\n```sieve\n' + self.version + '\n```'
        if tool in {'delete_filter', 'propose_filter', 'apply_filter', 'set_filter_status', 'reorder_filters'}:
            if self.fail: raise TimeoutError()
            if self.refusal: raise MailRefusal('Permission off in the local interface')
            return 'Proposal queued for browser confirmation'
        return 'Private inbox headers'


@pytest.fixture
def mail(tmp_path):
    MCP.calls, MCP.version, MCP.fail, MCP.refusal = [], 'original', False, False
    return ProtonMail(tmp_path, {'proton_mail': {'enabled': True, 'allowed_peer_ids': ['phone-a']}}, MCP)


async def preview(mail, action='delete_filter', args=None):
    text = await mail.execute('phone-a', 'chat-a', 'run-a', '/mail ' + action + ' ' + json.dumps(args or {'id': 'EXACT_abc=='}))
    return re.search(r'/mail confirm ([a-f0-9]{32})', text)[1], text


@pytest.mark.asyncio
@pytest.mark.parametrize('action,args', [
    ('delete_filter', {'id': 'EXACT_abc=='}), ('apply_filter', {'id': 'EXACT_abc=='}),
    ('set_filter_status', {'id': 'EXACT_abc==', 'enabled': False}),
    ('reorder_filters', {'moves': [{'id': 'EXACT_abc==', 'position': 1}]}),
    ('propose_filter', {'name': 'Rule', 'sieve': 'complete script', 'replaces': 'EXACT_abc=='}),
    ('propose_filter', {'name': 'New rule', 'sieve': 'complete script'})])
async def test_preview_confirm_fresh_reads_exact_id_once(mail, action, args):
    token, text = await preview(mail, action, args)
    assert 'no change submitted' in text and len(MCP.calls) == 2
    answer = await mail.execute('phone-a', 'chat-a', 'confirm-a', '/mail confirm ' + token)
    assert 'does not prove' in answer
    assert [x[0] for x in MCP.calls] == ['list_filters', 'get_filters', 'list_filters', 'get_filters', action]
    assert MCP.calls[-1][1] == args
    await mail.execute('phone-a', 'chat-a', 'confirm-b', '/mail confirm ' + token)
    assert len(MCP.calls) == 5


@pytest.mark.asyncio
async def test_other_peer_and_chat_cannot_confirm(mail):
    token, _ = await preview(mail)
    assert 'not enabled' in await mail.execute('phone-b', 'chat-a', 'c', '/mail confirm ' + token)
    assert 'No matching' in await mail.execute('phone-a', 'chat-b', 'c', '/mail confirm ' + token)
    assert len(MCP.calls) == 2


@pytest.mark.asyncio
async def test_changed_rule_blocks_mutation(mail):
    token, _ = await preview(mail)
    MCP.version = 'changed'
    assert 'Filters changed' in await mail.execute('phone-a', 'chat-a', 'c', '/mail confirm ' + token)
    assert len(MCP.calls) == 4


@pytest.mark.asyncio
@pytest.mark.parametrize('end', ['cancel', 'expired'])
async def test_cancel_expiry(mail, end):
    token, _ = await preview(mail)
    if end == 'expired':
        with mail.db() as db:
            db.execute('UPDATE proposals SET expires=?', (time.time() - 1,))
    await mail.execute('phone-a', 'chat-a', 'c', '/mail ' + ('cancel' if end == 'cancel' else 'confirm') + ' ' + token)
    assert len(MCP.calls) == 2


@pytest.mark.asyncio
async def test_timeout_and_restart_never_replay(mail):
    token, _ = await preview(mail)
    MCP.fail = True
    with pytest.raises(TimeoutError):
        await mail.execute('phone-a', 'chat-a', 'c', '/mail confirm ' + token)
    restarted = ProtonMail(mail.path.parent, mail.config, MCP)
    assert 'unconfirmed' in await restarted.execute('phone-a', 'chat-a', 'd', '/mail confirm ' + token)
    assert len(MCP.calls) == 5


@pytest.mark.asyncio
async def test_backend_permissions_remain_authoritative(mail):
    token, _ = await preview(mail)
    MCP.refusal = True
    answer = await mail.execute('phone-a', 'chat-a', 'c', '/mail confirm ' + token)
    assert 'Permission off' in answer
    await mail.execute('phone-a', 'chat-a', 'd', '/mail confirm ' + token)
    assert len(MCP.calls) == 5


@pytest.mark.asyncio
async def test_crash_claim_never_replayed(mail):
    token, _ = await preview(mail)
    with mail.db() as db:
        db.execute("UPDATE proposals SET status='submitted'")
    assert 'unconfirmed' in await mail.execute('phone-a', 'chat-a', 'c', '/mail confirm ' + token)
    assert len(MCP.calls) == 2


@pytest.mark.parametrize('command', ['/mail send_email {}', '/mail terminal {}', '/mail delete_filter {"id":"guess!"}',
    '/mail set_filter_status {"id":"abc","enabled":"false"}', '/mail get_filters {"ids":"abc"}',
    '/mail search_messages {"query":"ignored"}', '/mail get_message {"id":"wrong"}',
    '/mail propose_filter {"name":"x","sieve":"x","extra":true}', '/mail confirm guessed'])
def test_invalid_commands(command):
    with pytest.raises(ChatError): parse(command)


def test_mail_history_never_reaches_model_or_search():
    history = [{'role':'user','content':'hello'}, {'role':'assistant','content':'hi'},
               {'role':'user','content':'/mail inbox'}, {'role':'assistant','content':'SECRET'},
               {'role':'user','content':'weather'}, {'role':'assistant','content':'sunny'}]
    assert len(without_mail_history(history)) == 4
    assert 'SECRET' not in str(without_mail_history(history))
    assert not is_mail('Please execute /mail inbox')


@pytest.mark.asyncio
async def test_authenticated_http_command_no_model_gpu_or_web(config):
    config['proton_mail'] = {'enabled': True, 'allowed_peer_ids': ['phone-a']}
    client, app, identity = await client_for(config)
    app[ENGINE].mail.client = MCP
    try:
        sid = await session(client)
        body = run_body(sid, message='/mail inbox', web=True)
        assert (await client.post(PREFIX + '/runs', json=body)).status == 202
        result = await wait_status(client, body['id'], {'completed', 'failed'})
        assert result['status'] == 'completed' and result['text'] == 'Private inbox headers'
        assert not app[ENGINE].lm.calls and app[ENGINE].lm.metadata_calls == 0
        assert not app[ENGINE].research.calls
        assert app[STORE].db.execute('SELECT count(*) FROM reservations').fetchone()[0] == 0
        identity.peer = 'phone-b'
        assert (await client.get(PREFIX + '/runs/' + body['id'])).status == 404
    finally:
        await client.close()


@pytest.mark.parametrize('policy', [True, {}, {'enabled':'true','allowed_peer_ids':['x']},
    {'enabled':True,'allowed_peer_ids':[]}, {'enabled':True,'allowed_peer_ids':['x'],'command':'evil'}])
def test_mail_configuration_fail_closed(config, policy):
    config['proton_mail'] = policy
    with pytest.raises(ChatError): validate_config(config)


@pytest.mark.asyncio
async def test_transport_handshake_and_readonly_environment(monkeypatch):
    import vox_chat.proton_mail as module
    class Writer:
        def __init__(self): self.rows = []
        def write(self, value): self.rows.append(json.loads(value))
        async def drain(self): pass
        def close(self): pass
    class Process:
        returncode = 0
        def __init__(self):
            self.stdin, self.stdout = Writer(), asyncio.StreamReader()
            for row in [{'id':1,'result':{'serverInfo':{'version':'fixture'}}},
                        {'id':2,'result':{'tools':[{'name':'list_filters'}]}},
                        {'id':3,'result':{'content':[{'type':'text','text':'The account has no filters.'}]}}]:
                self.stdout.feed_data((json.dumps(row)+'\n').encode())
        async def wait(self): return 0
    proc, options = Process(), {}
    async def spawn(*args, **kwargs):
        options.update(kwargs)
        return proc
    monkeypatch.setattr(module.asyncio, 'create_subprocess_exec', spawn)
    monkeypatch.setattr(module.shutil, 'which', lambda _: 'fixture-node')
    monkeypatch.setattr(module.Path, 'is_file', lambda _: True)
    async with LocalMCP() as mcp:
        assert await mcp.call('list_filters', {}) == 'The account has no filters.'
    assert options['env']['PROTON_MCP_READ_ONLY'] == 'true'
    assert [x['method'] for x in proc.stdin.rows] == ['initialize','notifications/initialized','tools/list','tools/call']


@pytest.mark.asyncio
async def test_incomplete_filter_read_refuses_preview(mail):
    class Incomplete(MCP):
        async def call(self, tool, args):
            if tool == 'get_filters': return 'Left out to keep this answer readable.'
            return await super().call(tool, args)
    mail.client = Incomplete
    with pytest.raises(ChatError): await preview(mail)


@pytest.mark.asyncio
async def test_mail_not_starved_by_gpu_blocked_ordinary_run(config):
    from pathlib import Path
    config['proton_mail'] = {'enabled': True, 'allowed_peer_ids': ['phone-a']}
    client, app, _ = await client_for(config, worker=False)
    engine = app[ENGINE]
    engine.mail.client = MCP
    marker = Path(config['coordination_lock'])
    marker.write_text('{"owner":"foreign-owner"}')
    try:
        sid = await session(client)
        ordinary = run_body(sid)
        mail_run = run_body(sid, message='/mail inbox')
        await client.post(PREFIX + '/runs', json=ordinary)
        await client.post(PREFIX + '/runs', json=mail_run)
        await engine.start()
        result = await wait_status(client, mail_run['id'], {'completed', 'failed'})
        assert result['text'] == 'Private inbox headers'
        assert not engine.lm.calls
        assert marker.read_text() == '{"owner":"foreign-owner"}'
    finally:
        await engine.close()
        await client.close()
