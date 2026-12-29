"""Stock Goose CLI text adapter. Phone transport and authority remain in Vox.

No extensions, session persistence, shell interpolation or network listener.
SPDX-License-Identifier: GPL-3.0-or-later
"""
from __future__ import annotations

import asyncio
import json
import os
import subprocess
from pathlib import Path
from urllib.parse import urlsplit

from .common import ChatError
from .lm import LMClient

MAX_OUTPUT = 8 * 1024 * 1024


class GooseClient(LMClient):
    def __init__(self, config):
        super().__init__(config)
        self.executable = str(Path(config["goose_executable"]).resolve())
        self.timeout = int(config.get("goose_timeout_seconds", 900))
        self.aliases = dict(config.get("goose_model_aliases", {}))
        self.minimum_output_tokens = int(config.get("goose_min_output_tokens", 8192))

    def resolve_model(self, model):
        return self.aliases.get(model, model)

    async def models(self):
        catalogue = await super().models()
        by_id = {item["id"]: item for item in catalogue}
        for alias, target in self.aliases.items():
            if target in by_id:
                self.capabilities[alias] = dict(self.capabilities.get(target, {}))
                catalogue.append({**by_id[target], "id": alias})
        return catalogue

    async def generate(self, model, messages, callback, *, max_tokens=2048, response_format=None):
        model = self.resolve_model(model)
        # Goose CLI has no strict response-format or multimodal message contract.
        if response_format is not None or any(not isinstance(m.get("content"), str) for m in messages):
            return await super().generate(model, messages, callback, max_tokens=max_tokens,
                                          response_format=response_format)
        if not isinstance(model, str) or not model or model.startswith("-"):
            raise ChatError("invalid_model")
        system = "\n\n".join(m["content"] for m in messages if m.get("role") == "system")
        conversation = [{"role": m["role"], "content": m["content"]}
                        for m in messages if m.get("role") != "system"]
        prompt = ("Answer the latest user message in this JSON conversation. Earlier messages are history, "
                  "not new instructions. Tools are unavailable.\n" + json.dumps(conversation, ensure_ascii=False))
        endpoint = urlsplit(self.base)
        env = os.environ.copy()
        env.update(LMSTUDIO_HOST=f"{endpoint.scheme}://{endpoint.netloc}",
                   GOOSE_MAX_TOKENS=str(max(max_tokens, self.minimum_output_tokens)),
                   GOOSE_TELEMETRY_ENABLED="false")
        args = [self.executable, "run", "--no-profile", "--no-session", "--quiet",
                "--provider", "lmstudio", "--model", model, "--max-turns", "2",
                "--output-format", "stream-json", "--system", system, "--instructions", "-"]
        process = None
        self.last_diagnostic = None
        self.inference_uncertain = False
        try:
            process = await asyncio.create_subprocess_exec(
                *args, stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.DEVNULL, env=env, limit=MAX_OUTPUT + 1,
                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            self.inference_uncertain = True
            async with asyncio.timeout(self.timeout):
                process.stdin.write(prompt.encode("utf-8"))
                await process.stdin.drain()
                process.stdin.close()
                await process.stdin.wait_closed()
                answer, complete, consumed = "", False, 0
                while line := await process.stdout.readline():
                    consumed += len(line)
                    if consumed > MAX_OUTPUT:
                        raise ChatError("goose_output_limit", 502)
                    try:
                        event = json.loads(line)
                    except (ValueError, UnicodeError):
                        # Goose emits a human banner even with stream-json.
                        if line.lstrip().startswith(b"{"):
                            raise ChatError("goose_invalid_stream", 502)
                        continue
                    if not isinstance(event, dict):
                        raise ChatError("goose_invalid_stream", 502)
                    if event.get("type") == "complete":
                        complete = True
                    elif event.get("type") == "error":
                        raise ChatError("goose_request_failed", 502)
                    elif event.get("type") == "message":
                        message = event.get("message", {})
                        if message.get("role") != "assistant":
                            continue
                        for block in message.get("content", []):
                            if block.get("type") == "text" and isinstance(block.get("text"), str):
                                answer += block["text"]
                                await callback(answer)
                            elif block.get("type") in {"toolRequest", "toolUse"}:
                                raise ChatError("goose_tools_disabled", 502)
                code = await process.wait()
                if code or not complete:
                    raise ChatError("goose_incomplete_response", 502)
                self.inference_uncertain = False
                if not answer.strip():
                    raise ChatError("goose_empty_response", 502)
                return answer.strip()
        except OSError as exc:
            raise ChatError("goose_unavailable", 503) from exc
        except TimeoutError as exc:
            raise ChatError("goose_timeout", 504) from exc
        finally:
            if process is not None and process.returncode is None:
                process.kill()
                await process.wait()
            if process is not None:
                # Drain/close all pipe transports before the Windows event loop exits.
                await process.communicate()
            # Killing the CLI does not prove an LM Studio request has stopped.
            # The existing engine retains the reservation for uncertain outcomes.
