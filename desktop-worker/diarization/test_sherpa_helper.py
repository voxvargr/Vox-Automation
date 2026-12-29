import json
import tempfile
import unittest
import wave
from pathlib import Path
from types import SimpleNamespace

from sherpa_helper import DiarizationError, _normalize, _read_audio, main


def interval(start, end, speaker):
    return SimpleNamespace(start=start, end=end, speaker=speaker)


class SherpaHelperTests(unittest.TestCase):
    def test_labels_follow_first_chronological_appearance(self):
        raw = [interval(3.0, 4.0, 8), interval(1.0, 2.0, 42), interval(4.0, 5.0, 42)]
        self.assertEqual(
            ["Speaker 1", "Speaker 2", "Speaker 1"],
            [item["speaker"] for item in _normalize(raw, 6000)],
        )

    def test_rejects_invalid_model_intervals(self):
        for bad in (interval(float("nan"), 1, 0), interval(0, 0, 0),
                    interval(0, 1, True), interval(0, 1, -1), interval(0, 7, 0)):
            with self.subTest(bad=bad), self.assertRaises(DiarizationError):
                _normalize([bad], 5000)
        with self.assertRaises(DiarizationError):
            _normalize([], 5000)

    def test_wav_rejects_wrong_format(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "wrong.wav"
            with wave.open(str(path), "wb") as target:
                target.setnchannels(2)
                target.setsampwidth(2)
                target.setframerate(16000)
                target.writeframes(b"\0" * 400)
            with self.assertRaises(DiarizationError):
                _read_audio(path)

    def test_failed_command_removes_stale_output(self):
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / "intervals.json"
            output.write_text(json.dumps({"segments": [{"speaker": "Speaker 1"}]}))
            code = main(["--audio", str(Path(temp) / "missing.wav"),
                         "--output", str(output), "--model-dir", temp])
            self.assertEqual(1, code)
            self.assertFalse(output.exists())

    def test_output_cannot_overwrite_input_audio(self):
        with tempfile.TemporaryDirectory() as temp:
            audio = Path(temp) / "audio.wav"
            audio.write_bytes(b"keep original")
            code = main(["--audio", str(audio), "--output", str(audio),
                         "--model-dir", temp])
            self.assertEqual(1, code)
            self.assertEqual(b"keep original", audio.read_bytes())


if __name__ == "__main__":
    unittest.main()
