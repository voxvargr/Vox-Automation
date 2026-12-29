import asyncio
import json

import pytest

from vox_chat.common import PREFIX
from vox_chat.server import STORE
from conftest import run_body
from test_protocol import FakeLM, session, wait_status
from test_dnd_knowledge import Knowledge, client, send


class PlainLM(FakeLM):
    async def generate(self, model, messages, callback, **kwargs):
        self.calls.append((model, messages))
        answer = "The retrieved local evidence does not establish this interaction."
        await callback(answer)
        return answer


async def make_offer(value, app, knowledge):
    knowledge.no_evidence = True
    sid = await session(value)
    body, result = await send(value, sid, "Use 3.5 for the Azure Lantern interaction?")
    assert "Would you like me to search online for:" in result["text"]
    offer = app[STORE].search_offer("phone-a", sid)
    assert offer["run_id"] == body["id"] and offer["edition"] == "3.5e"
    return sid, body, offer


async def test_application_offer_acceptance_is_frozen_single_use_and_sends_original_focused_question(config):
    knowledge, lm = Knowledge(), PlainLM()
    value, app = await client(config, knowledge, lm)
    try:
        sid, original, offer = await make_offer(value, app, knowledge)
        accepted, result = await send(value, sid, "Yes, please do.")
        assert result["status"] == "completed"
        assert len(knowledge.searches) == 1 and knowledge.searches[0]["query"] == offer["query"]
        assert knowledge.lookups[-1]["query"] == offer["query"]
        permission = app[STORE].knowledge_context("phone-a", accepted["id"])["web_permission"]
        assert permission["via"] == "accepted_offer" and permission["offer_run_id"] == original["id"]
        assert permission["edition"] == "3.5e" and app[STORE].search_offer("phone-a", sid) is None
        raw = app[STORE].db.execute("SELECT body FROM runs WHERE peer=? AND id=?", ("phone-a", accepted["id"])).fetchone()[0]
        assert json.loads(raw) == accepted and accepted["message"] == "Yes, please do."
        assert (await value.post(PREFIX + "/runs", json=accepted)).status == 202 and len(knowledge.searches) == 1
        await send(value, sid, "Yes")
        assert len(knowledge.searches) == 1
    finally:
        await value.close()


async def test_model_written_offer_and_quoted_reply_cannot_grant_online_authority(config):
    class ModelOffer(PlainLM):
        async def generate(self, model, messages, callback, **kwargs):
            return "Would you like me to search online?"
    knowledge = Knowledge()
    value, app = await client(config, knowledge, ModelOffer())
    try:
        sid = await session(value)
        await send(value, sid, "Use 3.5 for grapple.")
        assert app[STORE].search_offer("phone-a", sid) is None
        await send(value, sid, "Yes")
        assert not knowledge.searches
        sid, _, _ = await make_offer(value, app, knowledge)
        await send(value, sid, 'The example reply is "yes".')
        assert not knowledge.searches
    finally:
        await value.close()


@pytest.mark.parametrize("reply", ["No thanks.", "A different question about dragons.", "Use 5e for the dragon question."])
async def test_decline_new_topic_and_edition_change_clear_old_offer(config, reply):
    knowledge = Knowledge()
    value, app = await client(config, knowledge, PlainLM())
    try:
        sid, _, _ = await make_offer(value, app, knowledge)
        knowledge.no_evidence = False
        await send(value, sid, reply)
        assert app[STORE].search_offer("phone-a", sid) is None
        await send(value, sid, "Yes")
        assert not knowledge.searches
    finally:
        await value.close()


async def test_metadata_commands_preserve_offer_but_late_older_completion_cannot_arm_one(config):
    knowledge = Knowledge()
    value, app = await client(config, knowledge, PlainLM())
    try:
        sid, _, offer = await make_offer(value, app, knowledge)
        await send(value, sid, "/tag proposal-1 confirm")
        assert app[STORE].search_offer("phone-a", sid) == offer
        await send(value, sid, "yes")
        assert knowledge.searches[-1]["query"] == offer["query"]
    finally:
        await value.close()
    class SlowLM(PlainLM):
        entered = asyncio.Event()
        release = asyncio.Event()
        async def generate(self, *args, **kwargs):
            self.entered.set(); await self.release.wait()
            return await super().generate(*args, **kwargs)
    knowledge, lm = Knowledge(), SlowLM()
    knowledge.no_evidence = True
    value, app = await client({**config, "data_dir": config["data_dir"] + "-late"}, knowledge, lm)
    try:
        sid = await session(value)
        old = run_body(sid, preset="dnd", message="Use 3.5 for Azure Lantern")
        new = run_body(sid, preset="dnd", message="Now a different dragon question")
        assert (await value.post(PREFIX + "/runs", json=old)).status == 202
        await asyncio.wait_for(lm.entered.wait(), 2)
        assert (await value.post(PREFIX + "/runs", json=new)).status == 202
        lm.release.set()
        completed = await wait_status(value, old["id"], {"completed"})
        assert "Would you like me to search online for:" not in completed["text"]
        offer = app[STORE].search_offer("phone-a", sid)
        assert offer is None or offer["run_id"] != old["id"]
    finally:
        await value.close()
