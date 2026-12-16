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


# #518: the app no longer looks these names up (AccessibilityFocus.kt uses public API only), so the tests check a sample
# source tree that does, instead of the app's own sources.
SAMPLE_SRC = """package sample
fun f() {
    val m = Class.forName("androidx.compose.ui.node.DelegatableNodeKt")
        .getMethod("requireLayoutNode", Class.forName("androidx.compose.ui.node.DelegatableNode"))
    val id = layout.javaClass.getMethod("getSemanticsId").invoke(layout)
    val owner = layout.javaClass.getMethod("getOwner\\$ui").invoke(layout)
}
"""


def run(mapping_text, source=SAMPLE_SRC):
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as f:
        f.write(mapping_text)
    d = tempfile.mkdtemp()
    try:
        with open(os.path.join(d, "Sample.kt"), "w") as g:
            g.write(source)
        return subprocess.run([sys.executable, SCRIPT, f.name, "--src", d], capture_output=True, text=True)
    finally:
        os.unlink(f.name)
        for n in os.listdir(d):
            os.unlink(os.path.join(d, n))
        os.rmdir(d)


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

    def test_renamed_class_passes_when_still_present(self):
        # R8 rewrites a constant Class.forName into a class reference, so a renamed class is still found.
        r = run(OK.replace("DelegatableNode -> androidx.compose.ui.node.DelegatableNode", "DelegatableNode -> a90"))
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_removed_class_fails(self):
        r = run(OK.replace("androidx.compose.ui.node.DelegatableNode -> androidx.compose.ui.node.DelegatableNode:" + chr(10), ""))
        self.assertEqual(1, r.returncode)
        self.assertIn("DelegatableNode is not in the R8 output", r.stdout)

    def test_sources_without_lookups_pass_even_if_names_are_renamed(self):
        # #518: with no lookup by name in the sources, renaming those Compose internals is not a problem.
        r = run(OK.replace("getSemanticsId() -> getSemanticsId", "getSemanticsId() -> a"), source="package sample\nfun f() = 1\n")
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_the_app_no_longer_looks_up_compose_internals_by_name(self):
        # #518: AccessibilityFocus.kt finds the semantics node through public API.
        root = os.path.dirname(HERE)
        for base, _, files in os.walk(os.path.join(root, "app", "src", "main")):
            for n in files:
                if n.endswith((".kt", ".java")):
                    with open(os.path.join(base, n), encoding="utf-8") as fh:
                        text = fh.read()
                    self.assertNotIn("Class.forName(", text, n)
                    self.assertNotIn("requireLayoutNode", text, n)

    def test_missing_mapping_fails(self):
        r = subprocess.run([sys.executable, SCRIPT, "/nonexistent/mapping.txt"], capture_output=True, text=True)
        self.assertEqual(1, r.returncode)


if __name__ == "__main__":
    unittest.main()
