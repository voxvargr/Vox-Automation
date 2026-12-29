"""Resource-limited local media validation subprocess.

SPDX-License-Identifier: GPL-3.0-or-later.
"""
from __future__ import annotations

import asyncio
import json
import re
import sys
from pathlib import Path

from .common import ChatError

MAX_OUTPUT = 128 * 1024
MAX_INPUT = 16 * 1024
MEMORY_LIMIT = 512 * 1024 * 1024
CPU_SECONDS = 20
WALL_SECONDS = 30
_WINDOWS_JOB = None


def _limit_worker() -> None:
    """Apply hard limits before importing any document/image decoder. Fail closed."""
    global _WINDOWS_JOB
    if sys.platform == "win32":
        import ctypes
        from ctypes import wintypes

        class BasicLimits(ctypes.Structure):
            _fields_ = [
                ("PerProcessUserTimeLimit", ctypes.c_int64),
                ("PerJobUserTimeLimit", ctypes.c_int64),
                ("LimitFlags", wintypes.DWORD),
                ("MinimumWorkingSetSize", ctypes.c_size_t),
                ("MaximumWorkingSetSize", ctypes.c_size_t),
                ("ActiveProcessLimit", wintypes.DWORD),
                ("Affinity", ctypes.c_size_t),
                ("PriorityClass", wintypes.DWORD),
                ("SchedulingClass", wintypes.DWORD),
            ]

        class IOCounters(ctypes.Structure):
            _fields_ = [(name, ctypes.c_uint64) for name in (
                "ReadOperationCount", "WriteOperationCount", "OtherOperationCount",
                "ReadTransferCount", "WriteTransferCount", "OtherTransferCount")]

        class ExtendedLimits(ctypes.Structure):
            _fields_ = [
                ("BasicLimitInformation", BasicLimits),
                ("IoInfo", IOCounters),
                ("ProcessMemoryLimit", ctypes.c_size_t),
                ("JobMemoryLimit", ctypes.c_size_t),
                ("PeakProcessMemoryUsed", ctypes.c_size_t),
                ("PeakJobMemoryUsed", ctypes.c_size_t),
            ]

        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.CreateJobObjectW.argtypes = (ctypes.c_void_p, wintypes.LPCWSTR)
        kernel.CreateJobObjectW.restype = wintypes.HANDLE
        kernel.SetInformationJobObject.argtypes = (wintypes.HANDLE, ctypes.c_int, ctypes.c_void_p, wintypes.DWORD)
        kernel.SetInformationJobObject.restype = wintypes.BOOL
        kernel.GetCurrentProcess.argtypes = ()
        kernel.GetCurrentProcess.restype = wintypes.HANDLE
        kernel.AssignProcessToJobObject.argtypes = (wintypes.HANDLE, wintypes.HANDLE)
        kernel.AssignProcessToJobObject.restype = wintypes.BOOL
        kernel.CloseHandle.argtypes = (wintypes.HANDLE,)
        kernel.CloseHandle.restype = wintypes.BOOL
        job = kernel.CreateJobObjectW(None, None)
        if not job:
            raise RuntimeError("sandbox_limits_unavailable")
        limits = ExtendedLimits()
        # PROCESS_TIME | ACTIVE_PROCESS | PROCESS_MEMORY | KILL_ON_JOB_CLOSE.
        limits.BasicLimitInformation.LimitFlags = 0x2 | 0x8 | 0x100 | 0x2000
        limits.BasicLimitInformation.PerProcessUserTimeLimit = CPU_SECONDS * 10_000_000
        limits.BasicLimitInformation.ActiveProcessLimit = 1
        limits.ProcessMemoryLimit = MEMORY_LIMIT
        if not kernel.SetInformationJobObject(job, 9, ctypes.byref(limits), ctypes.sizeof(limits)):
            kernel.CloseHandle(job)
            raise RuntimeError("sandbox_limits_unavailable")
        if not kernel.AssignProcessToJobObject(job, kernel.GetCurrentProcess()):
            kernel.CloseHandle(job)
            raise RuntimeError("sandbox_limits_unavailable")
        # Keep the anonymous handle alive until worker exit; closing it kills its process.
        _WINDOWS_JOB = job
    elif sys.platform.startswith("linux"):
        import resource

        resource.setrlimit(resource.RLIMIT_AS, (MEMORY_LIMIT, MEMORY_LIMIT))
        resource.setrlimit(resource.RLIMIT_CPU, (CPU_SECONDS, CPU_SECONDS))
        resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
    else:
        raise RuntimeError("sandbox_limits_unavailable")


