"""Explicit, peer-scoped Proton commands. Model/source text never calls tools.

Uses the installed local MCP; retains its account, Sieve and extension permissions.
SPDX-License-Identifier: GPL-3.0-or-later.
"""
from __future__ import annotations

import asyncio
import hashlib
import json
import os
import re
import secrets
import shutil
import sqlite3
import time
from contextlib import closing
from pathlib import Path

from .common import ChatError

ENTRY = Path('C:/Users/Vox/AppData/Local/ProtonMCP/node_modules/@rndmjoker/proton-mcp/dist/server.js')
READ = {'list_folders', 'list_messages', 'search_messages', 'get_message', 'list_filters', 'get_filters'}
WRITE = {'propose_filter', 'delete_filter', 'set_filter_status', 'reorder_filters', 'apply_filter'}
ID = re.compile(r'[A-Za-z0-9_=-]{1,256}\Z')
HELP = '''Proton Mail on this PC (General chat only):
/mail inbox
/mail folders
/mail filters
/mail review Review up to500 inbox headers and suggest sorting improvements; read-only.
/mail ask Continue discussing the saved review.
/mail plan Prepare ONE filter change for my review.
/mail desktop-reviews
/mail import REVIEW_ID
/mail status
/mail search adventure science
/mail please find the email about membership with adventure science center
/mail get_filters {"ids":["EXACT_ID"]}
/mail search_messages {"text":"YOUR_SEARCH","limit":10}
/mail get_message {"messageId":"EXACT_MESSAGE_ID"}
/mail propose_filter {"name":"NAME","sieve":"COMPLETE_SCRIPT","replaces":"EXACT_ID"}
Omit replaces to create. Read the full current rule before editing; replacement overwrites it.
/mail delete_filter {"id":"EXACT_ID"}
/mail set_filter_status {"id":"EXACT_ID","enabled":false}
/mail reorder_filters {"moves":[{"id":"EXACT_ID","position":1}]}
/mail apply_filter {"id":"EXACT_ID"}
Changes first show a preview. Send /mail confirm TOKEN in the same chat within 15 minutes, or /mail cancel TOKEN.
After valid phone confirmation, only that exact action may run without a second PC prompt if the extension permits it.
Direct desktop Hermes permissions stay unchanged. A queued proposal is not proof of a saved rule.
Use /mail filters afterward to check the outcome. No send, terminal or permission-changing tools are exposed.'''


def is_mail(message: str) -> bool:
    return message.strip().split(maxsplit=1)[0:1] == ['/mail']


def without_mail_history(history):
    """Keep private command output out of later model/search context, including tokens."""
    result, mail_turn = [], False
    for row in history:
        if row['role'] == 'user':
            mail_turn = is_mail(row['content'])
        if not mail_turn:
            result.append(row)
    return result


def filter_versions(text):
    """Canonical complete current rules; excludes variable permission prose."""
    blocks = re.findall(r'(?ms)^(\d+\. [^\n]+)\n   id: ([A-Za-z0-9_=-]{1,256})\n.*?^(`{3,})sieve\n(.*?)^\3', text)
    return {b[1]: hashlib.sha256(json.dumps([b[0], b[1], b[3]]).encode()).hexdigest() for b in blocks}


