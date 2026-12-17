#!/usr/bin/env python3
"""#511 recheck 19: the debug-only focus trace (logcat tag ReflowFocus) is in debug builds and stripped from release.

FocusTrace.log only runs when BuildConfig.FOCUS_TRACE is true (debug and r8debug). In release the flag is a constant
false, so the trace calls and their message strings are compiled out and R8 drops FocusTrace's logging code. This script
looks for the trace's tag and its park/unpark message text in the dex files of the APKs it is given:

  --release APK   must contain none of them (the trace is no-op and stripped in release)
  --traced APK    must contain the tag (the trace is in the build); may be given more than once

Usage: check_focus_trace.py [--release APK] [--traced APK ...]
       (default: --release app/build/outputs/apk/release/app-release-unsigned.apk --traced app/build/outputs/apk/r8debug/*.apk)
"""
import glob
import os
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TAG = b"ReflowFocus"
# Text only the trace's messages use: if any of it is in a release dex, a trace call wasn't compiled out.
MARKERS = [TAG, b"unpark ", b" restore scheduled"]


def dex_bytes(apk):
    with zipfile.ZipFile(apk) as z:
        names = [n for n in z.namelist() if n.startswith("classes") and n.endswith(".dex")]
        if not names:
            raise ValueError(apk + ": no classes*.dex")
        return [(n, z.read(n)) for n in sorted(names)]


def found(apk, markers):
    hits = []
    for name, data in dex_bytes(apk):
        for m in markers:
            if m in data:
                hits.append((name, m.decode()))
    return hits


def main(argv):
    release, traced = [], []
    i = 0
    while i < len(argv):
        if argv[i] in ("--release", "--traced") and i + 1 < len(argv):
            (release if argv[i] == "--release" else traced).append(argv[i + 1])
            i += 2
        else:
            print("usage: check_focus_trace.py [--release APK] [--traced APK ...]", file=sys.stderr)
            return 2
    if not release and not traced:
        release = [os.path.join(ROOT, "app/build/outputs/apk/release/app-release-unsigned.apk")]
        traced = sorted(glob.glob(os.path.join(ROOT, "app/build/outputs/apk/r8debug/*.apk")))
        if not traced:
            print("no r8debug APK found", file=sys.stderr)
            return 2
    bad = 0
    for apk in release:
        if not os.path.isfile(apk):
            print("missing APK: " + apk, file=sys.stderr)
            return 2
        hits = found(apk, MARKERS)
        if hits:
            bad += 1
            print("FAIL release " + apk + ": focus trace not stripped: " + ", ".join(n + " has '" + m + "'" for n, m in hits))
        else:
            print("ok release " + os.path.basename(apk) + ": no focus trace")
    for apk in traced:
        if not os.path.isfile(apk):
            print("missing APK: " + apk, file=sys.stderr)
            return 2
        if found(apk, [TAG]):
            print("ok traced " + os.path.basename(apk) + ": has the ReflowFocus trace")
        else:
            bad += 1
            print("FAIL traced " + apk + ": no ReflowFocus trace in its dex")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
