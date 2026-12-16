#!/usr/bin/env python3
"""#516 (Grace, #497 regression): check an R8 mapping against the reflection the app does by name.

Robolectric unit tests run unminified code, so they can't see R8 renaming. The previous release kept a Compose
focus listener by a name that R8 then renamed, and #497 broke in release only. This script reads the R8 mapping of
the minified build (release, or the debug-signed r8debug build CI publishes) and fails when:

1. a class the app looks up by name (Class.forName("...")) with a constant was removed from the R8 output. A rename
   alone is fine: for a constant class name R8 turns Class.forName into a direct class reference, which follows the
   rename (checked in the dex of the r8debug APK: const-class of the renamed interface), or
2. a method the app looks up by name (getMethod("...") / getDeclaredMethod("...")) no longer exists under that name
   in the R8 output (renamed or removed). Method-name strings are not rewritten, so this is the #497 failure mode, or
3. the app code still reaches into Compose internals that R8 may rename: ComposeFocusAccess, or a reflective
   getDeclaredMethod on Compose classes, or the hidden ViewRootImpl.ensureTouchMode.

Usage: check_r8_reflection.py [mapping.txt] [--src DIR]   (default app/build/outputs/mapping/r8debug/mapping.txt)
"""
import glob
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app", "src", "main")


def sources(src=SRC):
    for base, _, files in os.walk(src):
        for f in files:
            if f.endswith((".kt", ".java")):
                p = os.path.join(base, f)
                yield os.path.relpath(p, ROOT), open(p, encoding="utf-8").read()


def parse_mapping(path):
    classes = {}  # original -> renamed
    methods = {}  # original method name -> set of names it ended up with
    cur = None
    for line in open(path, encoding="utf-8"):
        if line.startswith("#"):
            continue
        m = re.match(r"^(\S+) -> (\S+):$", line.rstrip("\n"))
        if m:
            cur = m.group(1)
            classes[cur] = m.group(2)
            continue
        if cur is None or not line.startswith("    ") or " -> " not in line:
            continue
        left, right = line.strip().rsplit(" -> ", 1)
        # members: "[start:end:]ret name(args)[:lines] -> newname"; fields have no "(".
        mm = re.match(r"^(?:\d+:\d+:)?\S+ ([\w$<>]+)\(", left)
        if mm:
            methods.setdefault(mm.group(1), set()).add(right.strip())
    return classes, methods


def main():
    args = list(sys.argv[1:])
    src = SRC
    # --src DIR checks another source tree (used by the tests, so they don't depend on what the app looks up).
    if "--src" in args:
        i = args.index("--src")
        src = os.path.abspath(args[i + 1])
        del args[i:i + 2]
    mapping = args[0] if args else os.path.join(ROOT, "app", "build", "outputs", "mapping", "r8debug", "mapping.txt")
    if not os.path.isfile(mapping):
        print("check_r8_reflection: mapping not found: " + mapping)
        return 1
    classes, methods = parse_mapping(mapping)
    problems = []
    looked_classes, looked_methods = set(), set()
    for rel, text in sources(src):
        for m in re.finditer(r'Class\.forName\(\s*"([^"]+)"', text):
            looked_classes.add((m.group(1), rel))
        for m in re.finditer(r'get(?:Declared)?Method\(\s*"([^"]+)"', text):
            looked_methods.add((m.group(1).replace("\\$", "$"), rel))
        for bad in ("ComposeFocusAccess", "ensureTouchMode"):
            if bad in text:
                problems.append(rel + ": still uses " + bad)
        for m in re.finditer(r'getDeclaredMethod\(\s*"([^"]+)"', text):
            if "androidx.compose" in text:
                problems.append(rel + ": reflective getDeclaredMethod(\"" + m.group(1) + "\") in a file that uses Compose internals")
    for name, rel in sorted(looked_classes):
        if name not in classes:
            problems.append(rel + ": class looked up by name " + name + " is not in the R8 output")
    for name, rel in sorted(looked_methods):
        names = methods.get(name)
        if not names:
            problems.append(rel + ": method looked up by name " + name + " is not in the R8 output")
        elif name not in names:
            problems.append(rel + ": method looked up by name " + name + " was renamed to " + ", ".join(sorted(names)))
    print("check_r8_reflection: mapping " + os.path.relpath(mapping, ROOT))
    print("  classes looked up by name: " + ", ".join(sorted(n for n, _ in looked_classes)))
    print("  methods looked up by name: " + ", ".join(sorted(n for n, _ in looked_methods)))
    for p in problems:
        print("  FAIL " + p)
    print("check_r8_reflection: " + ("FAILED" if problems else "ok"))
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
