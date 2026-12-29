"""Offline recovery format tests. Run with tools/flash-recovery-requirements.txt installed."""
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

SPEC = importlib.util.spec_from_file_location("flash_recovery", Path(__file__).parents[1] / "tools/flash-recovery.py")
RECOVERY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RECOVERY)


@unittest.skipUnless(importlib.util.find_spec("cryptography"), "Install the optional desktop recovery requirements")
class FlashRecoveryTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.password = "offline recovery fixture password"

    def fixture(self, content=b"portable fixture", checksum=None, name="payload/c000000/file"):
        manifest = {"format": "dev.voxvargr.flash-a-holic", "version": 1,
                    "device": {"fingerprint": "fixture"}, "failures": [],
                    "components": [{"id": "c000000", "path": "payload/c000000", "kind": "files", "label": "Fixture"}],
                    "entries": [{"path": name, "size": len(content), "sha256": checksum or hashlib.sha256(content).hexdigest()}]}
        zip_bytes = io.BytesIO()
        with zipfile.ZipFile(zip_bytes, "w", zipfile.ZIP_STORED) as archive:
            archive.writestr("manifest.json", json.dumps(manifest))
            archive.writestr(name, content)
        return self.encrypt(zip_bytes.getvalue())

    def encrypt(self, plaintext):
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
        salt, base = os.urandom(16), os.urandom(12)
        header = RECOVERY.MAGIC + struct.pack(">I", RECOVERY.ITERATIONS) + salt + base
        aes = AESGCM(hashlib.pbkdf2_hmac("sha256", self.password.encode(), salt, RECOVERY.ITERATIONS, 32))
        source = self.root / "backup.vfa"
        with source.open("wb") as out:
            out.write(header)
            chunks = [plaintext[i:i + RECOVERY.FRAME] for i in range(0, len(plaintext), RECOVERY.FRAME)] + [b""]
            for seq, chunk in enumerate(chunks):
                nonce = bytearray(base)
                for index, value in enumerate(seq.to_bytes(8, "big")):
                    nonce[index + 4] ^= value
                out.write(struct.pack(">I", len(chunk)))
                out.write(aes.encrypt(bytes(nonce), chunk, header + struct.pack(">QI", seq, len(chunk))))
        return source

    def test_multiframe_verified_extraction(self):
        content = os.urandom(RECOVERY.FRAME + 313)
        source = self.fixture(content)
        target = self.root / "extracted"
        result = RECOVERY.verify(source, self.password, target)
        self.assertEqual(1, len(result["components"]))
        self.assertEqual(content, (target / "payload/c000000/file").read_bytes())

    def test_wrong_password_creates_no_output(self):
        source = self.fixture()
        target = self.root / "extracted"
        with self.assertRaises(Exception):
            RECOVERY.verify(source, "wrong", target)
        self.assertFalse(target.exists())

    def test_changed_ciphertext_and_truncation_are_rejected(self):
        source = self.fixture()
        original = source.read_bytes()
        for invalid in (original[:-1], original[:-1] + bytes([original[-1] ^ 1]), original + b"extra"):
            source.write_bytes(invalid)
            with self.assertRaises(Exception):
                RECOVERY.verify(source, self.password)

    def test_declared_checksum_must_match(self):
        source = self.fixture(checksum="0" * 64)
        with self.assertRaises(ValueError):
            RECOVERY.verify(source, self.password)

    def test_traversal_is_refused_before_output(self):
        source = self.fixture(name="payload/../escaped")
        target = self.root / "extracted"
        with self.assertRaises(ValueError):
            RECOVERY.verify(source, self.password, target)
        self.assertFalse(target.exists())

    def test_existing_directory_is_never_overwritten(self):
        source = self.fixture()
        target = self.root / "extracted"
        target.mkdir()
        (target / "keep").write_text("preserve")
        with self.assertRaises(ValueError):
            RECOVERY.verify(source, self.password, target)
        self.assertEqual("preserve", (target / "keep").read_text())

    def test_nonportable_paths_rejected(self):
        for name in ("a/../b", "/absolute", "C:stream", "a\\b", "CON", "a/NUL.txt", "a/file.", "a/file ", "a//b"):
            with self.assertRaises(ValueError, msg=name):
                RECOVERY.safe_name(name)

    def test_unicode_paths_are_preserved(self):
        self.assertEqual(["payload", "安全", "file"], RECOVERY.safe_name("payload/安全/file"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
