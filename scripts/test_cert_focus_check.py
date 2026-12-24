#!/usr/bin/env python3
"""Tests for scripts/cert_focus_check.py (recheck 21 slice 1 emulator check). No emulator, no clock."""
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "cert_focus_check.py"


def dump(*nodes):
    return '<?xml version="1.0"?><hierarchy rotation="0">' + "".join(nodes) + "</hierarchy>"


def node(text="", focused="false", desc="", inner=""):
    return f'<node text="{text}" content-desc="{desc}" focused="{focused}">{inner}</node>'


class CertFocusCheck(unittest.TestCase):
    def run_check(self, xml, expected, others=("Trust", "Trust certificate", "Don't trust", "Cancel", "Forget")):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "dump.xml"
            p.write_text(xml)
            return subprocess.run([sys.executable, str(SCRIPT), str(p), expected, *others], capture_output=True, text=True)

    def test_focused_button_passes(self):
        r = self.run_check(dump(node("Don't trust", "true"), node("Trust certificate")), "Don't trust")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_focused_child_of_the_button_passes(self):
        r = self.run_check(dump(node("", "false", inner=node("Cancel", "true"))), "Cancel")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_focused_wrapper_around_the_button_passes(self):
        r = self.run_check(dump(node("", "true", inner=node("Don't trust"))), "Don't trust")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_nothing_focused_fails(self):
        r = self.run_check(dump(node("Don't trust"), node("Trust certificate")), "Don't trust")
        self.assertEqual(1, r.returncode)
        self.assertIn("nothing", r.stdout)

    def test_other_button_focused_fails(self):
        r = self.run_check(dump(node("Cancel"), node("Forget", "true")), "Cancel")
        self.assertEqual(1, r.returncode)

    def test_focused_window_holding_both_buttons_fails(self):
        r = self.run_check(dump(node("", "true", inner=node("Trust this certificate?") + node("Don't trust") + node("Trust certificate"))), "Don't trust")
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)

    def test_focused_unlabelled_text_inside_the_button_passes(self):
        r = self.run_check(dump(node("Don't trust", "false", inner=node("", "true")) + node("Trust certificate")), "Don't trust")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def touch(self, text):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "window.txt"
            p.write_text(text)
            return subprocess.run([sys.executable, str(SCRIPT), "--touch-mode", str(p)], capture_output=True, text=True).returncode

    def test_touch_mode_true_passes(self):
        self.assertEqual(0, self.touch("  mInTouchMode=true mLastTouchMode=true\n"))

    def test_touch_mode_false_fails(self):
        self.assertEqual(1, self.touch("  mInTouchMode=false\n"))

    def test_touch_mode_missing_fails(self):
        self.assertEqual(1, self.touch("WINDOW MANAGER\n"))

    def test_touch_mode_mixed_fails(self):
        self.assertEqual(1, self.touch("mInTouchMode=true\nmInTouchMode=false\n"))

    def test_usage_error(self):
        r = subprocess.run([sys.executable, str(SCRIPT)], capture_output=True, text=True)
        self.assertEqual(2, r.returncode)


if __name__ == "__main__":
    unittest.main()
