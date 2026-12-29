"""Trusted one-turn search offers; model prose never grants network access.

SPDX-License-Identifier: GPL-3.0-or-later.
"""
import re

from .knowledge import EDITION_LABELS, is_correction_command, is_inspect_command, web_requested


def is_model_question(body):
    return not (body["preset"] == "dnd" and
                (is_correction_command(body["message"]) or is_inspect_command(body["message"])))


def focused_question(message):
    text = re.sub(r"```.*?(?:```|$)|~~~.*?(?:~~~|$)", "", message, flags=re.S)
    text = "\n".join(line for line in text.splitlines() if not line.lstrip().startswith(">"))
    text = re.sub(r"^\s*/web(?:\s+|$)", "", text, flags=re.I)
    paragraph = next((part.strip() for part in re.split(r"\n\s*\n", text) if part.strip()), "")
    return re.sub(r"\s+", " ", paragraph).strip()[:500]


def accepts_search_offer(message):
    # Whole-message matches only: a new subject or edition cannot accept an older offer.
    value = re.sub(r"\s+", " ", message.strip().casefold()).rstrip(".!?").strip()
    if value == "/web":
        return True
    if re.fullmatch(r"(?:yes|sure)(?:,? please)?(?: (?:do(?: that| it)?|go ahead))?|go ahead|please do(?: that)?|do it", value):
        return True
    return bool(re.fullmatch(
        r"(?:yes|sure|go ahead)(?:,? (?:please )?)(?:search|check|look|browse) (?:the )?(?:online|internet|web)"
        r"(?: for (?:that|this)(?: (?:edge case|question|issue))?)?", value))


def declines_search_offer(message):
    value = re.sub(r"\s+", " ", message.strip().casefold().replace(",", " ")).rstrip(".!?").strip()
    return bool(re.fullmatch(r"no(?: thanks| thank you)?|not now|stay local|no(?: please)? stay local|no online search", value))


def resolve_permission(message, control=False, *, edition=None, offer=None):
    if offer and offer.get("edition") == edition and declines_search_offer(message) and not control:
        return {"authorized": False, "via": "declined_offer", "query": offer["query"], "edition": offer["edition"], "offer_run_id": offer["run_id"]}
    if offer and offer.get("edition") == edition and accepts_search_offer(message):
        return {"authorized": True, "via": "accepted_offer", "query": offer["query"],
                "edition": offer["edition"], "offer_run_id": offer["run_id"]}
    authorized = web_requested(message, control)
    return {"authorized": authorized, "via": "control" if control else "explicit" if authorized else "none",
            "query": focused_question(message), "edition": None, "offer_run_id": None}


def search_offer_text(offer):
    return ("\n\nI couldn't find enough local primary-edition evidence. Would you like me to search online for: "
            + offer["query"] + " (" + EDITION_LABELS.get(offer["edition"], offer["edition"]) +
            ")? Reply yes to authorize this focused search, or no to stay local.")
