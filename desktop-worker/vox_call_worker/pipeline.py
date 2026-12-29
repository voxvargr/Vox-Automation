"""Sequential, local inference. External tools receive only private local paths."""
from __future__ import annotations

import json
import os
import re
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from .common import MAX_RESULT, WorkerError, atomic_write, json_bytes
from .store import Store
from .runtime_diagnostics import (MAX_ERROR_BYTES, LogCursor, classify_error,
                                  diagnostic, normalize_diagnostic)


def _run(args: list[str], timeout: int) -> None:
    try:
        process = subprocess.run(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                 timeout=timeout, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    except (OSError, subprocess.TimeoutExpired) as error:
        raise WorkerError("Local tool unavailable or timed out", 500) from error
    if process.returncode:
        # Never expose tool stderr: it may contain transcript/audio paths or content.
        raise WorkerError("Local media or speech tool failed", 500)


def _timestamp(value: object) -> int:
    if isinstance(value, (int, float)) and value >= 0:
        return int(value)
    if not isinstance(value, str):
        raise ValueError("Invalid timestamp")
    parts = value.replace(",", ".").split(":")
    if len(parts) != 3:
        raise ValueError("Invalid timestamp")
    return round((int(parts[0]) * 3600 + int(parts[1]) * 60 + float(parts[2])) * 1000)


def _segments(path: Path) -> list[dict]:
    if path.stat().st_size > MAX_RESULT:
        raise WorkerError("Speech recognition output too large", 500)
    raw = json.loads(path.read_text(encoding="utf-8"))
    entries = raw.get("transcription", raw.get("segments", []))
    if not isinstance(entries, list) or not entries:
        raise WorkerError("Speech recognition returned no segments", 500)
    result = []
    for entry in entries:
        offsets = entry.get("offsets", {})
        stamps = entry.get("timestamps", {})
        start = offsets.get("from", entry.get("start_ms", entry.get("start")))
        end = offsets.get("to", entry.get("end_ms", entry.get("end")))
        if start is None:
            start = stamps.get("from")
        if end is None:
            end = stamps.get("to")
        start, end = _timestamp(start), _timestamp(end)
        content = entry.get("text", "")
        if not isinstance(content, str) or start < 0 or end < start:
            raise WorkerError("Speech recognition output invalid", 500)
        if content.strip():
            result.append({"start_ms": start, "end_ms": end,
                           "speaker": "Unknown speaker", "text": content.strip()})
    if not result:
        raise WorkerError("Speech recognition returned empty text", 500)
    return result


def _summary_log_cursor(config: dict, model: str) -> LogCursor:
    """Use only trusted catalog paths for model-scoped appended log evidence."""
    index_path = config.get("model_index_path")
    index = Path(index_path) if isinstance(index_path, (str, Path)) else Path.home() / ".lmstudio/.internal/model-index-cache.json"
    model_paths = []
    try:
        with index.open("rb") as stream:
            raw = stream.read(16 * 1024 * 1024 + 1)
        if len(raw) <= 16 * 1024 * 1024:
            value = json.loads(raw)
            entries = value.get("models", []) if isinstance(value, dict) else []
            if isinstance(entries, list):
                for entry in entries:
                    if not isinstance(entry, dict):
                        continue
                    aliases = [entry.get(key) for key in ("defaultIdentifier", "key", "id")]
                    if isinstance(entry.get("autoIdentifiers"), list):
                        aliases.extend(entry["autoIdentifiers"])
                    if model not in aliases:
                        continue
                    point = entry.get("entryPoint")
                    if isinstance(point, dict) and isinstance(point.get("absPath"), str):
                        model_paths.append(point["absPath"])
    except (OSError, ValueError, TypeError, RecursionError):
        pass
    log_path = config.get("lmstudio_log_dir")
    root = Path(log_path) if isinstance(log_path, (str, Path)) else Path.home() / ".lmstudio/server-logs"
    return LogCursor(root, model, model_paths[:8])


def _summary_request(config: dict, content: str, *, diagnostic_callback=None) -> str:
    url = config["lmstudio_url"]
    parsed = urllib.parse.urlparse(url)
    if parsed.scheme != "http" or parsed.hostname not in {"127.0.0.1", "localhost", "::1"}:
        raise WorkerError("Summary endpoint must be loopback HTTP", 500)
    payload = {"model": config["summary_model"], "temperature": 0.1,
               "messages": [{"role": "system", "content": "Summarize this call faithfully. Keep uncertainty explicit. Do not invent names, dates, amounts, or promises. Return plain text."},
                            {"role": "user", "content": content}],
               "ttl": int(config.get("summary_ttl", 300)), "stream": False}
    request = urllib.request.Request(url, data=json_bytes(payload),
                                     headers={"Content-Type": "application/json"}, method="POST")
    cursor = _summary_log_cursor(config, config["summary_model"])

    def failure(value: dict) -> WorkerError:
        observed = cursor.read()
        # A scoped runtime warning can explain an otherwise generic timeout or
        # rejection. Log evidence never establishes runtime completion/idleness.
        if observed and value["code"] in {"model_timeout", "model_connection_lost", "lmstudio_request_failed"}:
            value = normalize_diagnostic(dict(observed, runtime_state=value["runtime_state"])) or value
        return WorkerError("Local summary model failed", 500, diagnostic=value)

    def send() -> bytes:
        with urllib.request.urlopen(request, timeout=int(config.get("summary_timeout_seconds", 600))) as response:
            return response.read(MAX_RESULT + 1)
    try:
        try:
            data = send()
        except urllib.error.HTTPError:
            raise
        except (OSError, urllib.error.URLError):
            if not config.get("lmstudio_autostart_server"):
                raise
            cli = Path(config.get("lmstudio_cli", ""))
            if not cli.is_file():
                raise WorkerError("LM Studio server is offline and its configured CLI is unavailable", 500)
            bind = "::1" if parsed.hostname == "::1" else "127.0.0.1"
            port = parsed.port or 80
            _run([str(cli), "server", "start", "-p", str(port), "--bind", bind], 60)
            data = send()
        if len(data) > MAX_RESULT:
            raise failure(diagnostic("lmstudio_request_failed", config["summary_model"]))
        value = json.loads(data)
        if isinstance(value, dict) and "error" in value:
            raise failure(classify_error(value, config["summary_model"], runtime_state="rejected"))
        content = value["choices"][0]["message"]["content"]
        if not isinstance(content, str) or not content.strip():
            raise ValueError("Empty summary")
        observed = cursor.read()
        if observed and diagnostic_callback:
            # A completed HTTP result proves this invocation completed. Warnings
            # remain useful model metadata; no raw log/body text is published.
            observed = normalize_diagnostic(dict(observed, runtime_state="completed"))
            if observed and observed["severity"] == "warning":
                diagnostic_callback(observed)
        return content.strip()
    except urllib.error.HTTPError as error:
        try:
            raw = error.read(MAX_ERROR_BYTES + 1)
        except (OSError, ValueError):
            raw = b""
        finally:
            error.close()
        raise failure(classify_error(raw, config["summary_model"], runtime_state="rejected")) from error
    except (OSError, urllib.error.URLError) as error:
        reason = getattr(error, "reason", error)
        if isinstance(reason, (TimeoutError, socket.timeout)):
            code = "model_timeout"
        elif isinstance(reason, ConnectionRefusedError):
            code = "lmstudio_unavailable"
        else:
            code = "model_connection_lost"
        raise failure(diagnostic(code, config["summary_model"],
                                 runtime_state="rejected" if code == "lmstudio_unavailable" else "unconfirmed")) from error
    except (ValueError, KeyError, IndexError, TypeError, RecursionError) as error:
        raise failure(diagnostic("lmstudio_request_failed", config["summary_model"])) from error


def _summarize(config: dict, segments: list[dict], *, diagnostic_callback=None) -> str:
    def request_summary(content: str) -> str:
        if diagnostic_callback is None:
            return _summary_request(config, content)
        return _summary_request(config, content, diagnostic_callback=diagnostic_callback)

    limit = max(2000, min(int(config.get("summary_chunk_chars", 12000)), 40000))
    chunks, current = [], ""
    for segment in segments:
        line = f'[{segment["start_ms"]}–{segment["end_ms"]} ms] {segment["speaker"]}: {segment["text"]}\n'
        if len(line) > limit:
            # Never silently drop a long ASR segment.
            pieces = [line[i:i + limit] for i in range(0, len(line), limit)]
        else:
            pieces = [line]
        for piece in pieces:
            if current and len(current) + len(piece) > limit:
                chunks.append(current)
                current = ""
            current += piece
    if current:
        chunks.append(current)
    notes = [request_summary(f"Call transcript, part {i + 1} of {len(chunks)}:\n{chunk}")
             for i, chunk in enumerate(chunks)]
    if len(notes) == 1:
        return notes[0]
    # Synthesis is itself chunked so a long call's final minutes are retained.
    while len(notes) > 1:
        grouped, current = [], ""
        for note in notes:
            if current and len(current) + len(note) + 40 > limit:
                grouped.append(current)
                current = ""
            current += note + "\n\n"
        if current:
            grouped.append(current)
        if len(grouped) == len(notes):
            # A model produced giant notes; fail explicitly rather than loop/truncate.
            raise WorkerError("Summary notes exceed context limit", 500)
        notes = [request_summary("Synthesize these chronological call notes faithfully:\n" + group)
                 for group in grouped]
    return notes[0]


def _diarize(config: dict, wav: Path, segments: list[dict], directory: Path) -> tuple[list[dict], list[str], str]:
    command = config.get("diarization_command", [])
    if not command:
        if config.get("require_diarization"):
            raise WorkerError("Diarization required but not configured", 500)
        return segments, ["speaker_diarization_unavailable"], "none"
    if not isinstance(command, list) or not command or any(not isinstance(item, str) for item in command):
        raise WorkerError("Invalid diarization command", 500)
    output = directory / "diarization.json"
    try:
        _run([part.replace("{audio}", str(wav)).replace("{output}", str(output)) for part in command],
             int(config.get("tool_timeout_seconds", 10800)))
        intervals = json.loads(output.read_text(encoding="utf-8"))["segments"]
        if not isinstance(intervals, list):
            raise ValueError("Invalid diarization")
        for item in intervals:
            if (type(item.get("start_ms")) is not int or type(item.get("end_ms")) is not int or
                    item["end_ms"] < item["start_ms"] or not re.fullmatch(r"Speaker [1-9][0-9]*", item.get("speaker", ""))):
                raise ValueError("Invalid diarization interval")
        for segment in segments:
            by_speaker: dict[str, int] = {}
            for item in intervals:
                overlap = max(0, min(segment["end_ms"], item["end_ms"]) -
                              max(segment["start_ms"], item["start_ms"]))
                if overlap:
                    by_speaker[item["speaker"]] = by_speaker.get(item["speaker"], 0) + overlap
            overlaps = sorted(((duration, speaker) for speaker, duration in by_speaker.items()),
                              reverse=True)
            if overlaps and (len(overlaps) == 1 or overlaps[0][0] > overlaps[1][0] * 1.5):
                segment["speaker"] = overlaps[0][1]
        return segments, [], "external_local"
    except (OSError, ValueError, KeyError, TypeError, WorkerError) as error:
        if config.get("require_diarization"):
            raise WorkerError("Diarization output invalid", 500) from error
        return segments, ["speaker_diarization_failed"], "none"


def process_one(store: Store, row: dict) -> None:
    config = store.config
    identifier = row["job_id"]
    directory = store.directory(identifier)
    source = directory / "audio.source"
    runtime_warnings = []

    def summary_diagnostic(value):
        store.diagnostic(identifier, value)
        if value and value.get("severity") == "warning":
            # A summary may involve multiple requests. Keep a bounded unique set.
            if not any(item["code"] == value["code"] for item in runtime_warnings):
                runtime_warnings.append(value)

    with tempfile.TemporaryDirectory(prefix="work-", dir=directory) as scratch:
        if not config.get("ffprobe_exe"):
            raise WorkerError("FFprobe is required for duration bounds", 500)
        try:
            probe = subprocess.run([config["ffprobe_exe"], "-v", "error", "-show_entries",
                                    "format=duration", "-of", "default=noprint_wrappers=1:nokey=1",
                                    str(source)], capture_output=True, timeout=60,
                                   creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            duration = float(probe.stdout.decode("ascii").strip())
            if probe.returncode or not 0 < duration <= int(config.get("max_duration_seconds", 21600)):
                raise ValueError("Duration rejected")
        except (OSError, ValueError, subprocess.TimeoutExpired) as error:
            raise WorkerError("Audio duration unavailable or outside limit", 500) from error
        wav = Path(scratch) / "audio.wav"
        prefix = Path(scratch) / "whisper"
        _run([config["ffmpeg_exe"], "-nostdin", "-loglevel", "error", "-y", "-i", str(source),
              "-vn", "-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le", str(wav)],
             int(config.get("tool_timeout_seconds", 10800)))
        args = [config["whisper_exe"], "-m", config["whisper_model"], "-f", str(wav),
                "-l", "en", "-oj", "-of", str(prefix), "-t", str(config.get("whisper_threads", 6))]
        if not config.get("whisper_use_gpu", True):
            args.append("-ng")
        _run(args, int(config.get("tool_timeout_seconds", 10800)))
        segments = _segments(Path(str(prefix) + ".json"))
        store.progress(identifier, "diarizing")
        segments, warnings, diarizer = _diarize(config, wav, segments, Path(scratch))
        store.progress(identifier, "summarizing")
        summary = _summarize(config, segments, diagnostic_callback=summary_diagnostic)
    result = {"kind": "vox-call-transcript", "schema": 1, "job_id": identifier,
              "source_id": row["source_id"], "audio_sha256": row["audio_sha256"],
              "original_name": row["original_name"], "language": row["language"],
              "summary": summary, "segments": segments, "warnings": warnings,
              "models": {"asr": Path(config["whisper_model"]).name,
                         "diarization": diarizer, "summary": config["summary_model"]}}
    if runtime_warnings:
        result["runtime_diagnostics"] = runtime_warnings[:4]
    transcript = row["original_name"] + "\n\nDetailed call summary\n" + summary \
        + "\n\nFull transcript\n" + "\n".join(
        f'[{item["start_ms"]}–{item["end_ms"]} ms] {item["speaker"]}: {item["text"]}' for item in segments) + "\n"
    text_data, json_data = transcript.encode("utf-8"), json_bytes(result)
    if max(len(text_data), len(json_data)) > MAX_RESULT:
        raise WorkerError("Result outside size limit", 500)
    atomic_write(directory / "result.txt", text_data)
    atomic_write(directory / "result.transcript.json", json_data)
    store.complete(identifier, diagnostic=runtime_warnings[0] if runtime_warnings else None)


def run_loop(store: Store, stop) -> None:
    store.recover()
    next_backup_retry = time.monotonic() + 60
    while not stop.is_set():
        row = store.claim()
        if row is None:
            if time.monotonic() >= next_backup_retry:
                store.retry_pending_backups()
                next_backup_retry = time.monotonic() + 60
            store.wake.wait(2)
            store.wake.clear()
            continue
        try:
            process_one(store, row)
        except Exception as error:
            # Never publish exception text: tools and models may include private paths or content.
            # The durable attempt count bounds automatic retries and survives worker restarts.
            store.processing_failed(row["job_id"],
                                    diagnostic=getattr(error, "diagnostic", None))
