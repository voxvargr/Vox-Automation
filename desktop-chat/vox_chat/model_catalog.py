"""Public model choices; internal admission retains its complete model catalogue."""
from __future__ import annotations
import re

INTERNAL_MODELS = frozenset({"reasoning", "reasoning-small", "email", "qwen-local", "vision",
    "qwen3-4b-instruct-2507", "title-generation", "auxiliary", "mnemonic-summary"})

def model_family(model_id):
    return re.sub(r"-\d+[kK]$", "", model_id)

def public_models(catalog, internal_ids=()):
    hidden = INTERNAL_MODELS | set(internal_ids)
    chosen = {}
    for item in catalog:
        mid = item.get("id", "")
        if (not isinstance(mid, str) or not mid or mid in hidden or item.get("internal") is True
                or item.get("user_visible") is False or item.get("type") == "embedding"
                or "embedding" in mid.lower() or "embed-text" in mid.lower()):
            continue
        family = model_family(mid)
        # A 64K managed alias is the stable user choice; otherwise prefer the base id.
        rank = 0 if mid == family + "-64k" else 1 if mid == family else 2
        if family not in chosen or rank < chosen[family][0]:
            chosen[family] = (rank, dict(item))
    result = [entry[1] for entry in chosen.values()]
    return sorted(result, key=lambda item: (item["id"] != "gpt-oss-20b-64k", item["id"].casefold()))
