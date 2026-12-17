#!/usr/bin/env python3
"""Tests for scripts/check_focus_trace.py (#511 recheck 19)."""
import os
import subprocess
import sys
import tempfile
import unittest
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "check_focus_trace.py")


def apk(d, name, dexes):
    path = os.path.join(d, name)
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("AndroidManifest.xml", b"\x03\x00")
        for n, data in dexes.items():
            z.writestr(n, data)
    return path


def run(*args):
    p = subprocess.run([sys.executable, SCRIPT] + list(args), capture_output=True, text=True)
    return p.returncode, p.stdout + p.stderr


class CheckFocusTraceTest(unittest.TestCase):
    def setUp(self):
        self.d = tempfile.mkdtemp()
        self.clean = apk(self.d, "release.apk", {"classes.dex": b"dex\n035\x00 Launcher HomeScreen", "classes2.dex": b"dex\n035\x00 other"})
        self.traced = apk(self.d, "r8debug.apk", {"classes.dex": b"dex\n035\x00 x", "classes2.dex": b"dex\n035\x00 ReflowFocus t= park "})

    def test_clean_release_and_traced_debug_pass(self):
        code, out = run("--release", self.clean, "--traced", self.traced)
        self.assertEqual(0, code, out)
        self.assertIn("ok release", out)
        self.assertIn("ok traced", out)

    def test_tag_in_any_release_dex_fails(self):
        code, out = run("--release", self.traced)
        self.assertEqual(1, code, out)
        self.assertIn("classes2.dex has 'ReflowFocus'", out)

    def test_trace_message_text_in_release_fails_without_the_tag(self):
        leaky = apk(self.d, "leaky.apk", {"classes.dex": b"dex\n035\x00 unpark  -> "})
        code, out = run("--release", leaky)
        self.assertEqual(1, code, out)
        self.assertIn("'unpark '", out)

    def test_traced_build_without_the_trace_fails(self):
        code, out = run("--traced", self.clean)
        self.assertEqual(1, code, out)
        self.assertIn("FAIL traced", out)

    def test_missing_apk_or_no_dex_is_an_error(self):
        self.assertEqual(2, run("--release", os.path.join(self.d, "nope.apk"))[0])
        nodex = apk(self.d, "nodex.apk", {})
        code, out = run("--release", nodex)
        self.assertNotEqual(0, code, out)

    def test_bad_arguments(self):
        self.assertEqual(2, run("--release")[0])


if __name__ == "__main__":
    unittest.main()
