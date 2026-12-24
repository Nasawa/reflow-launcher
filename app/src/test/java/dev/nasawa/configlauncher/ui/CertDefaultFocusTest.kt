package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.platform.app.InstrumentationRegistry
import dev.nasawa.configlauncher.fetch.CertPinPrompts
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Recheck 21 slice 1: the TOFU prompts focus their safe button (`Don't trust`, `Cancel`) even when the window is in touch
 * mode, and in the Forget certificate dialog `Cancel` is first in Tab order.
 *
 * Touch mode is set through the public `Instrumentation.setInTouchMode(true)` before the prompt opens, so the prompt's own
 * window starts in touch mode (the tests check that it did). Robolectric's windows otherwise start outside touch mode,
 * where Material buttons can take focus, which is why the older focus tests passed while the phone focused nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class CertDefaultFocusTest {
    @get:Rule val rule = createComposeRule()
    private val fp1 = "A1B2C3D4".repeat(8)
    private val fp2 = "11223344".repeat(8)
    private val origin = "https://ha.example.com:8123"

    private var trusted = 0
    private var dontTrusted = 0
    private var forgotten = 0
    private var cancelled = 0

    private fun touchMode() = InstrumentationRegistry.getInstrumentation().setInTouchMode(true)

    private fun viewOf(root: Any): View =
        root.javaClass.methods.first { it.name == "getView" && it.parameterCount == 0 }.invoke(root) as View

    private fun roots(): List<View> = rule.onAllNodes(isRoot()).fetchSemanticsNodes().map { viewOf(it.root!! as Any).rootView }

    /** The prompt lives in its own window (the last root); it must be in touch mode for the test to mean anything. */
    private fun assertPromptWindowInTouchMode() {
        assertEquals("prompt window is in touch mode", true, roots().last().isInTouchMode)
    }

    private fun focusedTexts(): List<String> =
        rule.onAllNodes(isFocused()).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.Text)?.joinToString().orEmpty() }

    private fun showSheet(mode: CertPinPrompts.Mode) {
        touchMode()
        val p = CertPinPrompts.Prompt(origin, if (mode == CertPinPrompts.Mode.FirstPin) fp1 else fp2, mode,
            previousFingerprint = if (mode == CertPinPrompts.Mode.RePin) fp1 else null)
        rule.setContent { MaterialTheme { CertPinSheet(p, onTrust = { trusted++ }, onDontTrust = { dontTrusted++ }) } }
        rule.waitForIdle()
        assertPromptWindowInTouchMode()
    }

    private fun showForget() {
        touchMode()
        rule.setContent { MaterialTheme { ForgetCertDialog(origin, onForget = { forgotten++ }, onCancel = { cancelled++ }) } }
        rule.waitForIdle()
        assertPromptWindowInTouchMode()
    }

    /** Leaves touch mode on every window, as the first hardware key press does before the key is delivered. */
    private fun leaveTouchMode() {
        rule.runOnUiThread { roots().forEach { windowTouchMode(it, false) } }
        rule.waitForIdle()
    }

    private fun pressOnFocused(key: Key) {
        rule.onNode(isFocused()).performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    /**
     * Test-only: clears Compose focus in the dialog's own window, reached through the public `RootForTest.view`.
     * Compose's focus owner is internal, so this reaches it by reflection (test code only).
     * It only works while the window is in touch mode (outside touch mode the clear did not take in Robolectric).
     */
    private fun clearDialogFocus() {
        rule.runOnUiThread {
            val cv = findCompose(roots().last())!!
            val owner = cv.javaClass.methods.first { it.name == "getFocusOwner" }.invoke(cv)!!
            owner.javaClass.methods.first { it.name == "clearFocus" && it.parameterCount == 1 && it.parameterTypes[0] == Boolean::class.javaPrimitiveType }.invoke(owner, true)
        }
        rule.waitForIdle()
    }
    private fun findCompose(v: View): View? {
        if (v.javaClass.simpleName == "AndroidComposeView") return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findCompose(v.getChildAt(i))?.let { return it }
        return null
    }
    /** Sends [keyCode] (with Shift if [shift]) straight to the dialog window's view, so it works with nothing focused. */
    private fun dispatchKey(keyCode: Int, shift: Boolean = false) {
        rule.runOnUiThread {
            val cv = findCompose(roots().last())!!
            val meta = if (shift) android.view.KeyEvent.META_SHIFT_ON or android.view.KeyEvent.META_SHIFT_LEFT_ON else 0
            cv.dispatchKeyEvent(android.view.KeyEvent(0L, 0L, android.view.KeyEvent.ACTION_DOWN, keyCode, 0, meta))
            cv.dispatchKeyEvent(android.view.KeyEvent(0L, 0L, android.view.KeyEvent.ACTION_UP, keyCode, 0, meta))
        }
        rule.waitForIdle()
    }

    @Test fun tabThenEnterWithNothingFocusedCancelsTheForgetDialog() {
        showForget()
        clearDialogFocus()
        assertEquals("nothing focused", emptyList<String>(), focusedTexts())
        dispatchKey(android.view.KeyEvent.KEYCODE_TAB)
        assertEquals("first Tab lands on Cancel", listOf("Cancel"), focusedTexts())
        dispatchKey(android.view.KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf(0, 1), listOf(forgotten, cancelled))
    }

    @Test fun tabFromCancelMovesToForgetAndShiftTabReturnsToCancel() {
        showForget()
        // Keyboard mode: in touch mode a Tab press does not move focus between the buttons on Robolectric.
        leaveTouchMode()
        assertEquals(listOf("Cancel"), focusedTexts())
        dispatchKey(android.view.KeyEvent.KEYCODE_TAB)
        assertEquals(listOf("Forget"), focusedTexts())
        dispatchKey(android.view.KeyEvent.KEYCODE_TAB, shift = true)
        assertEquals(listOf("Cancel"), focusedTexts())
        dispatchKey(android.view.KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf(0, 1), listOf(forgotten, cancelled))
    }

    @Test fun firstPinSheetFocusesDontTrustInTouchMode() {
        showSheet(CertPinPrompts.Mode.FirstPin)
        assertEquals(listOf("Don't trust"), focusedTexts())
    }

    @Test fun changedCertificateSheetFocusesDontTrustInTouchMode() {
        showSheet(CertPinPrompts.Mode.RePin)
        assertEquals(listOf("Don't trust"), focusedTexts())
    }

    @Test fun forgetDialogFocusesCancelInTouchMode() {
        showForget()
        assertEquals(listOf("Cancel"), focusedTexts())
    }

    @Test fun enterOnTheTouchModeFocusedDontTrustActivatesIt() {
        showSheet(CertPinPrompts.Mode.FirstPin)
        pressOnFocused(Key.Enter)
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
    }

    @Test fun enterOnTheTouchModeFocusedCancelCancels() {
        showForget()
        pressOnFocused(Key.Enter)
        assertEquals(listOf(0, 1), listOf(forgotten, cancelled))
    }

    @Test fun focusStaysOnTheSafeButtonWhenAKeyLeavesTouchMode() {
        showForget()
        leaveTouchMode()
        assertEquals(listOf("Cancel"), focusedTexts())
        pressOnFocused(Key.Enter)
        assertEquals(listOf(0, 1), listOf(forgotten, cancelled))
    }

    @Test fun sheetFocusStaysOnDontTrustWhenAKeyLeavesTouchMode() {
        showSheet(CertPinPrompts.Mode.RePin)
        leaveTouchMode()
        assertEquals(listOf("Don't trust"), focusedTexts())
        pressOnFocused(Key.Enter)
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
    }
}
