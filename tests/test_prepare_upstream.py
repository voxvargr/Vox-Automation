#!/usr/bin/env python3
"""Host-only regression tests for complete, provenance-bound native source refresh."""
import base64
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest import mock


SPEC = importlib.util.spec_from_file_location(
    "prepare_upstream", Path(__file__).resolve().parents[1] / "native/prepare_upstream.py")
PREPARE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PREPARE)
SUM = "h1:" + base64.b64encode(bytes(range(32))).decode("ascii")
OTHER_SUM = "h1:" + base64.b64encode(bytes(reversed(range(32)))).decode("ascii")


class PrepareUpstreamTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="vox-upstream-test-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        self.native = self.root / "native"
        self.native.mkdir()
        self.source = self.root / "authenticated-module"
        self.source.mkdir()
        (self.source / "go.mod").write_text("module tailscale.com\n\ngo 1.27.0\n")
        (self.source / "current.go").write_text("package current\n")
        self.target = self.native / "upstream/tailscale"

    def prepare(self, version="v1.104.7", module_sum=SUM, source=None, native_root=None):
        return PREPARE.prepare_upstream(source or self.source, version, module_sum,
                                        native_root=native_root or self.native)

    def leftovers(self):
        return [p.name for p in self.target.parent.iterdir() if p.name != "tailscale"]

    def test_first_copy_records_provenance_and_is_writable(self):
        (self.source / "current.go").chmod(0o444)
        self.addCleanup((self.source / "current.go").chmod, 0o666)
        self.assertTrue(self.prepare())
        marker = json.loads((self.target / PREPARE.MARKER).read_text())
        self.assertEqual((marker["version"], marker["sum"]), ("v1.104.7", SUM))
        (self.target / "current.go").write_text("package patched\n")
        self.assertEqual(self.leftovers(), [])

    def test_version_change_removes_obsolete_upstream_files(self):
        self.prepare("v1.104.2")
        (self.target / "removed-upstream.go").write_text("old version only")
        self.assertTrue(self.prepare())
        self.assertFalse((self.target / "removed-upstream.go").exists())
        self.assertTrue((self.target / "current.go").exists())
        self.assertEqual(self.leftovers(), [])

    def test_same_provenance_reuses_local_patched_files(self):
        self.prepare()
        (self.target / "current.go").write_text("package patched\n")
        with mock.patch.object(PREPARE.shutil, "copytree", side_effect=AssertionError("unexpected copy")):
            self.assertFalse(self.prepare())
        self.assertEqual((self.target / "current.go").read_text(), "package patched\n")

    def test_changed_sum_or_go_mod_refreshes_same_version(self):
        self.prepare()
        (self.target / "old.go").write_text("stale")
        self.assertTrue(self.prepare(module_sum=OTHER_SUM))
        self.assertFalse((self.target / "old.go").exists())
        (self.source / "go.mod").write_text("module tailscale.com\n\ngo 1.27.4\n")
        self.assertTrue(self.prepare(module_sum=OTHER_SUM))
        self.assertIn("1.27.4", (self.target / "go.mod").read_text())

    def test_legacy_tree_without_marker_is_refreshed(self):
        self.target.mkdir(parents=True)
        (self.target / "stale.go").write_text("legacy")
        self.assertTrue(self.prepare())
        self.assertFalse((self.target / "stale.go").exists())

    def test_partial_copy_failure_preserves_previous_tree(self):
        self.prepare("v1.104.2")
        old_marker = (self.target / PREPARE.MARKER).read_bytes()
        def fail_copy(source, stage):
            stage.mkdir()
            (stage / "partial.go").write_text("incomplete")
            raise OSError("simulated disk full")
        with mock.patch.object(PREPARE.shutil, "copytree", side_effect=fail_copy):
            with self.assertRaisesRegex(OSError, "disk full"):
                self.prepare()
        self.assertEqual((self.target / PREPARE.MARKER).read_bytes(), old_marker)
        self.assertTrue((self.target / "current.go").exists())
        self.assertEqual(self.leftovers(), [])

    def test_failed_activation_restores_previous_tree(self):
        self.prepare("v1.104.2")
        old_marker = (self.target / PREPARE.MARKER).read_bytes()
        replace = os.replace
        def fail_activation(source, target):
            if source.name.startswith(".tailscale-stage-"):
                raise OSError("simulated rename failure")
            replace(source, target)
        with mock.patch.object(PREPARE.os, "replace", side_effect=fail_activation):
            with self.assertRaisesRegex(OSError, "rename failure"):
                self.prepare()
        self.assertEqual((self.target / PREPARE.MARKER).read_bytes(), old_marker)
        self.assertEqual(self.leftovers(), [])

    def test_invalid_metadata_and_paths_are_rejected(self):
        for kwargs in ({"version": "v1.104.7-beta"}, {"module_sum": "bad"},
                       {"module_sum": "h1:AA=="}, {"source": Path("relative")},
                       {"source": self.source / "../authenticated-module"},
                       {"source": self.native}, {"source": self.target}):
            with self.subTest(kwargs=kwargs), self.assertRaises((ValueError, OSError)):
                self.prepare(**kwargs)
        self.assertFalse(self.target.exists())

    def test_wrong_module_is_rejected(self):
        (self.source / "go.mod").write_text("module example.com/wrong\n")
        with self.assertRaisesRegex(ValueError, "not a tailscale.com"):
            self.prepare()
        self.assertFalse(self.target.exists())

    def symlink(self, link, target, directory=True):
        try:
            link.symlink_to(target, target_is_directory=directory)
        except OSError as error:
            self.skipTest(f"Host cannot create symlinks: {error}")

    def test_linked_target_and_parent_are_rejected(self):
        outside = self.root / "outside"
        outside.mkdir()
        (outside / "keep").write_text("must survive")
        self.target.parent.mkdir()
        self.symlink(self.target, outside)
        with self.assertRaisesRegex(ValueError, "linked"):
            self.prepare()
        self.target.unlink()
        self.target.parent.rmdir()
        self.symlink(self.target.parent, outside)
        with self.assertRaisesRegex(ValueError, "linked"):
            self.prepare()
        self.assertEqual((outside / "keep").read_text(), "must survive")

    def test_linked_source_entry_is_rejected(self):
        outside = self.root / "private.txt"
        outside.write_text("must not copy")
        self.symlink(self.source / "linked.txt", outside, directory=False)
        with self.assertRaisesRegex(ValueError, "linked"):
            self.prepare()
        self.assertFalse(self.target.exists())

    @unittest.skipUnless(os.name == "nt", "Windows junction test")
    def test_windows_junction_target_and_parent_are_rejected(self):
        outside = self.root / "outside"
        outside.mkdir()
        (outside / "keep").write_text("must survive")
        self.target.parent.mkdir()
        for link in (self.target, self.target.parent):
            if link == self.target.parent:
                link.rmdir()
            result = subprocess.run(["cmd", "/c", "mklink", "/J", str(link), str(outside)],
                                    capture_output=True, text=True, timeout=10)
            if result.returncode:
                self.skipTest("Host cannot create a Windows junction")
            try:
                with self.assertRaisesRegex(ValueError, "linked"):
                    self.prepare()
                with mock.patch.object(Path, "is_junction", None, create=True):
                    with self.assertRaisesRegex(ValueError, "linked"):
                        self.prepare()
                self.assertEqual((outside / "keep").read_text(), "must survive")
            finally:
                link.rmdir()  # Remove the junction itself; never traverse its target.


if __name__ == "__main__":
    unittest.main()
