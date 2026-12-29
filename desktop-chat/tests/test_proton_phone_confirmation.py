"""Independent scope checks; fake mutation results only."""
import asyncio
import json
import os
import re
from pathlib import Path
import pytest
from vox_chat.common import ChatError
from vox_chat.proton_mail import LocalMCP, confirmed_environment, parse, WRITE, ENTRY

@pytest.mark.parametrize('command', [
    '/mail search adventure science', '/mail search_messages adventure science'])
def test_plain_search(command):
    assert parse(command) == ('search_messages', {'text':'adventure science','limit':10})

@pytest.mark.parametrize('command', [
    '/mail please find the email about membership with adventure science center',
    '/mail help find the email about membership with adventure science'])
def test_supplied_natural_read_requests(command):
    action, args = parse(command)
    assert action == 'search_messages' and args['subject'] == 'membership'
    assert args['text'].startswith('adventure science')

@pytest.mark.parametrize('command', ['/mail delete all filters', '/mail enable all', '/mail please delete every filter'])
def test_no_mutation_guessing(command):
    with pytest.raises(ChatError): parse(command)


def test_combined_save_apply_cannot_start_a_second_action():
    with pytest.raises(ChatError, match='mail_separate_apply_required'):
        parse('/mail propose_filter {"name":"fixture","sieve":"fixture","applyToExisting":true}')

@pytest.mark.asyncio
async def test_one_exact_write_per_process():
    client = LocalMCP()
    client.tools, client.confirmed_action, client.write_called = WRITE, 'delete_filter', False
    calls = []
    async def rpc(method, args):
        calls.append(args)
        return {'content':[{'type':'text','text':'fixture only'}]}
    client.rpc = rpc
    with pytest.raises(ChatError): await client.call('set_filter_status', {'id':'fake','enabled':False})
    assert not calls
    assert await client.call('delete_filter', {'id':'fake'}) == 'fixture only'
    with pytest.raises(ChatError): await client.call('delete_filter', {'id':'fake'})
    assert len(calls) == 1

@pytest.mark.asyncio
async def test_no_token_no_write():
    client = LocalMCP()
    client.tools, client.confirmed_action, client.write_called = WRITE, None, False
    with pytest.raises(ChatError): await client.call('delete_filter', {'id':'fake'})

@pytest.mark.asyncio
@pytest.mark.skipif(os.environ.get('VOX_TEST_INSTALLED_PROTON') != '1' or not ENTRY.is_file(),
                    reason='Opt-in read-only installed Proton policy integration')
async def test_installed_policy_and_scoped_environment():
    # This only imports the installed policy evaluator. It cannot mutate mail.
    import shutil
    node = shutil.which('node')
    env = dict(os.environ)
    for name in ('PROTON_MCP_OFF','PROTON_MCP_ASK_FIRST','PROTON_MCP_ACT_ON_ITS_OWN','PROTON_MCP_READ_ONLY'):
        env.pop(name, None)
    scoped = await confirmed_environment(node, env, 'delete_filter')
    assert scoped['PROTON_MCP_ACT_ON_ITS_OWN'] == 'delete_filter'
    assert 'PROTON_MCP_ACT_ON_ITS_OWN' not in env
    for blocked in ({**env,'PROTON_MCP_OFF':'delete_filter'}, {**env,'PROTON_MCP_OFF':'filters'},
                    {**env,'PROTON_MCP_READ_ONLY':'true'}):
        with pytest.raises(ChatError): await confirmed_environment(node, blocked, 'delete_filter')
    with pytest.raises(ChatError): await confirmed_environment(node, env, 'send_email')


@pytest.mark.asyncio
async def test_http_usage_error_is_not_reported_as_connection_failure(tmp_path):
    from test_protocol import client_for, session, wait_status
    from conftest import run_body
    from vox_chat.common import PREFIX
    config = {'schema':1,'local_only':True,'listen':'127.0.0.1','port':8767,
        'token':'fixture-token-'+'x'*48,'allowed_peer_ids':[], 'desktop_peer_id':'',
        'data_dir':str(tmp_path/'data'),'coordination_lock':str(tmp_path/'inference.lock'),
        'lmstudio_url':'http://127.0.0.1:1234/v1','busy_retry_seconds':0.05,
        'proton_mail':{'enabled':True,'allowed_peer_ids':['phone-a']}}
    client, _, _ = await client_for(config)
    try:
        sid = await session(client)
        body = run_body(sid,message='/mail delete all filters')
        await client.post(PREFIX+'/runs',json=body)
        result = await wait_status(client,body['id'],{'completed','failed'})
        assert 'not understood' in result['text'] and 'No mail tool was called' in result['text']
    finally:
        await client.close()
