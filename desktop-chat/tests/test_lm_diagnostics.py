from __future__ import annotations

from datetime import datetime, timedelta
import json
from pathlib import Path

import pytest

from vox_chat.diagnostics import (LogCursor, MAX_ERROR_BYTES, MAX_LOG_BYTES,
                                  classify_error, diagnostic, normalize_diagnostic)


MODEL = "inkling-2-mini-uncensored"
MODEL_PATH = r"F:\PrivateModels\Inkling-Q4.gguf"


def line(body: str, *, level: str = "DEBUG", when: datetime | None = None) -> str:
    stamp = (when or datetime.now()).strftime("%Y-%m-%d %H:%M:%S")
    return f"[{stamp}][{level}] {body}\n"


def log_path(root: Path, index: int = 1) -> Path:
    now = datetime.now()
    path = root / now.strftime("%Y-%m") / f"{now:%Y-%m-%d}.{index}.log"
    path.parent.mkdir(parents=True, exist_ok=True)
    return path


def append(path: Path, text: str) -> None:
    with path.open("ab") as stream:
        stream.write(text.encode())


def loading(path: str = MODEL_PATH) -> str:
    return line(f"0.00.162.736 I srv    load_model: loading model '{path}'")


def memory_warning() -> str:
    return line("0.00.947.687 W common_fit_params: failed to fit params to free device memory: n_gpu_layers already set by user to 18, abort")


def failed(model: str = MODEL) -> str:
    return line(f'Failed to load model "{model}". Error: Engine protocol startup was aborted.', level="ERROR")


@pytest.mark.parametrize("error,code", [
    ({"code": "out_of_memory", "message": "SECRET F:/private"}, "model_out_of_memory"),
    ({"message": "cudaMalloc failed with out of memory"}, "model_out_of_memory"),
    ({"code": "model_not_found"}, "model_not_found"),
    ({"message": "Unknown model selected"}, "model_not_found"),
    ({"type": "context_length_exceeded"}, "model_context_too_large"),
    ({"message": "Request exceeds the context window"}, "model_context_too_large"),
    ({"message": "Unsupported model architecture xyz"}, "model_architecture_unsupported"),
    ({"message": "Failed to load model 'PRIVATE_PATH'"}, "model_load_failed"),
    ({"message": "Engine protocol startup was aborted."}, "model_load_failed"),
    ({"message": "request timed out"}, "model_timeout"),
    ("Unable to proceed SECRET_TOKEN", "lmstudio_request_failed"),
])
def test_error_envelope_has_fixed_safe_templates(error, code):
    result = classify_error({"error": error, "choices": [{"message": "SECRET"}]}, MODEL,
                            runtime_state="rejected")
    assert result["code"] == code
    assert result["schema"] == 1 and result["source"] == "lmstudio"
    assert result["model"] == MODEL and result["runtime_state"] == "rejected"
    assert result["evidence"] == "response" and len(result["message"]) <= 400
    assert "SECRET" not in json.dumps(result) and "PRIVATE_PATH" not in json.dumps(result)


@pytest.mark.parametrize("value", [None, [], 4, True, {"error": {"message": []}},
    {"choices": [{"message": {"content": "out of memory"}}]},
    {"message": "out of memory", "choices": []},
    {"error": {"echo": {"message": "out of memory"}}}, b"not json", b"\xff",
    b"x" * (MAX_ERROR_BYTES + 1), b"[" * 2000 + b"]" * 2000])
def test_no_model_text_or_unbounded_error_body_is_classified(value):
    assert classify_error(value, MODEL)["code"] == "lmstudio_request_failed"


def test_error_bytes_direct_object_and_invalid_metadata_are_safe():
    assert classify_error(b'{"error":{"code":"model_not_found"}}', MODEL)["code"] == "model_not_found"
    assert classify_error({"message": "out of memory"}, MODEL)["code"] == "model_out_of_memory"
    for private_model in (r"F:\secret\model.gguf", "/home/private/model.gguf", "../secret", "model\nsecret", "x" * 201):
        result = diagnostic("unknown", private_model, runtime_state=[], source=[])
        assert result["model"] == "selected model"
        assert result["runtime_state"] == "unconfirmed" and result["evidence"] == "response"


@pytest.mark.parametrize("value", [None, {}, {"schema": True},
    {"schema": 1, "source": "lmstudio", "code": []},
    {"schema": 1, "source": "lmstudio", "code": "model_load_failed", "runtime_state": []},
    {"schema": 1, "source": "model", "code": "model_load_failed", "runtime_state": "completed"}])
def test_invalid_wire_diagnostic_is_rejected(value):
    assert normalize_diagnostic(value) is None


def test_wire_diagnostic_is_rebuilt_and_discards_untrusted_fields():
    result = normalize_diagnostic({**diagnostic("model_load_failed", MODEL),
        "message": "SECRET", "severity": "warning", "stage": "invented", "extra": "SECRET"})
    assert result == diagnostic("model_load_failed", MODEL)
    assert "SECRET" not in json.dumps(result)


def test_snapshot_never_replays_historical_errors(tmp_path):
    path = log_path(tmp_path)
    path.write_text(loading() + memory_warning() + failed())
    cursor = LogCursor(tmp_path, MODEL, [MODEL_PATH])
    assert cursor.read() is None
    append(path, line('Received request: POST to /v1/chat/completions with body [Sensitive]')
           + loading() + memory_warning())
    result = cursor.read()
    assert result["code"] == "model_memory_fit_failed" and result["severity"] == "warning"
    assert result["runtime_state"] == "unconfirmed" and result["evidence"] == "runtime_log"
    assert "18" not in result["message"] and "PrivateModels" not in json.dumps(result)
    assert cursor.read() is None
    append(path, failed())
    assert cursor.read()["code"] == "model_load_failed"


