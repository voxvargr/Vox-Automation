"""Offline sherpa-onnx speaker intervals for the Vox call worker.

The parent worker supplies a 16 kHz mono PCM16 WAV. This process receives only
local paths and writes no audio, text, or model data to a network service.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import sys
import wave
from pathlib import Path


SEGMENTATION_NAME = "sherpa-onnx-pyannote-segmentation-3-0/model.onnx"
EMBEDDING_NAME = "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
MODEL_SHA256 = {
    SEGMENTATION_NAME: "220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079",
    EMBEDDING_NAME: "357a834f702b80161e5b981182c038e18553c1f2ca752ed6cec2052365d4129b",
}
SAMPLE_RATE = 16000
MAX_DURATION_SECONDS = 7200
MAX_INTERVALS = 100000


class DiarizationError(Exception):
    pass


def _verified_model(model_dir: Path, name: str) -> Path:
    path = model_dir / name
    if not path.is_file():
        raise DiarizationError("Required local model missing")
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    if digest.hexdigest() != MODEL_SHA256[name]:
        raise DiarizationError("Local model checksum mismatch")
    return path


def _read_audio(path: Path):
    import numpy as np

    try:
        with wave.open(str(path), "rb") as source:
            frames = source.getnframes()
            if (source.getnchannels() != 1 or source.getsampwidth() != 2 or
                    source.getframerate() != SAMPLE_RATE or source.getcomptype() != "NONE" or
                    not 0 < frames <= SAMPLE_RATE * MAX_DURATION_SECONDS):
                raise DiarizationError("Expected bounded 16 kHz mono PCM16 WAV")
            raw = source.readframes(frames)
            if len(raw) != frames * 2:
                raise DiarizationError("Truncated WAV")
    except (OSError, EOFError, wave.Error) as error:
        raise DiarizationError("Invalid WAV") from error
    samples = np.frombuffer(raw, dtype="<i2").astype(np.float32)
    samples /= 32768.0
    return samples, frames * 1000 / SAMPLE_RATE


def _normalize(raw_segments, duration_ms: float) -> list[dict]:
    """Validate numeric model IDs and assign stable labels by first appearance."""
    validated = []
    for item in raw_segments:
        start, end, speaker = item.start, item.end, item.speaker
        if (not isinstance(start, (float, int)) or not isinstance(end, (float, int)) or
                not math.isfinite(start) or not math.isfinite(end) or
                isinstance(speaker, bool) or not isinstance(speaker, int) or speaker < 0 or
                start < 0 or end <= start or end * 1000 > duration_ms + 100):
            raise DiarizationError("Invalid model interval")
        start_ms = max(0, round(start * 1000))
        end_ms = min(round(duration_ms), round(end * 1000))
        if end_ms <= start_ms:
            raise DiarizationError("Invalid rounded interval")
        validated.append((start_ms, end_ms, speaker))
        if len(validated) > MAX_INTERVALS:
            raise DiarizationError("Too many model intervals")
    if not validated:
        raise DiarizationError("No speaker intervals returned")
    validated.sort(key=lambda item: (item[0], item[1], item[2]))
    labels: dict[int, str] = {}
    result = []
    for start_ms, end_ms, speaker in validated:
        if speaker not in labels:
            labels[speaker] = f"Speaker {len(labels) + 1}"
        result.append({"start_ms": start_ms, "end_ms": end_ms, "speaker": labels[speaker]})
    return result


def diarize(audio: Path, model_dir: Path) -> list[dict]:
    import sherpa_onnx

    segmentation = _verified_model(model_dir, SEGMENTATION_NAME)
    embedding = _verified_model(model_dir, EMBEDDING_NAME)
    samples, duration_ms = _read_audio(audio)
    config = sherpa_onnx.OfflineSpeakerDiarizationConfig(
        segmentation=sherpa_onnx.OfflineSpeakerSegmentationModelConfig(
            pyannote=sherpa_onnx.OfflineSpeakerSegmentationPyannoteModelConfig(
                model=str(segmentation), window_shift_ratio=0.1)),
        embedding=sherpa_onnx.SpeakerEmbeddingExtractorConfig(
            model=str(embedding), num_threads=2, provider="cpu"),
        clustering=sherpa_onnx.FastClusteringConfig(num_clusters=-1, threshold=0.7),
        min_duration_on=0.3,
        min_duration_off=0.5,
    )
    if not config.validate():
        raise DiarizationError("Invalid local model configuration")
    model = sherpa_onnx.OfflineSpeakerDiarization(config)
    if model.sample_rate != SAMPLE_RATE:
        raise DiarizationError("Unexpected model sample rate")
    return _normalize(model.process(samples).sort_by_start_time(), duration_ms)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Write offline speaker intervals as JSON")
    parser.add_argument("--audio", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--model-dir", type=Path, required=True)
    args = parser.parse_args(argv)
    output = args.output
    try:
        protected = {args.audio.resolve()} | {
            (args.model_dir / name).resolve() for name in MODEL_SHA256
        }
        if output.resolve() in protected:
            raise DiarizationError("Output path overlaps an input")
        output.unlink(missing_ok=True)
        segments = diarize(args.audio, args.model_dir)
        payload = json.dumps({"segments": segments}, separators=(",", ":"), ensure_ascii=True).encode("ascii")
        temporary = output.with_name(output.name + ".tmp")
        with temporary.open("xb") as target:
            target.write(payload)
            target.flush()
            os.fsync(target.fileno())
        temporary.replace(output)
        return 0
    except Exception:
        # Do not print paths or native exception text: those may contain private data.
        print("Offline diarization failed", file=sys.stderr)
        try:
            output.with_name(output.name + ".tmp").unlink(missing_ok=True)
        except OSError:
            pass
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
