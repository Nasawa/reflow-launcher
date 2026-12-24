#!/usr/bin/env python3
"""Recheck 21 slice 1: reads a `uiautomator dump` XML file and checks which node has input focus.

Usage: cert_focus_check.py <dump.xml> <expected text> [<other button text> ...]
       cert_focus_check.py --touch-mode <dumpsys-window.txt>
         Exit 0 when every mInTouchMode= in the dumpsys output is true (and there is at least one), 1 otherwise.
Exit 0 when the focused node is the button whose text is <expected text> (the node itself or a focused
descendant of it), 1 otherwise. Prints the focused nodes it found. A focused node whose subtree also holds one
of the <other button text>s is a container (or the whole window), not that button, and does not count.
"""
import sys
import xml.etree.ElementTree as ET


def focused_labels(path, others=(), argv_expected=None):
    """Labels (text or content-desc) of every focused node, plus those of its ancestors, as a list of sets."""
    root = ET.parse(path).getroot()
    parent = {c: p for p in root.iter() for c in p}
    out = []
    for n in root.iter("node"):
        if n.get("focused") != "true":
            continue
        labels = set()
        for d in n.iter("node"):
            for k in ("text", "content-desc"):
                v = (d.get(k) or "").strip()
                if v:
                    labels.add(v)
        # A focused text node inside the button: take the nearest ancestor that carries a label.
        if not labels:
            cur = parent.get(n)
            while cur is not None and not labels:
                for k in ("text", "content-desc"):
                    v = (cur.get(k) or "").strip()
                    if v:
                        labels.add(v)
                cur = parent.get(cur)
        if any(o in labels for o in others if o != argv_expected):
            labels = labels | {"<container>"}
        out.append(labels)
    return out


def touch_mode(path):
    import re
    vals = re.findall(r"mInTouchMode=(true|false)", open(path, encoding="utf-8", errors="replace").read())
    print("mInTouchMode:", vals or "not found")
    return 0 if vals and all(v == "true" for v in vals) else 1


def main(argv):
    if len(argv) == 3 and argv[1] == "--touch-mode":
        return touch_mode(argv[2])
    if len(argv) < 3:
        print(__doc__, file=sys.stderr)
        return 2
    found = focused_labels(argv[1], argv[3:], argv[2])
    print("focused:", [sorted(s) for s in found] or "nothing")
    return 0 if any(argv[2] in s and "<container>" not in s for s in found) else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