def parse(message: str):
    parts = message.strip().split(maxsplit=2)
    action = parts[1] if len(parts) > 1 else 'help'
    raw = parts[2] if len(parts) > 2 else ''
    if action in {'ask', 'review', 'plan'}:
        return action, raw
    if action in {'desktop-reviews', 'status'} and not raw:
        return action, ''
    if action == 'import':
        if not re.fullmatch(r'[a-f0-9]{16}', raw):
            raise ChatError('mail_arguments_invalid')
        return action, raw
    if action in {'confirm', 'cancel'}:
        if not re.fullmatch(r'[a-f0-9]{32}', raw):
            raise ChatError('mail_confirmation_invalid')
        return action, raw
    if action in {'search', 'search_messages'} and raw and not raw.lstrip().startswith(('{', '[')):
        return 'search_messages', {'text': raw, 'limit': 10}
    tail = ' '.join(parts[1:])
    finding = re.fullmatch(r'(?i)(?:please\s+)?(?:help\s+)?find\s+(?:the\s+)?(?:emails?|messages?)\s+(?:about\s+)?(.+)', tail)
    if finding:
        query = finding[1].strip()
        membership = re.fullmatch(r'(?i)membership\s+with\s+(.+)', query)
        return 'search_messages', ({'subject': 'membership', 'text': membership[1], 'limit': 10}
                                   if membership else {'text': query, 'limit': 10})
    aliases = {'inbox': ('list_messages', {'mailbox': 'INBOX', 'limit': 10, 'offset': 0, 'unreadOnly': False}),
               'filters': ('list_filters', {}), 'folders': ('list_folders', {})}
    if action in aliases and not raw:
        return aliases[action]
    if action == 'help' and not raw:
        return action, {}
    if action not in READ | WRITE:
        raise ChatError('mail_command_invalid')
    try:
        args = json.loads(raw or '{}')
        if not isinstance(args, dict):
            raise ValueError()
        if action in READ:
            allowed = {'list_folders': set(), 'list_filters': set(), 'get_filters': {'ids'},
                       'list_messages': {'mailbox', 'limit', 'offset', 'unreadOnly'},
                       'search_messages': {'mailbox', 'text', 'subject', 'from', 'to', 'since', 'before',
                                           'unreadOnly', 'starredOnly', 'largerThan', 'limit', 'offset'},
                       'get_message': {'messageId', 'mailbox', 'maxChars', 'textOffset'}}[action]
            if not args.keys() <= allowed:
                raise ValueError()
            if action == 'get_message' and not isinstance(args.get('messageId'), str):
                raise ValueError()
            if action == 'get_filters' and (not isinstance(args.get('ids'), list) or not 1 <= len(args['ids']) <= 20
                    or any(not isinstance(i, str) or not ID.fullmatch(i) for i in args['ids'])):
                raise ValueError()
        if action in WRITE:
            keys = {'propose_filter': ({'name', 'sieve'}, {'name', 'sieve', 'replaces', 'applyToExisting'}),
                    'delete_filter': ({'id'}, {'id'}), 'apply_filter': ({'id'}, {'id'}),
                    'set_filter_status': ({'id', 'enabled'}, {'id', 'enabled'}),
                    'reorder_filters': ({'moves'}, {'moves'})}[action]
            if not keys[0] <= args.keys() or not args.keys() <= keys[1]:
                raise ValueError()
            for key in ('id', 'replaces'):
                if key in args and (not isinstance(args[key], str) or not ID.fullmatch(args[key])):
                    raise ValueError()
            if action == 'propose_filter':
                if any(not isinstance(args[k], str) or not args[k].strip() for k in ('name', 'sieve')):
                    raise ValueError()
                if 'applyToExisting' in args and type(args['applyToExisting']) is not bool:
                    raise ValueError()
                if args.get('applyToExisting') is True:
                    # Installed MCP otherwise starts a second apply workflow
                    # inside propose_filter. Keep each phone approval one action.
                    raise ChatError('mail_separate_apply_required')
            if action == 'set_filter_status' and type(args['enabled']) is not bool:
                raise ValueError()
            if action == 'reorder_filters':
                if not isinstance(args['moves'], list) or not 1 <= len(args['moves']) <= 20:
                    raise ValueError()
                for move in args['moves']:
                    if (not isinstance(move, dict) or set(move) != {'id', 'position'}
                            or not isinstance(move['id'], str) or not ID.fullmatch(move['id'])
                            or type(move['position']) is not int or move['position'] < 1):
                        raise ValueError()
        return action, args
    except (ValueError, TypeError):
        raise ChatError('mail_arguments_invalid') from None


