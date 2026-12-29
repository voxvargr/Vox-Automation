"""Explicit imports of completed read-only desktop email review turns.

Never exposes other profiles or running turns. Historical evidence is not approval.
SPDX-License-Identifier: GPL-3.0-or-later.
"""
from __future__ import annotations
import hashlib
import json
import re
import sqlite3
from pathlib import Path
from .common import ChatError

DESKTOP_EMAIL_DB = Path('F:/HermesRebuild/home/profiles/email/state.db')

def proton_read_name(name):
    from .proton_mail import READ
    if name.startswith('mcp__proton_mail__'):
        name = name[len('mcp__proton_mail__'):]
    return name if name in READ else None


class DesktopReviews:
    def __init__(self, path=DESKTOP_EMAIL_DB):
        self.path = Path(path)

    def connect(self):
        if not self.path.is_file():
            raise ChatError('mail_desktop_reviews_unavailable')
        db = sqlite3.connect('file:' + self.path.as_posix() + '?mode=ro', uri=True, timeout=3)
        db.row_factory = sqlite3.Row
        return db

    def completed(self):
        from .proton_mail import READ
        db = self.connect()
        reviews = []
        try:
            sessions = db.execute('SELECT id FROM sessions ORDER BY started_at DESC LIMIT 30').fetchall()
            for session in sessions:
                last = db.execute("SELECT id,role,content,tool_calls,timestamp,finish_reason FROM messages WHERE session_id=? AND role IN ('user','assistant','tool') "
                                  'ORDER BY id DESC LIMIT 1', (session['id'],)).fetchone()
                if (not last or last['role'] != 'assistant' or last['tool_calls'] not in (None, '', '[]', 'null')
                        or not last['content'] or last['finish_reason'] not in ('stop', 'end_turn')):
                    continue
                user = db.execute("SELECT id,content FROM messages WHERE session_id=? AND role='user' AND id<? "
                                  'ORDER BY id DESC LIMIT 1', (session['id'], last['id'])).fetchone()
                if not user or not re.search(r'(?i)read[- ]only|analysis[- ]only', user['content'] or ''):
                    continue
                if not re.search(r'(?i)review|analy[sz]e|recommend', user['content'] or ''):
                    continue
                rows = db.execute('SELECT id,role,tool_calls,tool_name,content FROM messages WHERE session_id=? '
                                  'AND id>? AND id<? ORDER BY id', (session['id'], user['id'], last['id'])).fetchall()
                evidence, valid = [], True
                for row in rows:
                    calls = json.loads(row['tool_calls'] or '[]') or []
                    for call in calls:
                        name = call.get('function', {}).get('name', call.get('name', ''))
                        if not proton_read_name(name) and name not in {'skill_view', 'memory'}:
                            valid = False
                    if row['role'] == 'tool' and proton_read_name(row['tool_name'] or ''):
                        evidence.append({'id': row['id'], 'name': row['tool_name'],
                                         'sha256': hashlib.sha256((row['content'] or '').encode()).hexdigest()})
                    elif row['role'] == 'tool' and row['tool_name'] not in {'skill_view', 'memory'}:
                        valid = False
                if not valid or not evidence:
                    continue
                rid = hashlib.sha256((session['id'] + ':' + str(last['id'])).encode()).hexdigest()[:16]
                reviews.append({'id': rid, 'timestamp': last['timestamp'], 'read_results': len(evidence),
                    'summary': last['content'][:24000], 'summary_shortened': len(last['content']) > 24000,
                    'source': {'session': session['id'], 'final_message': last['id'], 'evidence': evidence}})
        except (sqlite3.Error, ValueError, TypeError):
            raise ChatError('mail_desktop_reviews_unavailable') from None
        finally:
            db.close()
        return reviews

    def evidence(self, source, index, offset=0, max_chars=6000):
        if (type(index) is not int or not 0 <= index < len(source['evidence']) or type(offset) is not int
                or offset < 0 or type(max_chars) is not int or not 1 <= max_chars <= 6000):
            raise ChatError('mail_review_evidence_invalid')
        expected = source['evidence'][index]
        db = self.connect()
        try:
            row = db.execute('SELECT role,tool_name,content FROM messages WHERE session_id=? AND id=?',
                             (source['session'], expected['id'])).fetchone()
        finally:
            db.close()
        if (not row or row['role'] != 'tool' or not proton_read_name(row['tool_name'] or '')
                or hashlib.sha256((row['content'] or '').encode()).hexdigest() != expected['sha256']):
            raise ChatError('mail_review_evidence_changed')
        content = row['content'] or ''
        return {'historical_only': True, 'not_current_filter_state': True, 'index': index,
                'text': content[offset:offset + max_chars], 'offset': offset, 'total_chars': len(content),
                'shortened': offset + max_chars < len(content)}
