#!/usr/bin/env python3
"""Tests for scripts/emulator-smoke.sh's adb retry, readiness wait and failure labels (#391), with a fake `adb` on PATH.

No emulator, no real clock: a fake `sleep` returns at once.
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
# Fake adb. State lives in $FAKE_DIR. Knobs (env):
#   FAIL_ON="<text>"  a call whose args contain it exits FAIL_CODE (default 255) the first FAIL_TIMES times
#                     (default 1; "always" = never recovers). The diagnostic `logcat -d -t 400` is never failed.
#   FAIL_STDOUT=<file> printed before a failing exit (a partial logcat)
#   GET_STATE=<text>  what `get-state` says (default device)
#   BOOT_POLLS=n      `getprop sys.boot_completed` says 0 for the first n polls
#   PM_MISSING=n|always  `pm path` finds nothing for the first n calls ("always": never)
#   PM_DROPPED=1      `pm path` finds nothing until a second `install` (the package was dropped; a reinstall brings it back)
#   HANG_ON="<text>" a call whose args contain it hangs (until timeout kills it) after HANG_SKIP (default 0) earlier matches have passed, HANG_TIMES (default 1) times
echo "adb $*" >> "$FAKE_DIR/calls.txt"
args="$*"
if [ -n "${HANG_ON:-}" ] && [[ "$args" == *"$HANG_ON"* ]]; then
  hn=$(cat "$FAKE_DIR/hangs.txt" 2>/dev/null || echo 0); echo $((hn + 1)) > "$FAKE_DIR/hangs.txt"
  if [ "$hn" -ge "${HANG_SKIP:-0}" ] && [ "$hn" -lt $(( ${HANG_SKIP:-0} + ${HANG_TIMES:-1} )) ]; then exec python3 -c "import time; time.sleep(120)"; fi
fi
bump() { n=$(cat "$FAKE_DIR/$1" 2>/dev/null || echo 0); echo $((n + 1)) > "$FAKE_DIR/$1"; echo "$n"; }
if [ -n "${FAIL_ON:-}" ] && [[ "$args" == *"$FAIL_ON"* ]] && [[ "$args" != *"-t 400"* ]]; then
  n=$(cat "$FAKE_DIR/fails.txt" 2>/dev/null || echo 0)
  if [ "${FAIL_TIMES:-1}" = always ] || [ "$n" -lt "${FAIL_TIMES:-1}" ]; then
    echo $((n + 1)) > "$FAKE_DIR/fails.txt"
    [ -n "${FAIL_STDOUT:-}" ] && cat "$FAIL_STDOUT"
    exit "${FAIL_CODE:-255}"
  fi
fi
case "$args" in
  "get-state") echo "${GET_STATE:-device}" ;;
  # Recheck 21 slice 2: dumpsys window. TOUCH_MODE=false reports keyboard mode; default touch mode.
  *"dumpsys window"*)
    echo "  mInTouchMode=${TOUCH_MODE:-true}" ;;
  # Recheck 21 slice 1: the cert focus dumps. CERT_FOCUS=<button> is the button reported focused (default: the safe one).
  # CERT_FOCUS_OPEN=<button> is the button focused in the dump taken right after opening (default: CERT_FOCUS).
  *"exec-out cat /data/local/tmp/cert-"*)
    f=${args##*cert-}; f=${f%.xml}
    case "$f" in
      changed*) t="Certificate changed for https://ha.example.com:8123"; safe="Don't trust"; other="Trust new certificate" ;;
      forget*) t="Forget certificate for https://ha.example.com:8123?"; safe="Cancel"; other="Forget" ;;
      *) t="Trust this certificate?"; safe="Don't trust"; other="Trust certificate" ;;
    esac
    foc="${CERT_FOCUS:-$safe}"
    case "$f" in *-open) foc="${CERT_FOCUS_OPEN:-$foc}" ;; esac
    fs=false; fo=false; [ "$foc" = "$safe" ] && fs=true; [ "$foc" = "$other" ] && fo=true
    printf '<?xml version="1.0"?><hierarchy rotation="0"><node text="%s" focused="false" bounds="[10,10][300,60]"/>' "$t"
    printf '<node text="%s" focused="%s" bounds="[10,100][100,140]"/><node text="%s" focused="%s" bounds="[110,100][200,140]"/></hierarchy>' "$safe" "$fs" "$other" "$fo" ;;
  "wait-for-device") ;;
  install*) bump installs.txt > /dev/null; echo "Performing Streamed Install"; echo "Success" ;;
  *"getprop sys.boot_completed"*)
    n=$(bump boots.txt); if [ "$n" -lt "${BOOT_POLLS:-0}" ]; then echo 0; else echo 1; fi ;;
  *"pm path"*)
    n=$(bump pms.txt); inst=$(cat "$FAKE_DIR/installs.txt" 2>/dev/null || echo 0)
    if [ "${PM_DROPPED:-0}" = 1 ] && [ "$inst" -lt 2 ]; then exit 1; fi
    if [ "${PM_MISSING:-0}" = always ] || { [ "${PM_MISSING:-0}" != 0 ] && [ "$PM_MISSING" -gt 0 ] 2>/dev/null && [ "$n" -lt "$PM_MISSING" ]; }; then exit 1; fi
    echo "package:/data/app/x/base.apk" ;;
  *"am start"*) echo "Status: ok"; echo "TotalTime: 321"; echo "WaitTime: 340" ;;
  "logcat -d"*) cat "$FAKE_DIR/logcat.txt" ;;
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
        for n in ("emulator-smoke.sh", "pkg.env", "cert_focus_check.py"):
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


    # ---- #391 follow-up: crash vs drop, pm readiness, seed pull ----

    def test_a_crash_after_one_drop_and_a_recovery_is_still_a_test_failure(self):
        # logcat drops once (INFRA, retried), the retry works, and its output holds a crash: that is the verdict.
        (self.fake / "logcat.txt").write_text("E/AndroidRuntime: FATAL EXCEPTION: main\n")
        r = self.run_smoke(FAIL_ON="logcat -d", FAIL_TIMES="1")
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("INFRA: 'adb logcat -d' exited 255 (try 1 of 3)", r.stderr)
        self.assertIn("TEST FAILURE: crash or ANR", r.stderr)
        self.assertEqual(2, self.calls().count("adb logcat -d"))

    def test_a_crash_in_the_output_of_a_failed_logcat_try_is_a_test_failure_and_not_retried(self):
        partial = self.fake / "partial.txt"
        partial.write_text("E/AndroidRuntime: FATAL EXCEPTION: main\n")
        for text in ("E/AndroidRuntime: FATAL EXCEPTION: main\n", f"E/ActivityManager: ANR in {PKG}\n",
                     "W/System: java.util.regex.PatternSyntaxException: Illegal repetition\n"):
            with self.subTest(text=text):
                shutil.rmtree(self.fake); self.fake.mkdir()
                (self.fake / "logcat.txt").write_text("I/ok\n")
                partial.write_text(text)
                r = self.run_smoke(FAIL_ON="logcat -d", FAIL_TIMES="always", FAIL_STDOUT=str(partial))
                self.assertEqual(1, r.returncode, r.stdout + r.stderr)
                self.assertIn("TEST FAILURE: crash or ANR (found in smoke/logcat.txt after adb exited 255)", r.stderr)
                self.assertEqual(1, self.calls().count("adb logcat -d"))

    def test_a_failed_logcat_try_without_a_crash_is_still_infra(self):
        partial = self.fake / "partial.txt"
        partial.write_text("I/ActivityManager: half a log\n")
        r = self.run_smoke(FAIL_ON="logcat -d", FAIL_TIMES="always", FAIL_STDOUT=str(partial))
        self.assertEqual(255, r.returncode, r.stdout + r.stderr)
        self.assertNotIn("TEST FAILURE", r.stderr)

    def test_a_device_log_is_kept_for_every_infra_line(self):
        self.run_smoke(FAIL_ON="logcat -d", FAIL_TIMES="1")
        self.assertTrue((self.tmp / "smoke" / "infra-1.logcat.txt").exists())

    def test_every_wait_on_adb_is_bounded(self):
        src = (SCRIPTS / "emulator-smoke.sh").read_text()
        for line in src.splitlines():
            code = line.split("#", 1)[0]
            if "wait-for-device" in code or "get-state" in code:
                self.assertIn("timeout 30", code, line)

    def test_cold_start_waits_for_the_package_manager_without_reinstalling(self):
        # system_server is still scanning packages: `pm path` finds nothing for a few calls, then answers.
        r = self.run_smoke(PM_MISSING="4", BOOT_POLLS="2")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertEqual(1, sum(c.startswith("adb install") for c in self.calls()))
        self.assertNotIn("reinstalling", r.stderr)
        calls = self.calls()
        first_start = next(i for i, c in enumerate(calls) if "am start" in c)
        self.assertTrue(any("pm path" in c for c in calls[:first_start]))   # asked before the first start

    def test_a_dropped_package_is_reinstalled_and_reseeded_before_the_start(self):
        # The #391 log: "Activity class {...} does not exist" for a package the device no longer knew.
        r = self.run_smoke(PM_DROPPED="1", SMOKE_READY_TRIES="4")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn("is not known to the package manager", r.stderr)
        calls = self.calls()
        self.assertEqual(2, sum(c.startswith("adb install") for c in calls))
        self.assertEqual(4, sum(c.startswith("adb push") for c in calls))   # the seed went on twice
        self.assertLess(max(i for i, c in enumerate(calls) if c.startswith("adb install")),
                        min(i for i, c in enumerate(calls) if "am start" in c))

    def test_every_adb_call_of_the_seed_is_bounded(self):
        src = (SCRIPTS / "emulator-smoke.sh").read_text()
        body = src.split("seed() {", 1)[1].split("\n}\n", 1)[0]
        lines = [l for l in body.splitlines() if "adb push" in l or "adb shell" in l]
        self.assertEqual(2, len(lines))
        for line in lines:
            self.assertIn('timeout "$SMOKE_SEED_TIMEOUT" adb ', line)

    def test_an_adb_push_that_hangs_during_the_reseed_is_bounded(self):
        # The reinstall works, then the reseed's push goes quiet (the first two pushes are the initial seed).
        r = self.run_smoke(PM_DROPPED="1", SMOKE_READY_TRIES="4", HANG_ON="push smoke", HANG_SKIP="2", SMOKE_SEED_TIMEOUT="2")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)          # it didn't hang the (60 s) harness, and the run goes on
        self.assertIn("INFRA: reseeding after the reinstall failed (exit 124)", r.stderr)
        self.assertNotIn("TEST FAILURE", r.stderr)

    def test_an_adb_shell_that_hangs_during_the_reseed_is_bounded(self):
        r = self.run_smoke(PM_DROPPED="1", SMOKE_READY_TRIES="4", HANG_ON="mkdir -p", HANG_SKIP="1", SMOKE_SEED_TIMEOUT="2")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertIn("INFRA: reseeding after the reinstall failed (exit 124)", r.stderr)

    def test_an_adb_that_hangs_on_the_first_seed_is_infra_exit_124(self):
        r = self.run_smoke(HANG_ON="push smoke", SMOKE_SEED_TIMEOUT="2")
        self.assertEqual(124, r.returncode, r.stdout + r.stderr)
        self.assertIn("INFRA: seeding", r.stderr)
        self.assertNotIn("TEST FAILURE", r.stderr)

    def test_a_package_that_never_comes_back_is_infra_not_a_test_failure(self):
        r = self.run_smoke(PM_MISSING="always", SMOKE_READY_TRIES="2")
        self.assertNotEqual(0, r.returncode)
        self.assertIn("still not known to the package manager", r.stderr)
        self.assertNotIn("TEST FAILURE", r.stderr)
        self.assertEqual([], [c for c in self.calls() if "am start" in c])

    def test_losing_adb_while_reading_the_seed_back_is_infra(self):
        r = self.run_smoke(FAIL_ON="cat files/config", FAIL_TIMES="always", GET_STATE="offline")
        self.assertEqual(255, r.returncode, r.stdout + r.stderr)
        self.assertIn("INFRA: lost adb while reading the seeded card config back (exit 255)", r.stderr)
        self.assertNotIn("TEST FAILURE", r.stderr)

    def test_a_seed_that_is_really_missing_is_a_test_failure(self):
        # adb answers, the device is up, and the file is not there: `run-as cat` exits 1.
        r = self.run_smoke(FAIL_ON="cat files/config", FAIL_TIMES="always", FAIL_CODE="1")
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("TEST FAILURE: seeded card config missing on device", r.stderr)

    def test_a_seed_that_is_there_but_wrong_is_a_test_failure(self):
        bad = (self.tmp / "bin" / "adb")
        bad.write_text(FAKE_ADB.replace("{data:monitors.summary}", "nothing"))
        r = self.run_smoke()
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("TEST FAILURE: seeded card config missing on device", r.stderr)

    def test_cert_focus_check_runs_for_all_three_prompts(self):
        r = self.run_smoke()
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        for s in ("first", "changed", "forget"):
            self.assertIn(f"cert focus {s}:", r.stdout)
        self.assertTrue(any("input tap" in c for c in self.calls()), self.calls())

    def test_cert_focus_on_the_wrong_button_is_a_test_failure(self):
        r = self.run_smoke(CERT_FOCUS="Forget")
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("TEST FAILURE: first prompt opened in touch mode: 'Don't trust' is not focused", r.stderr)

    def test_cert_focus_with_nothing_focused_is_a_test_failure(self):
        r = self.run_smoke(CERT_FOCUS="none")
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("TEST FAILURE: first prompt opened in touch mode: 'Don't trust' is not focused", r.stderr)

    def test_cert_focus_not_in_touch_mode_is_a_test_failure(self):
        r = self.run_smoke(TOUCH_MODE="false")
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("TEST FAILURE: first prompt: the device is not in touch mode when the prompt opens", r.stderr)

    def test_cert_focus_missing_at_open_is_a_test_failure(self):
        # The dump right after opening counts: a build that focuses nothing in touch mode fails even if a later tap focused it.
        r = self.run_smoke(CERT_FOCUS_OPEN="none")
        self.assertEqual(1, r.returncode, r.stdout + r.stderr)
        self.assertIn("TEST FAILURE: first prompt opened in touch mode: 'Don't trust' is not focused", r.stderr)

    def test_cert_focus_checks_touch_mode_through_dumpsys(self):
        r = self.run_smoke()
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertGreaterEqual(sum("dumpsys window" in c for c in self.calls()), 6)

    def test_cert_focus_check_can_be_skipped(self):
        r = self.run_smoke(SMOKE_CERT_FOCUS="0", CERT_FOCUS="none")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)
        self.assertFalse(any("CertFocusProbeActivity" in c for c in self.calls()))


if __name__ == "__main__":
    unittest.main()