async def confirmed_environment(node, env, action):
    """Check normal effective permissions BEFORE adding a one-action override.

    Installed Permissions performs the exact environment/group/settings translation.
    Refusing an existing off/readonly policy cannot be bypassed by the phone token.
    This helper only inspects policy, never opens an account or mutates mail.
    """
    if action not in WRITE or env.get('PROTON_MCP_READ_ONLY') == 'true':
        raise ChatError('mail_permission_denied')
    code = ("import {Permissions} from " + json.dumps((ENTRY.parent/'permissions.js').as_uri()) + ";"
            "import {loadSettings} from " + json.dumps((ENTRY.parent/'settings.js').as_uri()) + ";"
            "const s=await loadSettings();const p=new Permissions({settings:()=>s,readOnly:false});"
            "console.log(JSON.stringify({level:p.level(process.argv[1])}));")
    process = await asyncio.create_subprocess_exec(node, '--input-type=module', '-e', code, action,
        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL, env=env,
        creationflags=getattr(__import__('subprocess'), 'CREATE_NO_WINDOW', 0))
    try:
        stdout, _ = await asyncio.wait_for(process.communicate(), 10)
        if process.returncode or len(stdout) > 1024 or json.loads(stdout).get('level') not in {'ask', 'act'}:
            raise ChatError('mail_permission_denied')
    except BaseException:
        if process.returncode is None:
            process.kill()
            await process.wait()
        raise
    scoped = dict(env)
    # Remove any broader inherited act grant; authorize exactly the confirmed tool.
    scoped['PROTON_MCP_ACT_ON_ITS_OWN'] = action
    # The phone provided the explicit confirmation for this tool. Keep other
    # tool/group restrictions and all off settings; group ask + tool act is valid.
    if 'PROTON_MCP_ASK_FIRST' in scoped:
        scoped['PROTON_MCP_ASK_FIRST'] = ','.join(
            x for x in re.split(r'[\s,]+', scoped['PROTON_MCP_ASK_FIRST']) if x and x != action)
    return scoped


class LocalMCP:
    """One short-lived stdio client, with bounded output and no elicitation approval."""
    async def __aenter__(self):
        node = shutil.which('node')
        if not node or not ENTRY.is_file():
            raise ChatError('mail_service_unavailable')
        env = dict(os.environ)
        # Retain all saved permission policy. Read calls also get a process-level fence.
        if not getattr(self, 'write', False):
            env['PROTON_MCP_READ_ONLY'] = 'true'
        self.confirmed_action = getattr(self, 'confirmed_action', None)
        self.write_called = False
        if self.confirmed_action:
            if not getattr(self, 'write', False):
                raise ChatError('mail_permission_denied')
            env = await confirmed_environment(node, env, self.confirmed_action)
        self.proc = await asyncio.create_subprocess_exec(
            node, str(ENTRY), stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL, env=env, limit=512 * 1024,
            creationflags=getattr(__import__('subprocess'), 'CREATE_NO_WINDOW', 0))
        self.seq = 0
        try:
            await self.rpc('initialize', {'protocolVersion': '2025-11-25', 'capabilities': {},
                                         'clientInfo': {'name': 'vox-mail', 'version': '1.0'}})
            self.proc.stdin.write(b'{"jsonrpc":"2.0","method":"notifications/initialized"}\n')
            await self.proc.stdin.drain()
            self.schemas = {x['name']: x for x in (await self.rpc('tools/list'))['tools']}
            self.tools = set(self.schemas)
            return self
        except BaseException:
            await self.__aexit__(None, None, None)
            raise

    async def __aexit__(self, *_):
        self.proc.stdin.close()
        try:
            await asyncio.wait_for(self.proc.wait(), 2)
        except TimeoutError:
            if self.proc.returncode is None:
                self.proc.kill()
            await self.proc.wait()

    async def rpc(self, method, params=None):
        self.seq += 1
        call = self.seq
        self.proc.stdin.write((json.dumps({'jsonrpc': '2.0', 'id': call, 'method': method, 'params': params or {}}) + '\n').encode())
        await self.proc.stdin.drain()
        async with asyncio.timeout(65):
            while True:
                line = await self.proc.stdout.readline()
                if not line:
                    raise ChatError('mail_service_unavailable')
                try:
                    value = json.loads(line)
                except ValueError:
                    raise ChatError('mail_protocol_invalid') from None
                if 'method' in value:
                    if 'id' in value:
                        reply = {'jsonrpc': '2.0', 'id': value['id'], 'error': {
                            'code': -32601, 'message': 'Use the existing local confirmation interface'}}
                        self.proc.stdin.write((json.dumps(reply) + '\n').encode())
                        await self.proc.stdin.drain()
                    continue
                if value.get('id') == call:
                    if 'error' in value:
                        raise ChatError('mail_tool_rejected')
                    return value['result']

    async def call(self, tool, args):
        if tool not in self.tools or tool not in READ | WRITE:
            raise ChatError('mail_tool_unavailable')
        if tool in WRITE:
            if tool != self.confirmed_action or self.write_called:
                raise ChatError('mail_confirmation_required')
            self.write_called = True
        result = await self.rpc('tools/call', {'name': tool, 'arguments': args})
        text = '\n'.join(x['text'] for x in result.get('content', []) if x.get('type') == 'text')
        if len(text.encode()) > 240000:
            raise ChatError('mail_response_too_large')
        if result.get('isError'):
            # Backend refusals contain useful recovery guidance; no implicit retry.
            raise MailRefusal(text)
        return text