def _worker() -> int:
    try:
        _limit_worker()
    except Exception:
        _write_worker_result({"ok": False, "error": "sandbox_limits_unavailable", "status": 503})
        return 2
    try:
        raw = sys.stdin.buffer.read(MAX_INPUT + 1)
        if len(raw) > MAX_INPUT:
            raise ChatError("sandbox_input_invalid")
        request = json.loads(raw)
        if not isinstance(request, dict) or set(request) != {"path", "mime", "name"}:
            raise ChatError("sandbox_input_invalid")
        if not all(isinstance(request[key], str) for key in request):
            raise ChatError("sandbox_input_invalid")
        path = Path(request["path"])
        if not path.is_absolute() or not path.is_file():
            raise ChatError("sandbox_input_invalid")
        # Decoder imports happen only after the hard limits were installed.
        from .media import validate_extract

        text = validate_extract(path, request["mime"], request["name"])
        _write_worker_result({"ok": True, "extracted": text})
        return 0
    except ChatError as exc:
        _write_worker_result({"ok": False, "error": exc.code, "status": exc.status})
        return 1
    except MemoryError:
        _write_worker_result({"ok": False, "error": "media_resource_limit", "status": 413})
        return 1
    except Exception:
        _write_worker_result({"ok": False, "error": "media_validation_failed", "status": 400})
        return 1


def _write_worker_result(value: dict) -> None:
    payload = json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if len(payload) > MAX_OUTPUT:
        payload = b'{"ok":false,"error":"sandbox_output_too_large","status":413}'
    sys.stdout.buffer.write(payload)
    sys.stdout.buffer.flush()


async def _run_worker(request: dict, *, timeout: float = WALL_SECONDS,
                      command: tuple[str, ...] | None = None) -> str:
    """The command override is private and used only by subprocess failure fixtures."""
    payload = json.dumps(request, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if len(payload) > MAX_INPUT:
        raise ChatError("sandbox_input_invalid")
    args = command or (sys.executable, "-m", "vox_chat.media_sandbox", "--worker")
    try:
        process = await asyncio.create_subprocess_exec(
            *args, stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.DEVNULL, limit=MAX_OUTPUT + 1,
            creationflags=0x08000000 if sys.platform == "win32" else 0,
        )
    except (OSError, ValueError) as exc:
        raise ChatError("sandbox_unavailable", 503) from exc

    async def exchange() -> tuple[bytes, int]:
        assert process.stdin is not None and process.stdout is not None
        process.stdin.write(payload)
        await process.stdin.drain()
        process.stdin.close()
        # Unlike communicate(), this never accumulates unbounded child stdout.
        output = await process.stdout.read(MAX_OUTPUT + 1)
        if len(output) > MAX_OUTPUT:
            raise ChatError("sandbox_output_too_large", 413)
        # read(n) may return a fragmented prefix. Continue to EOF, preserving the bound.
        while True:
            piece = await process.stdout.read(MAX_OUTPUT + 1 - len(output))
            if not piece:
                break
            output += piece
            if len(output) > MAX_OUTPUT:
                raise ChatError("sandbox_output_too_large", 413)
        return output, await process.wait()

    try:
        output, status = await asyncio.wait_for(exchange(), timeout=timeout)
    except BaseException as exc:
        if process.returncode is None:
            try:
                process.kill()
            except ProcessLookupError:
                pass
        # The child is stopped: drain its finite pipe remainder and reap it. This
        # also avoids wait() hanging behind a paused/full stdout pipe after kill.
        await process.communicate()
        if isinstance(exc, asyncio.CancelledError):
            raise
        if isinstance(exc, ChatError):
            raise
        if isinstance(exc, TimeoutError):
            raise ChatError("media_validation_timeout", 413) from exc
        if isinstance(exc, (BrokenPipeError, ConnectionResetError, OSError)):
            raise ChatError("media_validation_failed") from exc
        raise
    try:
        result = json.loads(output)
        if not isinstance(result, dict) or type(result.get("ok")) is not bool:
            raise ValueError()
        if result["ok"]:
            if status != 0 or set(result) != {"ok", "extracted"} or not isinstance(result["extracted"], str):
                raise ValueError()
            return result["extracted"]
        code = result.get("error")
        http_status = result.get("status")
        if set(result) != {"ok", "error", "status"} or not isinstance(code, str) or not re.fullmatch(r"[a-z0-9_]{1,80}", code):
            raise ValueError()
        if type(http_status) is not int or not 400 <= http_status <= 599:
            raise ValueError()
    except (ValueError, UnicodeDecodeError) as exc:
        raise ChatError("media_worker_failed", 413 if status != 0 else 502) from exc
    raise ChatError(code, http_status)


async def validate(path: Path, mime: str, name: str) -> str:
    """Validate one trusted staging path under a hard 30s/512MiB/20CPU-second budget."""
    return await _run_worker({"path": str(Path(path).absolute()), "mime": mime, "name": name})


if __name__ == "__main__":
    if sys.argv[1:] != ["--worker"]:
        raise SystemExit(2)
    raise SystemExit(_worker())
