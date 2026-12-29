# Offline speaker intervals (sherpa-onnx)

This optional helper implements the worker's external diarization command. It
uses local CPU inference, creates anonymous labels in first-appearance order,
and sends no recording or transcript to a service. It expects the worker's
16 kHz, mono, PCM16 WAV and writes `{ "segments": [{ "start_ms": 0,
"end_ms": 1000, "speaker": "Speaker 1" }] }`. Labels do not identify people.

## Verified installation on this Windows host (2026-10-29)

- Python 3.14.7 x64 virtual environment:
  `F:\VoxCallData\diarization\venv`
- `sherpa-onnx==2.0.1`, `sherpa-onnx-core==2.0.1`, `numpy==2.3.4`
- CPU provider, two embedding threads, pyannote segmentation window shift 0.1,
  automatic speaker count with cluster threshold 0.7. The threshold is an
  estimate, not a guarantee of the speaker count.
- The two model files and the virtual environment stay outside Git under
  `F:\VoxCallData\diarization`. No Hugging Face login/token is used.

Official model files downloaded from the public sherpa-onnx GitHub releases:

| Asset | Bytes | SHA-256 | License |
| --- | ---: | --- | --- |
| [Pyannote segmentation 3.0 archive](https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2) | 6,958,444 | `24615ee884c897d9d2ba09bb4d30da6bb1b15e685065962db5b02e76e4996488` | MIT; included `LICENSE`, CNRS 2022 |
| Extracted `model.onnx` | 5,992,913 | `220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079` | MIT |
| [English VoxCeleb CAMPPlus embedding](https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx) | 29,596,978 | `357a834f702b80161e5b981182c038e18553c1f2ca752ed6cec2052365d4129b` | [3D-Speaker Apache-2.0](https://github.com/modelscope/3D-Speaker#license) |

The segmentation archive's `README.md` names the original
`pyannote/segmentation-3.0` source; the [sherpa-onnx model guide](https://k2-fsa.github.io/sherpa/onnx/speaker-diarization/models.html)
documents this public conversion. [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)
itself is Apache-2.0. The original Hugging Face model is gated, but the official
sherpa-onnx release archive above is publicly downloadable and contains the MIT
license. No model binary is committed to this repository.

## Worker command

Use this array as the worker's `diarization_command` (with these exact literal
`{audio}` and `{output}` substitutions):

```json
[
  "F:\\VoxCallData\\diarization\\venv\\Scripts\\python.exe",
  "F:\\Vox-Automation\\desktop-worker\\diarization\\sherpa_helper.py",
  "--audio", "{audio}",
  "--output", "{output}",
  "--model-dir", "F:\\VoxCallData\\diarization"
]
```

The helper checks both model SHA-256 values on each run, validates the WAV and
every returned interval, and writes JSON atomically. It rejects recordings
longer than two hours to bound memory use. Any error exits nonzero without
writing intervals; with the worker's default `require_diarization: false`,
the existing pipeline retains `Unknown speaker` and records a warning. This
helper is optional until the worker configuration explicitly supplies it with
`--diarization-python`, `--diarization-script`, and
`--diarization-model-dir`. Keep the default `--no-require-diarization` if a
diarizer failure should preserve the full transcript with unknown labels.

## Focused checks

```powershell
& 'F:\VoxCallData\diarization\venv\Scripts\python.exe' -m unittest discover `
  -s 'F:\Vox-Automation\desktop-worker\diarization' -p 'test_*.py' -v
& 'F:\VoxCallData\diarization\venv\Scripts\python.exe' `
  'F:\Vox-Automation\desktop-worker\diarization\sherpa_helper.py' `
  --audio 'F:\VoxCallData\diarization\jfk.wav' `
  --output 'F:\VoxCallData\diarization\jfk-diarization.json' `
  --model-dir 'F:\VoxCallData\diarization'
```

The only real audio used in smoke testing was the public
[`whisper.cpp` JFK sample](https://github.com/ggml-org/whisper.cpp/blob/master/samples/jfk.wav):
352,078 bytes, SHA-256
`59dfb9a4acb36fe2a2affc14bacbee2920ff435cb13cc314a08c13f66ba7860e`.
On this host, 11.0 seconds of audio completed in about 2.2 seconds and returned
four intervals, all `Speaker 1`. The worker's `_diarize` integration mapped a
single full-length JFK ASR segment to `Speaker 1` with no warning. This checks
one-speaker behavior only; it does not establish multi-speaker accuracy or
performance on long/private calls.
