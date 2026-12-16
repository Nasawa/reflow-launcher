#!/usr/bin/env python3
"""#516 (Grace, #497 regression): check an R8 mapping against the reflection the app does by name.

Robolectric unit tests run unminified code, so they can't see R8 renaming. The previous release kept a Compose
focus listener by a name that R8 then renamed, and #497 broke in release only. This script reads the R8 mapping of
the minified build (release, or the debug-signed r8debug build CI publishes) and fails when:

1. a class the app looks up by name (Class.forName("...")) with a constant was removed from the R8 output. A rename
   alone is fine: for a constant class name R8 turns Class.forName into a direct class reference, which follows the
   rename (checked in the dex of the r8debug APK: const-class of the renamed interface), or
2. a method the app looks up by name (getMethod("...") / getDeclaredMethod("...")) no longer exists under that name
   in the R8 output, in the class it is looked up on (renamed or removed). Method-name strings are not rewritten, so
   this is the #497 failure mode. The class is the one named in the same call chain (Class.forName("X").getMethod,
   X::class.java.getMethod, or a variable assigned from Class.forName("X")). When the receiver's class can't be told
   from the source (x.javaClass.getMethod), every class in the mapping that has a method of that name must keep it, or
3. the app code still reaches into Compose internals that R8 may rename: ComposeFocusAccess, or a reflective
   getDeclaredMethod on Compose classes, or the hidden ViewRootImpl.ensureTouchMode, or
4. it dispatches on method names in a dynamic proxy (#497's pattern: java.lang.reflect.Proxy.newProxyInstance with an
   InvocationHandler comparing m.name / method.name, or when (m.name)). R8 renames the interface's methods, so the
   names compared never match in a minified build.

Usage: check_r8_reflection.py [mapping.txt] [--src DIR]   (default app/build/outputs/mapping/r8debug/mapping.txt, app/src/main)
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app", "src", "main")


def sources(src):
    for base, _, files in os.walk(src):
        for f in files:
            if f.endswith((".kt", ".java")):
                p = os.path.join(base, f)
                yield os.path.relpath(p, ROOT), open(p, encoding="utf-8").read()


def parse_mapping(path):
    classes = {}  # original -> renamed
    methods = {}  # (original class, original method name) -> set of names it ended up with
    by_name = {}  # original method name -> set of original classes that have it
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
            name = mm.group(1)
            # A member inlined from another class is written "ret other.Class.name(args)"; only plain names count here.
            methods.setdefault((cur, name), set()).add(right.strip())
            by_name.setdefault(name, set()).add(cur)
    return classes, methods, by_name


LOOKUP = re.compile(r'get(?:Declared)?Method\(\s*"([^"]+)"')
FORNAME = re.compile(r'Class\.forName\(\s*"([^"]+)"\s*\)')


def receiver_class(text, start, variables):
    """The class a getMethod call at [start] is made on, if the source says: the nearest receiver before '.getMethod'."""
    before = text[max(0, start - 400):start]
    # Drop the trailing ".get(Declared)Method(" itself and whitespace / line breaks of a chained call.
    recv = re.sub(r"\s*\.\s*$", "", before)
    m = re.search(r'Class\.forName\(\s*"([^"]+)"\s*\)\s*$', recv)
    if m:
        return m.group(1)
    m = re.search(r"([\w.]+)::class\.java\s*$", recv)
    if m:
        return m.group(1)
    m = re.search(r"\b(\w+)\s*$", recv)
    if m and m.group(1) in variables:
        return variables[m.group(1)]
    return None


def check_sources(src):
    """(problems, class lookups, method lookups as (class or None, name, file))."""
    problems = []
    looked_classes, looked_methods = set(), set()
    for rel, text in sources(src):
        variables = {m.group(1): m.group(2) for m in re.finditer(r'\b(?:val|var)\s+(\w+)\s*(?::[^=]+)?=\s*Class\.forName\(\s*"([^"]+)"\s*\)\s*(?:\n|;|$)', text)}
        for m in FORNAME.finditer(text):
            looked_classes.add((m.group(1), rel))
        for m in LOOKUP.finditer(text):
            # Kotlin source escapes "$" in names ("getOwner\$ui").
            looked_methods.add((receiver_class(text, m.start(), variables), m.group(1).replace("\\$", "$"), rel))
        for bad in ("ComposeFocusAccess", "ensureTouchMode"):
            if bad in text:
                problems.append(rel + ": still uses " + bad)
        for m in re.finditer(r'getDeclaredMethod\(\s*"([^"]+)"', text):
            if "androidx.compose" in text:
                problems.append(rel + ": reflective getDeclaredMethod(\"" + m.group(1) + "\") in a file that uses Compose internals")
        if re.search(r"\bProxy\s*\.\s*newProxyInstance\b|\bnewProxyInstance\s*\(", text):
            problems.append(rel + ": java.lang.reflect.Proxy.newProxyInstance (a dynamic proxy's method names are renamed by R8, #497)")
            if re.search(r"\b(?:m|method|meth)\s*\.\s*name\s*==|when\s*\(\s*(?:m|method|meth)\s*\.\s*name\s*\)|\.getName\(\)\s*\.\s*equals\(|\.name\s*==\s*\"", text):
                problems.append(rel + ": dispatches on a proxied method's name (m.name == / when (m.name)), which never matches after R8 renames it")
    return problems, looked_classes, looked_methods


def main(argv):
    args = list(argv[1:])
    src = SRC
    if "--src" in args:
        i = args.index("--src")
        src = os.path.abspath(args[i + 1])
        del args[i:i + 2]
    mapping = args[0] if args else os.path.join(ROOT, "app", "build", "outputs", "mapping", "r8debug", "mapping.txt")
    if not os.path.isfile(mapping):
        print("check_r8_reflection: mapping not found: " + mapping)
        return 1
    classes, methods, by_name = parse_mapping(mapping)
    problems, looked_classes, looked_methods = check_sources(src)
    for name, rel in sorted(looked_classes):
        if name not in classes:
            problems.append(rel + ": class looked up by name " + name + " is not in the R8 output")
    for cls, name, rel in sorted(looked_methods, key=lambda t: (t[0] or "", t[1], t[2])):
        if cls is not None and cls not in classes:
            # A framework class (android.*, java.*) is not in the app's mapping and is never renamed by the app's R8 run.
            if cls.startswith(("android.", "java.", "javax.", "kotlin.")):
                continue
            problems.append(rel + ": " + cls + " (looked up for " + name + ") is not in the R8 output")
            continue
        owners = [cls] if cls is not None else sorted(by_name.get(name, ()))
        if not owners or (cls is not None and (cls, name) not in methods):
            problems.append(rel + ": method looked up by name " + (cls + "." if cls else "") + name + " is not in the R8 output")
            continue
        for owner in owners:
            names = methods[(owner, name)]
            if name not in names:
                problems.append(rel + ": method looked up by name " + owner + "." + name + " was renamed to " + ", ".join(sorted(names)))
    print("check_r8_reflection: mapping " + os.path.relpath(mapping, ROOT))
    print("  classes looked up by name: " + ", ".join(sorted(n for n, _ in looked_classes)))
    print("  methods looked up by name: " + ", ".join(sorted((c + "." if c else "?.") + n for c, n, _ in looked_methods)))
    for p in problems:
        print("  FAIL " + p)
    print("check_r8_reflection: " + ("FAILED" if problems else "ok"))
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
