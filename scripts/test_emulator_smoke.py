#!/usr/bin/env python3
"""Tests for scripts/emulator-smoke.sh's adb retry and failure labels (#391), with a fake `adb` on PATH.

No emulator, no real clock: SMOKE_SLEEP=0 and the retry's own 3 s pause is the only wait (kept short by
a fake `sleep`).
"""
import os
import shutil
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path

from pkg import PKG

SCRIPTS = Path(__file__).resolve().parent

FAKE_ADB = r'''#!/usr/bin/env bash
# Fake adb. FAIL_ON="<pattern>" makes calls whose args contain the pattern exit FAIL_CODE (default 255)
# the first FAIL_TIMES times (default 1; "always" = never recover).
echo "adb $*" >> "$FAKE_DIR/calls.txt"
args="$*"
if [ -n "${FAIL_ON:-}" ] && [[ "$args" == *"$FAIL_ON"* ]]; then
  n=$(cat "$FAKE_DIR/fails.txt" 2>/dev/null || echo 0)
  if [ "${FAIL_TIMES:-1}" = always ] || [ "$n" -lt "${FAIL_TIMES:-1}" ]; then
    echo $((n + 1)) > "$FAKE_DIR/fails.txt"
    exit "${FAIL_CODE:-255}"
  fi
fi
case "$args" in
  "get-state") echo device ;;
  install*) echo "Performing Streamed Install"; echo "Success" ;;
  *"am start"*) echo "Status: ok"; echo "TotalTime: 321"; echo "WaitTime: 340" ;;
  "logcat -d") cat "$FAKE_DIR/logcat.txt" ;;
  *"run-as"*"cat files/config"*) echo '{"x":"{data:monitors.summary}"}' ;;
  *"ps -A"*) echo "u0_a1 1 1 1 1 S PKG_HERE" | sed "s/PKG_HERE/$PKG/" ;;
esac
exit 0
'''


class EmulatorSmoke(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp, True)
        (self.tmp / "scripts").mkdir()
        for n in ("emulator-smoke.sh", "pkg.env"):
            shutil.copy(SCRIPTS / n, self.tmp / "scripts" / n)
        apk = self.tmp / "app/build/outputs/apk/debug"
        apk.mkdir(parents=True)
        (apk / "app-debug.apk").write_bytes(b"x")
        self.fake = self.tmp / "fake"
        self.fake.mkdir()
        bindir = self.tmp / "bin"
        bindir.mkdir()
        adb = bindir / "adb"
        adb.write_text(FAKE_ADB)
        adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
        sleep = bindir / "sleep"
        sleep.write_text("#!/bin/sh\nexit 0\n")
        sleep.chmod(sleep.stat().st_mode | stat.S_IEXEC)
        (self.fake / "logcat.txt").write_text("I/ActivityManager: Displayed everything fine\n")
        self.env = dict(os.environ, PATH=f"{bindir}:{os.environ['PATH']}", FAKE_DIR=str(self.fake),
                        PKG=PKG, SMOKE_SLEEP="0")

    def run_smoke(self, **extra):
        env = dict(self.env, **extra)
        return subprocess.run(["bash", "scripts/emulator-smoke.sh"], cwd=self.tmp, env=env,
                              capture_output=True, text=True, timeout=60)

    def calls(self):
        return (self.fake / "calls.txt").read_text().splitlines()

    def test_clean_run_passes_with_no_infra_noise(self):
        r = self.run_smoke()
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn("smoke OK", r.stdout)
        self.assertNotIn("INFRA", r.stderr)

    def test_one_dropped_logcat_is_retried_and_reported(self):
        # The #391 shape: three good starts, then the first adb call after the loop exits 255.
        r = self.run_smoke(FAIL_ON="logcat -d", FAIL_TIMES="1")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn("INFRA: 'adb logcat -d' exited 255 (try 1 of 3)", r.stderr)
        self.assertEqual(2, self.calls().count("adb logcat -d"))
        self.assertIn("adb wait-for-device", self.calls())

    def test_one_dropped_cold_start_is_retried(self):
        r = self.run_smoke(FAIL_ON="am start", FAIL_TIMES="1")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn("INFRA: 'cold_start' exited 255", r.stderr)

    def test_persistent_adb_loss_fails_as_infra_after_three_tries(self):
        r = self.run_smoke(FAIL_ON="logcat -d", FAIL_TIMES="always", FAIL_CODE="255")
        self.assertEqual(255, r.returncode, r.stdout + r.stderr)
        self.assertEqual(3, self.calls().count("adb logcat -d"))
        self.assertIn("(try 3 of 3)", r.stderr)
        self.assertIn("INFRA: smoke script stopped with exit 255", r.stderr)
        self.assertNotIn("TEST FAILURE", r.stderr)
        self.assertNotIn("smoke OK", r.stdout)

    def test_a_crash_in_logcat_is_a_test_failure_and_is_not_retried(self):
        (self.fake / "logcat.txt").write_text("E/AndroidRuntime: FATAL EXCEPTION: main\n")
        r = self.run_smoke()
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("TEST FAILURE: crash or ANR", r.stderr)
        self.assertNotIn("INFRA", r.stderr)
        self.assertEqual(1, self.calls().count("adb logcat -d"))

    def test_pattern_syntax_exception_and_anr_still_fail(self):
        for line in ("java.util.regex.PatternSyntaxException: Illegal repetition", f"ANR in {PKG}"):
            with self.subTest(line=line):
                shutil.rmtree(self.tmp / "smoke", ignore_errors=True)
                (self.fake / "logcat.txt").write_text(line + "\n")
                r = self.run_smoke()
                self.assertEqual(1, r.returncode, r.stdout + r.stderr)
                self.assertIn("TEST FAILURE: crash or ANR", r.stderr)

    def test_main_activity_not_starting_is_a_test_failure(self):
        # `am start` succeeds but never reports TotalTime: that is an app problem, not adb.
        bad = (self.tmp / "bin" / "adb")
        bad.write_text(FAKE_ADB.replace('echo "TotalTime: 321";', ""))
        r = self.run_smoke()
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("TEST FAILURE: MainActivity did not start", r.stderr)

    def test_process_gone_is_a_test_failure(self):
        bad = (self.tmp / "bin" / "adb")
        bad.write_text(FAKE_ADB.replace('*"ps -A"*) echo', '*"ps -A"*) echo -n "" #'))
        r = self.run_smoke()
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("TEST FAILURE: process not running", r.stderr)


if __name__ == "__main__":
    unittest.main()
