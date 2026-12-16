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


# #518: the app no longer looks names up (AccessibilityFocus.kt uses public API only), so the tests that check how lookups
# are judged run against this sample source tree, which looks the names in OK up the way the app used to.
SAMPLE = {"Sample.kt": """package sample
fun f() {
    val m = Class.forName("androidx.compose.ui.node.DelegatableNodeKt")
        .getMethod("requireLayoutNode", Class.forName("androidx.compose.ui.node.DelegatableNode"))
    val id = layout.javaClass.getMethod("getSemanticsId").invoke(layout)
    val owner = layout.javaClass.getMethod("getOwner\\$ui").invoke(layout)
}
"""}


def run(mapping_text, src=SAMPLE):
    """Runs the check on [mapping_text] against [src] (file name -> Kotlin text); src=None checks the app's own sources."""
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False) as f:
        f.write(mapping_text)
    d = None
    try:
        args = [sys.executable, SCRIPT, f.name]
        if src is not None:
            d = tempfile.mkdtemp()
            for name, text in src.items():
                with open(os.path.join(d, name), "w") as g:
                    g.write(text)
            args += ["--src", d]
        return subprocess.run(args, capture_output=True, text=True)
    finally:
        os.unlink(f.name)
        if d:
            for n in os.listdir(d):
                os.unlink(os.path.join(d, n))
            os.rmdir(d)


TWO = """a.b.Looked -> a.b.Looked:
    void target() -> x
a.b.Other -> a.b.Other:
    void target() -> target
"""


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

    # Grace #516 nit (a): the method is checked in the class it is looked up on, not by its bare name in any class.
    def test_method_renamed_in_its_class_but_kept_elsewhere_fails(self):
        src = {"A.kt": 'val m = Class.forName("a.b.Looked")\n    .getMethod("target")\n'}
        r = run(TWO, src)
        self.assertEqual(1, r.returncode, r.stdout)
        self.assertIn("a.b.Looked.target was renamed to x", r.stdout)

    def test_method_kept_in_its_class_passes_even_if_renamed_elsewhere(self):
        src = {"A.kt": 'val c = Class.forName("a.b.Other")\nval m = c.getMethod("target")\n'}
        r = run(TWO, src)
        self.assertEqual(0, r.returncode, r.stdout)

    def test_class_literal_receiver_is_used(self):
        src = {"A.kt": 'val m = a.b.Looked::class.java.getDeclaredMethod("target")\n'}
        r = run(TWO, src)
        self.assertEqual(1, r.returncode, r.stdout)
        self.assertIn("a.b.Looked.target", r.stdout)

    def test_unknown_receiver_needs_every_class_with_that_method_to_keep_it(self):
        src = {"A.kt": 'val m = thing.javaClass.getMethod("target")\n'}
        r = run(TWO, src)
        self.assertEqual(1, r.returncode, r.stdout)
        self.assertIn("a.b.Looked.target was renamed to x", r.stdout)

    def test_framework_class_lookup_is_not_checked_against_the_mapping(self):
        src = {"A.kt": 'val m = Class.forName("android.view.View").getMethod("getViewRootImpl")\n'}
        r = run(TWO.replace("a.b.Looked", "a.b.Z"), src)
        # The class lookup itself is still listed (it is not in this mapping) but the method on a framework class is skipped.
        self.assertNotIn("getViewRootImpl is not", r.stdout)

    # Grace #516 nit (b): #497's dynamic-proxy pattern.
    def test_dynamic_proxy_dispatching_on_method_names_fails(self):
        src = {"P.kt": 'val l = java.lang.reflect.Proxy.newProxyInstance(cl, arrayOf(i)) { _, m, _ ->\n    if (m.name == "onFocus") hit()\n    null\n}\n'}
        r = run(OK, src)
        self.assertEqual(1, r.returncode, r.stdout)
        self.assertIn("newProxyInstance", r.stdout)
        self.assertIn("dispatches on a proxied method's name", r.stdout)

    def test_dynamic_proxy_with_when_on_the_name_fails(self):
        src = {"P.kt": 'val l = Proxy.newProxyInstance(cl, arrayOf(i)) { _, method, _ ->\n    when (method.name) { "a" -> 1 }\n}\n'}
        r = run(OK, src)
        self.assertEqual(1, r.returncode, r.stdout)
        self.assertIn("dispatches on a proxied method's name", r.stdout)

    def test_java_net_proxy_is_not_a_dynamic_proxy(self):
        src = {"F.kt": 'val s = java.net.Socket(java.net.Proxy.NO_PROXY)\nval same = it.name == "x"\n'}
        r = run(OK, src)
        self.assertEqual(0, r.returncode, r.stdout)

    # Grace #516 nit (c): the bans on Compose internals and the hidden touch-mode call.
    def test_compose_focus_access_is_banned(self):
        r = run(OK, {"C.kt": "object ComposeFocusAccess\n"})
        self.assertEqual(1, r.returncode, r.stdout)
        self.assertIn("still uses ComposeFocusAccess", r.stdout)

    def test_ensure_touch_mode_is_banned(self):
        r = run(OK, {"T.kt": 'root.javaClass.getDeclaredMethod("ensureTouchMode", Boolean::class.javaPrimitiveType)\n'})
        self.assertEqual(1, r.returncode, r.stdout)
        self.assertIn("still uses ensureTouchMode", r.stdout)

    def test_reflective_get_declared_method_next_to_compose_is_banned(self):
        r = run(OK, {"R.kt": 'import androidx.compose.ui.Modifier\nval m = thing.javaClass.getDeclaredMethod("hidden")\n'})
        self.assertEqual(1, r.returncode, r.stdout)
        self.assertIn("reflective getDeclaredMethod", r.stdout)

    def test_a_clean_source_tree_passes(self):
        r = run(OK, {"Clean.kt": "fun f() = 1\n"})
        self.assertEqual(0, r.returncode, r.stdout)

    # #518: AccessibilityFocus.kt finds the semantics node through public API, so the app looks nothing up by name.

    def test_the_app_no_longer_looks_up_compose_internals_by_name(self):
        root = os.path.dirname(HERE)
        for base, _, files in os.walk(os.path.join(root, "app", "src", "main")):
            for n in files:
                if n.endswith((".kt", ".java")):
                    with open(os.path.join(base, n), encoding="utf-8") as fh:
                        text = fh.read()
                    self.assertNotIn("Class.forName(", text, n)
                    self.assertNotIn("requireLayoutNode", text, n)
                    self.assertNotIn("getMethod(", text, n)
                    self.assertNotIn("getSemanticsId", text, n)

    def test_sources_without_lookups_pass_even_if_those_compose_names_are_renamed(self):
        renamed = OK.replace("getSemanticsId() -> getSemanticsId", "getSemanticsId() -> a")
        r = run(renamed, {"Clean.kt": "fun f() = 1\n"})
        self.assertEqual(0, r.returncode, r.stdout + r.stderr)

    def test_missing_mapping_fails(self):
        r = subprocess.run([sys.executable, SCRIPT, "/nonexistent/mapping.txt"], capture_output=True, text=True)
        self.assertEqual(1, r.returncode)


if __name__ == "__main__":
    unittest.main()
