#!/usr/bin/env bash
# Install the debug APK, seed a launcher.json that decodes a card (so Card / TOKEN run),
# cold-start the launcher 3 times, and fail on a crash or ANR.
# App-only mode has no .configlauncher/status.json; a successful decode is "ok" when
# MainActivity starts, the process stays up, and logcat has no FATAL EXCEPTION / ANR /
# PatternSyntaxException. An unescaped TOKEN brace crashes in Card.<clinit> on API 29
# before the first start returns, which this script would report as "crash or ANR".
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/pkg.env"
mkdir -p smoke

# #391: tell an infrastructure failure from a test failure, and retry the former a bounded number of times.
# - "TEST FAILURE:" lines are what this script asserts (crash, ANR, process gone, seed missing). Never retried.
# - "INFRA:" lines are an adb call that exited non-zero (the API 36 image has dropped adb after three good
#   cold starts, with no assertion in the log: the job exited 255 on the first adb call after the loop).
#   Each such call is retried up to SMOKE_ADB_TRIES (default 3) times, after `adb wait-for-device`, and the exit
#   code and device state of every failed try are printed. If it still fails, the script exits with the adb code.
#   Every wait on adb is bounded by `timeout 30` (the seed pushes and shell by SMOKE_SEED_TIMEOUT, default 60), so a dead adb server can't hang the job.
# - If a try that wrote to OUT failed, the (partial) output is still searched for a crash: that is a TEST FAILURE,
#   never INFRA, and is not retried.
# - Before every cold start the package manager must answer `pm path` (the API 36 image restarted system_server in
#   the middle of the third start and then said "Activity class ... does not exist" for a package it hadn't scanned
#   yet), and the APK and the seed are put back if the package is gone.
SMOKE_SLEEP="${SMOKE_SLEEP:-5}"
SMOKE_ADB_TRIES="${SMOKE_ADB_TRIES:-3}"
SMOKE_READY_TRIES="${SMOKE_READY_TRIES:-30}"   # x 2 s
INFRA_N=0
CRASH_RE="FATAL EXCEPTION|ANR in $PKG|PatternSyntaxException"
fail() { echo "TEST FAILURE: $*" >&2; exit 1; }
# adb_retry <command...>; set OUT=<file> to write stdout there (truncated on each try).
adb_retry() {
  local n=0 rc
  while :; do
    n=$((n + 1))
    if [ -n "${OUT:-}" ]; then "$@" > "$OUT" && return 0; else "$@" && return 0; fi
    rc=$?
    INFRA_N=$((INFRA_N + 1))
    echo "INFRA: '$*' exited $rc (try $n of $SMOKE_ADB_TRIES); adb state: $(timeout 30 adb get-state 2>&1 | head -n 1 || true)" >&2
    # What the device logged around the drop, kept in smoke/ for the artifact. Best effort.
    timeout 30 adb logcat -d -t 400 > "smoke/infra-$INFRA_N.logcat.txt" 2>&1 || true
    if [ -n "${OUT:-}" ] && [ -s "$OUT" ] && grep -qE "$CRASH_RE" "$OUT"; then
      grep -E "$CRASH_RE" "$OUT" | head -n 5 >&2
      fail "crash or ANR (found in $OUT after adb exited $rc)"
    fi
    [ "$n" -ge "$SMOKE_ADB_TRIES" ] && return "$rc"
    timeout 30 adb wait-for-device || true
    sleep 3
  done
}
# Anything that still stops the script under `set -e` and isn't one of the lines above is reported as unexpected.
trap 'rc=$?; echo "INFRA: smoke script stopped with exit $rc at line $LINENO: $BASH_COMMAND" >&2' ERR
# Older adb/devices (API < 24) do not propagate exit codes, so check the output text.
adb install -r app/build/outputs/apk/debug/*.apk | tee smoke/install.txt
grep -q "^Success" smoke/install.txt || { echo "INFRA: install failed" >&2; exit 1; }

# Seed after install (run-as needs the package). Same path as longpress-smoke.sh / screen-matrix.sh.
# appOnly skips first-run so ConfigEngine loads files/config/source/launcher.json.
# The card's picture src and text both contain {data:…}, so Card.TOKEN is compiled and used.
cat > smoke/launcher.json <<'J'
{"schemaVersion":1,"revision":1,"grid":{"columns":4,"rows":6},"pages":[{"id":"home","items":[
 {"id":"s","type":"app","package":"com.android.settings","label":"Settings","x":0,"y":0}]}],
 "elements":[{"id":"w-smoke","type":"card","requires":6,"page":"home","x":0,"y":1,"w":2,"h":2,
  "title":"Smoke","author":"agent",
  "layers":[{"kind":"picture","src":"sticker-{data:state}.webp","default":"sticker-idle.webp","scrim":"none"},{"kind":"content"}],
  "layouts":{"2x2":[{"type":"text","text":"{data:monitors.summary}"}]}}]}
J
cat > smoke/settings.xml <<'J'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><boolean name="appOnly" value="true" /></map>
J
# Every adb call of the seed is bounded, as the reinstall is: an adb that has gone quiet (the API 36 image) must not hang the job
# here, in the middle of a reseed. A timeout is exit 124, which is INFRA like any other adb loss (the seed is read back at the end).
SMOKE_SEED_TIMEOUT="${SMOKE_SEED_TIMEOUT:-60}"
seed() {
  for f in launcher.json settings.xml; do timeout "$SMOKE_SEED_TIMEOUT" adb push "smoke/$f" "/data/local/tmp/$f" >/dev/null || return $?; done
  timeout "$SMOKE_SEED_TIMEOUT" adb shell "run-as $PKG sh -c 'mkdir -p files/config/source shared_prefs && cp /data/local/tmp/launcher.json files/config/source/launcher.json && cp /data/local/tmp/settings.xml shared_prefs/settings.xml'"
}
seed || { rc=$?; echo "INFRA: seeding $PKG failed (exit $rc)" >&2; exit "$rc"; }

# The framework is up and the package manager knows $PKG. If boot finished but the package is gone (a restarted
# system_server, a dropped install), put the APK and the seed back. 0 = ready, 1 = not ready after the waits.
pm_has_pkg() { timeout 10 adb shell pm path "$PKG" 2>/dev/null | tr -d '\r' | grep -q '^package:'; }
booted() { [ "$(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; }
device_ready() {
  local k reinstalled=0
  timeout 30 adb wait-for-device || true
  for k in $(seq 1 "$SMOKE_READY_TRIES"); do
    if booted && pm_has_pkg; then return 0; fi
    # Half the waits gone, the system says it is booted, and still no package: it is not coming back by itself.
    if [ "$reinstalled" -eq 0 ] && [ "$k" -ge $(((SMOKE_READY_TRIES + 1) / 2)) ] && booted; then
      reinstalled=1
      echo "INFRA: package $PKG is not known to the package manager after $k checks; reinstalling it and the seed" >&2
      timeout 120 adb install -r app/build/outputs/apk/debug/*.apk > smoke/reinstall.txt 2>&1 || true
      if grep -q "^Success" smoke/reinstall.txt; then seed || echo "INFRA: reseeding after the reinstall failed (exit $?); the seed is checked again at the end" >&2; fi
    fi
    sleep 2
  done
  echo "INFRA: package $PKG still not known to the package manager after $SMOKE_READY_TRIES checks" >&2
  return 1
}

adb logcat -c || true   # API 26 images: "failed to clear the main log"
: > smoke/am-start.txt   # fresh per run; the loop appends
cold_start() {
  device_ready || return 1
  adb shell am force-stop "$PKG"
  adb shell am start -W -n "$PKG/$NS.MainActivity" | tee -a smoke/am-start.txt
}
for i in 1 2 3; do
  adb_retry cold_start
  sleep "$SMOKE_SLEEP"
done
OUT=smoke/logcat.txt adb_retry adb logcat -d
grep -E 'TotalTime|WaitTime' smoke/am-start.txt || true
# Pull the seeded file back; if clinit crashed we may never have decoded it, but the crash
# check below is the ICU signal. Confirm the seed is still the file the phone has open.
# A failed pull is INFRA only if adb is gone; if adb answers and the file isn't there, the seed is really missing.
seed_rc=0
OUT=smoke/seeded-on-device.json adb_retry adb shell "run-as $PKG cat files/config/source/launcher.json" || seed_rc=$?
if [ "$seed_rc" -ne 0 ]; then
  if [ "$(timeout 30 adb get-state 2>&1 | head -n 1 || true)" = device ] && timeout 30 adb shell true; then
    fail "seeded card config missing on device (adb is fine; reading the file exited $seed_rc)"
  fi
  echo "INFRA: lost adb while reading the seeded card config back (exit $seed_rc)" >&2
  exit "$seed_rc"
fi
if grep -E "$CRASH_RE" smoke/logcat.txt; then fail "crash or ANR"; fi
grep -q 'TotalTime' smoke/am-start.txt || fail "MainActivity did not start"
OUT=smoke/ps.txt adb_retry adb shell "ps -A 2>/dev/null || ps"
grep -q "$PKG" smoke/ps.txt || fail "process not running"
# The on-device file must still be the card seed (a {data:…} token), so this start decoded Card.
grep -q '{data:monitors.summary}' smoke/seeded-on-device.json || fail "seeded card config missing on device"

# Recheck 21 slice 1: the TOFU prompts put focus on the safe button (Don't trust on the first-pin and changed-certificate
# sheets, Cancel in the Forget certificate dialog) even when the window opens in touch mode. A debug-only activity
# (app/src/debug, CertFocusProbeActivity) shows each prompt, so no self-signed HTTPS server is needed.
# Recheck 21 slice 2: the device is first put in touch mode by a tap (before the probe opens), so each prompt window OPENS in
# touch mode, as on a phone. dumpsys window must report mInTouchMode=true before and after the prompt is checked; otherwise
# the check fails. The dump taken right after opening (before any tap on the prompt) is the one checked. A tap on the prompt's
# title afterwards must not change that, and is checked too. On the build before slice 1 (5116581) nothing is focused in touch
# mode, so this fails there. The Forget dialog's Tab order is covered by the JVM tests. Set SMOKE_CERT_FOCUS=0 to skip.
cert_focus_dump() {  # cert_focus_dump <name>
  timeout 30 adb shell uiautomator dump /data/local/tmp/cert-$1.xml > /dev/null || return $?
  timeout 30 adb exec-out cat /data/local/tmp/cert-$1.xml > "smoke/cert-$1.xml" || return $?
  tr -d '\r' < "smoke/cert-$1.xml" > "smoke/cert-$1.xml.tmp" && mv "smoke/cert-$1.xml.tmp" "smoke/cert-$1.xml"
}
cert_focus_touch_mode() {  # cert_focus_touch_mode <name>: save dumpsys window and require touch mode
  timeout 30 adb shell dumpsys window > "smoke/cert-$1-window.txt" || return $?
  tr -d '\r' < "smoke/cert-$1-window.txt" > "smoke/cert-$1-window.txt.tmp" && mv "smoke/cert-$1-window.txt.tmp" "smoke/cert-$1-window.txt"
  python3 "$SCRIPT_DIR/cert_focus_check.py" --touch-mode "smoke/cert-$1-window.txt"
}
cert_focus_open() {  # cert_focus_open <screen>
  adb shell am force-stop "$PKG" || return $?
  adb shell am start -W -n "$PKG/$NS.CertFocusProbeActivity" --es screen "$1" || return $?
  sleep 3
}
cert_focus_title_xy() {  # cert_focus_title_xy <dump> <title prefix>: centre of the title text node
  python3 - "$1" "$2" <<'PY'
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
for n in root.iter("node"):
    if (n.get("text") or "").startswith(sys.argv[2]):
        x1, y1, x2, y2 = [int(v) for v in n.get("bounds").replace("][", ",").strip("[]").split(",")]
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
PY
}
cert_focus_check() {
  local screen title safe xy
  for spec in "first|Trust this certificate?|Don't trust" "changed|Certificate changed|Don't trust" "forget|Forget certificate for|Cancel"; do
    IFS='|' read -r screen title safe <<< "$spec"
    # Touch mode first: a tap, then the probe opens in touch mode.
    adb_retry adb shell am force-stop "$PKG" || { echo "INFRA: could not stop the app ($screen)" >&2; return 1; }
    adb_retry adb shell input tap 5 5 || { echo "INFRA: tap failed ($screen)" >&2; return 1; }
    adb_retry cert_focus_open "$screen" || { echo "INFRA: could not open the $screen probe" >&2; return 1; }
    cert_focus_touch_mode "$screen-open" || fail "$screen prompt: the device is not in touch mode when the prompt opens"
    adb_retry cert_focus_dump "$screen-open" || { echo "INFRA: uiautomator dump failed ($screen)" >&2; return 1; }
    xy=$(cert_focus_title_xy "smoke/cert-$screen-open.xml" "$title") || fail "could not read the $screen prompt dump"
    [ -n "$xy" ] || fail "$screen prompt did not open (title '$title' not on screen)"
    python3 "$SCRIPT_DIR/cert_focus_check.py" "smoke/cert-$screen-open.xml" "$safe" "Trust" "Don't trust" "Cancel" "Forget" || fail "$screen prompt opened in touch mode: '$safe' is not focused"
    adb_retry adb shell input tap $xy || { echo "INFRA: tap failed ($screen)" >&2; return 1; }
    sleep 1
    adb_retry cert_focus_dump "$screen" || { echo "INFRA: uiautomator dump failed ($screen)" >&2; return 1; }
    cert_focus_touch_mode "$screen" || fail "$screen prompt: the device left touch mode after the tap"
    python3 "$SCRIPT_DIR/cert_focus_check.py" "smoke/cert-$screen.xml" "$safe" "Trust" "Don't trust" "Cancel" "Forget" || fail "$screen prompt in touch mode: '$safe' is not focused"
    echo "cert focus $screen: '$safe' focused in touch mode"
  done
  adb shell am force-stop "$PKG" || true
}
if [ "${SMOKE_CERT_FOCUS:-1}" != 0 ]; then cert_focus_check; fi
echo "smoke OK"
