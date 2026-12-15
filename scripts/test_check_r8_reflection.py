#!/usr/bin/env python3
"""Tests for scripts/check_r8_reflection.py (#516)."""
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "check_r8_reflection.py")

OK = """androidx.compose.ui.node.DelegatableNodeKt -> androidx.compose.ui.node.DelegatableNodeKt:
    androidx.compose.ui.node.LayoutNode requireLayoutNode(androidx.compose.ui.node.DelegatableNode) -> requireLayoutNode
androidx.compose.ui.node.LayoutNode -> androidx.compose.ui.node.LayoutNode:
androidx.compose.ui.node.DelegatableNode -> androidx.compose.ui.node.DelegatableNode:
    int getSemanticsId() -> getSemanticsId
    androidx.compose.ui.node.Owner getOwner$ui() -> getOwner$ui
"""


def run(mapping_text):
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as f:
        f.write(mapping_text)
    try:
        return subprocess.run([sys.executable, SCRIPT, f.name], capture_output=True, text=True)
    finally:
        os.unlink(f.name)


class CheckR8ReflectionTest(unittest.TestCase):
    def test_kept_names_pass(self):
        r = run(OK)
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_renamed_method_fails(self):
        r = run(OK.replace("getSemanticsId() -> getSemanticsId", "getSemanticsId() -> a"))
        self.assertEqual(1, r.returncode)
        self.assertIn("getSemanticsId was renamed to a", r.stdout)

    def test_removed_method_fails(self):
        r = run(OK.replace("    int getSemanticsId() -> getSemanticsId\n", ""))
        self.assertEqual(1, r.returncode)
        self.assertIn("getSemanticsId is not in the R8 output", r.stdout)

    def test_renamed_class_fails(self):
        r = run(OK.replace("DelegatableNodeKt -> androidx.compose.ui.node.DelegatableNodeKt", "DelegatableNodeKt -> a.b"))
        self.assertEqual(1, r.returncode)
        self.assertIn("DelegatableNodeKt was renamed", r.stdout)

    def test_missing_mapping_fails(self):
        r = subprocess.run([sys.executable, SCRIPT, "/nonexistent/mapping.txt"], capture_output=True, text=True)
        self.assertEqual(1, r.returncode)


if __name__ == "__main__":
    unittest.main()