def test_exact_failed_model_is_a_diagnostic_without_authorizing_recovery(tmp_path):
    path = log_path(tmp_path)
    path.touch()
    cursor = LogCursor(tmp_path, MODEL, [])
    append(path, failed("other-model") + failed(MODEL + "-different"))
    assert cursor.read() is None
    append(path, failed())
    result = cursor.read()
    assert result["code"] == "model_load_failed" and result["runtime_state"] == "unconfirmed"


def test_scope_and_post_boundaries_prevent_unrelated_warnings(tmp_path):
    path = log_path(tmp_path)
    path.touch()
    cursor = LogCursor(tmp_path, MODEL, [MODEL_PATH])
    append(path, memory_warning() + loading(MODEL_PATH + ".other") + memory_warning())
    assert cursor.read() is None
    append(path, loading() + line('Received request: POST to /v1/chat/completions with body [Sensitive]')
           + memory_warning())
    assert cursor.read() is None
    append(path, loading() + line('[other-model] CUDA out of memory', level="ERROR")
           + line('[inkling-2-mini-uncensored] Generated prediction: out of memory', level="INFO"))
    assert cursor.read() is None
    append(path, line('[inkling-2-mini-uncensored] CUDA out of memory', level="ERROR"))
    assert cursor.read()["code"] == "model_out_of_memory"


def test_current_day_log_created_after_snapshot_and_warning_priority(tmp_path):
    cursor = LogCursor(tmp_path, MODEL, [MODEL_PATH])
    path = log_path(tmp_path)
    append(path, loading() + memory_warning()
           + line("0.01 W load: special_eos_id is not in special_eog_ids - tokenizer config may be incorrect")
           + failed())
    result = cursor.read()
    assert result["code"] == "model_load_failed" and result["severity"] == "error"


def test_exact_path_binding_allows_tokenizer_warning(tmp_path):
    path = log_path(tmp_path)
    path.touch()
    cursor = LogCursor(tmp_path, MODEL, [MODEL_PATH])
    append(path, loading(MODEL_PATH.replace("\\", "/").lower())
           + line("0.01 W load: special_eos_id is not in special_eog_ids - tokenizer config may be incorrect"))
    result = cursor.read()
    assert result["code"] == "model_tokenizer_warning"
    assert result["runtime_state"] == "unconfirmed" and result["severity"] == "warning"


def test_partial_lines_and_baseline_partial_are_not_replayed(tmp_path):
    path = log_path(tmp_path)
    path.write_bytes(failed().encode()[:-1])
    cursor = LogCursor(tmp_path, MODEL, [])
    append(path, "\n")
    assert cursor.read() is None
    text = failed()
    append(path, text[:20])
    assert cursor.read() is None
    append(path, text[20:])
    assert cursor.read()["code"] == "model_load_failed"


@pytest.mark.parametrize("replacement", [False, True])
def test_truncated_or_replaced_log_is_baselined_without_history(tmp_path, replacement):
    path = log_path(tmp_path)
    path.write_text("x" * 1000)
    cursor = LogCursor(tmp_path, MODEL, [MODEL_PATH])
    if replacement:
        path.unlink()
    path.write_text(failed())
    assert cursor.read() is None
    append(path, failed())
    assert cursor.read()["code"] == "model_load_failed"


def test_same_size_log_rewrite_is_detected_by_anchor(tmp_path):
    path = log_path(tmp_path)
    path.write_text("x" * 1000 + "\n")
    cursor = LogCursor(tmp_path, MODEL, [])
    path.write_text("y" * 1000 + "\n" + failed())
    assert cursor.read() is None


def test_stale_timestamp_and_ordinary_error_label_are_ignored(tmp_path):
    path = log_path(tmp_path)
    path.touch()
    cursor = LogCursor(tmp_path, MODEL, [MODEL_PATH])
    old = datetime.now() - timedelta(days=1)
    append(path, line(f'Failed to load model "{MODEL}". Error: out of memory', level="ERROR", when=old)
           + line("GPU Configuration: Strict GPU VRAM cap is OFF", level="ERROR")
           + "[not a date][ERROR] Failed to load model\n")
    assert cursor.read() is None


def test_log_read_budget_and_oversized_or_invalid_lines(tmp_path):
    path = log_path(tmp_path)
    path.touch()
    cursor = LogCursor(tmp_path, MODEL, [MODEL_PATH])
    append(path, loading() + "x" * 9000 + "\n" + memory_warning())
    assert cursor.read() is None
    with path.open("ab") as stream:
        stream.write(b"\xff\n" + b"x" * MAX_LOG_BYTES + b"\n" + failed().encode())
    assert cursor.read() is None
    assert cursor.remaining == 0
    assert cursor.read() is None


def test_only_current_day_last_two_files_are_observed(tmp_path):
    paths = [log_path(tmp_path, i) for i in (1, 2, 3)]
    for path in paths:
        path.touch()
    cursor = LogCursor(tmp_path, MODEL, [])
    append(paths[0], failed())
    assert cursor.read() is None
    append(paths[-1], failed())
    assert cursor.read()["code"] == "model_load_failed"


def test_missing_or_non_directory_log_root_is_quiet(tmp_path):
    assert LogCursor(tmp_path / "absent", MODEL, []).read() is None
    path = tmp_path / "file"
    path.touch()
    assert LogCursor(path, MODEL, []).read() is None