class MailRefusal(Exception):
    pass


class ProtonMail:
    def __init__(self, root, config, client=LocalMCP):
        self.path = Path(root) / 'proton-actions.sqlite'
        self.config, self.client = config, client
        self.context = None

    def context_uncertain(self, peer, run):
        return self.context is not None and self.context.pending_key == (peer, run)

    def db(self):
        db = sqlite3.connect(self.path)
        db.row_factory = sqlite3.Row
        db.executescript('''CREATE TABLE IF NOT EXISTS proposals (
            token TEXT PRIMARY KEY,peer TEXT NOT NULL,session TEXT NOT NULL,run TEXT NOT NULL,
            action TEXT NOT NULL,args TEXT NOT NULL,snapshot TEXT NOT NULL,expires REAL NOT NULL,
            status TEXT NOT NULL,result TEXT NOT NULL DEFAULT '',UNIQUE(peer,run));''')
        return db

    async def snapshot(self, mcp, action, args):
        listing = await mcp.call('list_filters', {})
        ids = list(dict.fromkeys(re.findall(r'\[id ([A-Za-z0-9_=-]{1,256})\]', listing)))
        # Fail closed if the installed listing format changes or full reads are incomplete.
        if not ids and not re.search(r'no (?:saved )?filters|0 filters', listing, re.I):
            raise ChatError('mail_filter_state_unconfirmed')
        targets = ([args['id']] if 'id' in args else [args['replaces']] if 'replaces' in args
                   else [m['id'] for m in args.get('moves', [])])
        if not set(targets) <= set(ids):
            raise ChatError('mail_filter_target_stale')
        # Read all rules: creation and reordering can interact with existing ones.
        full, canonical = [], []
        for start in range(0, len(ids), 10):
            chunk = ids[start:start + 10]
            result = await mcp.call('get_filters', {'ids': chunk})
            if any(f'id: {i}' not in result for i in chunk) or result.count('```sieve') < len(chunk):
                raise ChatError('mail_filter_state_unconfirmed')
            blocks = re.findall(r'(?ms)^(\d+\. [^\n]+)\n   id: ([A-Za-z0-9_=-]{1,256})\n.*?^(`{3,})sieve\n(.*?)^\3', result)
            if [b[1] for b in blocks] != chunk:
                raise ChatError('mail_filter_state_unconfirmed')
            canonical.extend((b[0], b[1], b[3]) for b in blocks)
            full.append(result)
        state = listing + '\n' + '\n'.join(full)
        if len(state.encode()) > 300000:
            raise ChatError('mail_filter_state_too_large')
        # Policy descriptions/queue notes can differ for read-only clients; compare
        # actual order, names, enabled state and complete scripts instead.
        return hashlib.sha256(json.dumps([ids, canonical]).encode()).hexdigest(), state

    async def execute(self, peer, session, run, message, progress=None, expected_filter_reads=None, model=None):
        policy = self.config.get('proton_mail', {})
        if not policy.get('enabled') or peer not in policy.get('allowed_peer_ids', []):
            return 'Proton Mail is not enabled for this phone. No mail tool was called.'
        action, args = parse(message)
        if action in {'ask', 'review', 'plan', 'desktop-reviews', 'import', 'status'}:
            if self.context is None:
                from .mail_context import MailContext
                self.context = MailContext(self)
            return await self.context.execute(peer, session, run, action, args, progress=progress, model=model)
        if action == 'help':
            return HELP
        with closing(self.db()) as db, db:
            if action in {'confirm', 'cancel'}:
                row = db.execute('SELECT * FROM proposals WHERE token=? AND peer=? AND session=?',
                                 (args, peer, session)).fetchone()
                if row is None:
                    return 'No matching mail preview in this chat.'
                if row['status'] != 'preview':
                    return row['result'] or 'Outcome unconfirmed. Inspect /mail filters; this action will not be replayed.'
                if action == 'cancel' or row['expires'] < time.time():
                    result = 'Mail preview cancelled or expired. No change submitted.'
                    db.execute("UPDATE proposals SET status='cancelled',result=? WHERE token=?", (result, args))
                    return result
                # Commit before any external side effect. Crash/timeout never makes this replayable.
                claim = db.execute("UPDATE proposals SET status='submitted' WHERE token=? AND status='preview'", (args,))
                db.commit()
                if claim.rowcount != 1:
                    return 'This mail action was already claimed. Inspect /mail filters; it will not be replayed.'
                try:
                    client = self.client()
                    client.write = True
                    async with client as mcp:
                        snapshot, _ = await self.snapshot(mcp, row['action'], json.loads(row['args']))
                        if snapshot != row['snapshot']:
                            result = 'Filters changed since the preview. No change submitted. Read /mail filters and prepare a new preview.'
                        else:
                            # A separate, short-lived process receives only the
                            # exact claimed action's one-use permission. Normal
                            # clients and shared desktop policy remain unchanged.
                            confirmed = self.client()
                            confirmed.write = True
                            confirmed.confirmed_action = row['action']
                            async with confirmed as approved:
                                result = await approved.call(row['action'], json.loads(row['args']))
                            result += '\n\nSubmitted once to the existing Proton integration. This does not prove it was saved/applied. '
                            result += 'Your phone confirmation authorized only this action. Check /mail filters and get_filters for the saved outcome. '
                            result += 'If Proton reports a browser confirmation is still pending, the extension requires approval on the PC.'
                    status = 'finished'
                except MailRefusal as exc:
                    result, status = 'Proton refused the request:\n' + str(exc), 'refused'
                except BaseException:
                    result = 'Outcome unconfirmed. Inspect /mail filters and the local extension. This action will not be replayed.'
                    db.execute("UPDATE proposals SET status='uncertain',result=? WHERE token=?", (result, args))
                    db.commit()
                    raise
                db.execute('UPDATE proposals SET status=?,result=? WHERE token=?', (status, result, args))
                return result
            client = self.client()
            async with client as mcp:
                if action in READ:
                    try:
                        result = await mcp.call(action, args)
                        if self.context is None:
                            from .mail_context import MailContext
                            self.context = MailContext(self)
                        cached = self.context.record_read(peer, session, run, action, args, result)
                        return result + ('' if cached else '\nEmail AI context is full; this result remains in the chat transcript.')
                    except MailRefusal as exc:
                        return 'Proton refused the request:\n' + str(exc)
                existing = db.execute('SELECT token FROM proposals WHERE peer=? AND run=?', (peer, run)).fetchone()
                if existing:
                    return 'Existing preview: /mail confirm ' + existing['token']
                snapshot, current = await self.snapshot(mcp, action, args)
                if expected_filter_reads:
                    versions = filter_versions(current)
                    if any(versions.get(i) != value for i, value in expected_filter_reads.items()):
                        raise ChatError('mail_filter_target_stale')
                token = secrets.token_hex(16)
                db.execute('INSERT INTO proposals(token,peer,session,run,action,args,snapshot,expires,status) VALUES(?,?,?,?,?,?,?,?,?)',
                           (token, peer, session, run, action, json.dumps(args), snapshot, time.time() + 900, 'preview'))
                return ('MAIL CHANGE PREVIEW — no change submitted.\n' + action + '\n' + json.dumps(args, ensure_ascii=False, indent=2)
                        + '\n\nCurrent filters (untrusted data; review for unrelated rules):\n' + current
                        + '\n\nTo submit exactly this action: /mail confirm ' + token
                        + '\nTo discard: /mail cancel ' + token)
