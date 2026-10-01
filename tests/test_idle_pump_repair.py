#!/usr/bin/env python3
"""Host-only regression tests. Requires JDK 17+, Python 3, and a POSIX sh.

Compiles the production command/policy helper and executes its actual generated
shell command against temporary files. Never invokes su, ADB, or phone hardware.
Run from the repository root: python3 tests/test_idle_pump_repair.py
"""
from pathlib import Path
import shlex
import subprocess
import tempfile
import unittest
import os
from host_tools import java_tool, posix_shell

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / "app/src/main/java/dev/voxvargr/automation"


class IdlePumpRepairTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.sh = posix_shell()
        cls.build = tempfile.TemporaryDirectory(prefix="vox-pump-classes-")
        subprocess.run([
            java_tool("javac"), "--release", "17", "-d", cls.build.name,
            str(JAVA / "IdlePumpRepair.java"),
            str(ROOT / "tests/IdlePumpRepairHarness.java"),
        ], check=True, timeout=30)
        cls.entry = [java_tool("java"), "-cp", cls.build.name,
                     "dev.voxvargr.automation.IdlePumpRepairHarness"]
        cls.command = subprocess.check_output(cls.entry, text=True, timeout=10)

    @classmethod
    def tearDownClass(cls):
        cls.build.cleanup()

    def setUp(self):
        # Exercise shell quoting, including spaces and a literal apostrophe.
        self.temp = tempfile.TemporaryDirectory(prefix="vox pump 'nodes ")
        self.addCleanup(self.temp.cleanup)
        self.nodes = Path(self.temp.name)
        self.enable = self.nodes / "enable"
        self.speed = self.nodes / "speed"
        self.shell = self.command
        for node in (self.enable, self.speed):
            self.shell = self.shell.replace(
                "/proc/driver/micropump/" + node.name,
                shlex.quote(node.as_posix()),
            )

    def write_state(self, enabled="0", speed="0"):
        self.enable.write_text(enabled + "\n")
        self.speed.write_text(speed + "\n")
        # A fixed past timestamp makes accidental no-op writes observable.
        for node in (self.enable, self.speed):
            os.utime(node, ns=(1_000_000_000, 1_000_000_000))

    def snapshot(self):
        return [(p.read_bytes(), p.stat().st_mtime_ns) for p in (self.enable, self.speed)]

    def run_shell(self, prefix=""):
        return subprocess.run([self.sh, "-c", prefix + self.shell],
                              capture_output=True, text=True, timeout=5)

    def test_policy_and_invalid_minimum(self):
        output = subprocess.check_output(self.entry + ["policy"], text=True, timeout=10)
        self.assertIn("229 policy/input checks passed", output)

    def test_stopped_pump_is_repaired(self):
        self.write_state()
        result = self.run_shell()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "vox-idle-pump-repaired")
        self.assertEqual(self.enable.read_text().strip(), "1")
        self.assertEqual(self.speed.read_text().strip(), "30")

    def test_low_speed_is_repaired_without_rewriting_enable(self):
        self.write_state("1", "29")
        before = self.snapshot()
        result = self.run_shell()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.snapshot()[0], before[0])
        self.assertEqual(self.speed.read_text().strip(), "30")

    def test_healthy_and_higher_speeds_are_not_written(self):
        for speed in ("30", "60", "90", "100"):
            with self.subTest(speed=speed):
                self.write_state("1", speed)
                before = self.snapshot()
                result = self.run_shell()
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(result.stdout.strip(), "vox-idle-pump-ok")
                self.assertEqual(self.snapshot(), before)

    def test_restart_preserves_existing_speed(self):
        for speed in ("30", "90"):
            with self.subTest(speed=speed):
                self.write_state("0", speed)
                before = self.snapshot()
                result = self.run_shell()
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(self.enable.read_text().strip(), "1")
                self.assertEqual(self.snapshot()[1], before[1])

    def test_invalid_readings_fail_without_writing(self):
        cases = [("", "30"), ("2", "30"), ("unknown", "30"), ("-1", "30"),
                 ("0", ""), ("0", "unknown"), ("0", "-1"), ("0", "101"),
                 ("0", "999999999999999999999"), ("0", "30; echo bad")]
        for enabled, speed in cases:
            with self.subTest(enabled=enabled, speed=speed):
                self.write_state(enabled, speed)
                before = self.snapshot()
                result = self.run_shell()
                self.assertNotEqual(result.returncode, 0)
                self.assertNotIn("vox-idle-pump-repaired", result.stdout)
                self.assertEqual(self.snapshot(), before)

    def test_missing_nodes_fail_without_creating_them(self):
        for missing in (self.enable, self.speed):
            with self.subTest(missing=missing.name):
                self.write_state()
                missing.unlink()
                result = self.run_shell()
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse(missing.exists())

    def test_write_failure_does_not_report_success_or_enable_pump(self):
        self.write_state()
        result = self.run_shell("echo() { return 1; }; ")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.enable.read_text().strip(), "0")
        self.assertNotIn("vox-idle-pump-repaired", result.stdout)

    def test_readback_mismatch_does_not_report_success(self):
        self.write_state("0", "30")
        # Emulate a driver continuing to report disabled after accepting a write.
        prefix = 'cat() { case "$1" in */enable) printf "0\\n";; *) printf "30\\n";; esac; }; '
        result = self.run_shell(prefix)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("did not persist", result.stderr)
        self.assertNotIn("vox-idle-pump-repaired", result.stdout)

    def test_second_check_is_read_only(self):
        self.write_state()
        self.assertEqual(self.run_shell().returncode, 0)
        before = self.snapshot()
        self.assertEqual(self.run_shell().stdout.strip(), "vox-idle-pump-ok")
        self.assertEqual(self.snapshot(), before)

    def test_command_does_not_touch_other_controls(self):
        for forbidden in ("/sys/kernel/fan", "settings ", "setprop ", "wake_lock", "chmod "):
            self.assertNotIn(forbidden, self.command)


if __name__ == "__main__":
    unittest.main(verbosity=2)
