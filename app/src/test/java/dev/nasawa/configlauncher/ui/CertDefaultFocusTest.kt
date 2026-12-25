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
import org.junit.Assert.assertTrue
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
    private var safeFocusRequests = 0

    @org.junit.After fun clearRequestHook() { safeInitialFocusRequested = null }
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
            cv.dispatchKeyEvent(android.view.KeyEvent(android.os.SystemClock.uptimeMillis(), android.os.SystemClock.uptimeMillis(), android.view.KeyEvent.ACTION_DOWN, keyCode, 0, meta))
            cv.dispatchKeyEvent(android.view.KeyEvent(android.os.SystemClock.uptimeMillis(), android.os.SystemClock.uptimeMillis(), android.view.KeyEvent.ACTION_UP, keyCode, 0, meta))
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
        // Compose key input stamps downTime from the test clock, which is not SystemClock.uptimeMillis.
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = true)
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = false)
        assertEquals(listOf(0, 1), listOf(forgotten, cancelled))
    }

    @Test fun focusStaysOnTheSafeButtonWhenAKeyLeavesTouchMode() {
        showForget()
        leaveTouchMode()
        assertEquals(listOf("Cancel"), focusedTexts())
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = true)
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = false)
        assertEquals(listOf(0, 1), listOf(forgotten, cancelled))
    }

    @Test fun sheetFocusStaysOnDontTrustWhenAKeyLeavesTouchMode() {
        showSheet(CertPinPrompts.Mode.RePin)
        leaveTouchMode()
        assertEquals(listOf("Don't trust"), focusedTexts())
        pressOnFocused(Key.Enter)
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
    }

    /** Sends one key action straight to the prompt window's view, as the device delivers hardware keys. */
    private var sendDownTime: Long? = null

    private fun sendKey(keyCode: Int, down: Boolean, repeat: Int = 0) {
        rule.runOnUiThread {
            val cv = findCompose(roots().last())!!
            val action = if (down) android.view.KeyEvent.ACTION_DOWN else android.view.KeyEvent.ACTION_UP
            cv.dispatchKeyEvent(android.view.KeyEvent(sendDownTime ?: android.os.SystemClock.uptimeMillis(), android.os.SystemClock.uptimeMillis(), action, keyCode, repeat))
        }
        rule.waitForIdle()
    }

    /**
     * A device's first key press after touch: the down arrives in touch mode, the down takes the window out of touch
     * mode, and the up arrives after that.
     */
    private fun pressAcrossTouchExit(keyCode: Int, repeats: Int = 0, release: Boolean = true) {
        sendKey(keyCode, down = true)
        leaveTouchMode()
        repeat(repeats) { sendKey(keyCode, down = true, repeat = it + 1) }
        if (release) sendKey(keyCode, down = false)
    }

    @Test fun firstEnterAfterTouchActivatesDontTrustOnce() {
        showSheet(CertPinPrompts.Mode.FirstPin)
        pressAcrossTouchExit(android.view.KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
        assertEquals(listOf("Don't trust"), focusedTexts())
    }

    @Test fun firstEnterAfterTouchActivatesCancelOnce() {
        showForget()
        pressAcrossTouchExit(android.view.KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf(0, 1), listOf(forgotten, cancelled))
        assertEquals("focus ends on Cancel itself", listOf("Cancel"), focusedTexts())
    }

    @Test fun heldFirstEnterAfterTouchFiresOnce() {
        showSheet(CertPinPrompts.Mode.RePin)
        pressAcrossTouchExit(android.view.KeyEvent.KEYCODE_ENTER, repeats = 3)
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
    }

    @Test fun heldEnterInTouchModeFiresOnce() {
        showForget()
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = true)
        repeat(3) { sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = true, repeat = it + 1) }
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = false)
        assertEquals(listOf(0, 1), listOf(forgotten, cancelled))
    }

    @Test fun enterDownOnlyDoesNotFire() {
        showSheet(CertPinPrompts.Mode.FirstPin)
        pressAcrossTouchExit(android.view.KeyEvent.KEYCODE_ENTER, release = false)
        assertEquals(listOf(0, 0), listOf(trusted, dontTrusted))
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = false)
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
    }

    @Test fun spaceAfterTouchFiresDontTrustOnce() {
        showSheet(CertPinPrompts.Mode.FirstPin)
        pressAcrossTouchExit(android.view.KeyEvent.KEYCODE_SPACE)
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
    }

    @Test fun dpadCentreAfterTouchFiresDontTrustOnce() {
        showSheet(CertPinPrompts.Mode.FirstPin)
        pressAcrossTouchExit(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
    }

    @Test fun numpadEnterAfterTouchFiresDontTrustOnce() {
        showSheet(CertPinPrompts.Mode.FirstPin)
        pressAcrossTouchExit(android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
    }

    @Test fun enterHeldFromBeforeThePromptOpenedFiresNothingWhenReleased() {
        // Grace #550 X3: a key held down before the prompt opened reaches it only as repeats (repeatCount > 0) and the up.
        // Repeats must not arm the press, so the release fires nothing.
        showSheet(CertPinPrompts.Mode.FirstPin)
        // Repeats and the up of a hold that began before the prompt keep that press's downTime, which is earlier.
        sendDownTime = 0L
        repeat(3) { sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = true, repeat = it + 1) }
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = false)
        sendDownTime = null
        assertEquals(listOf(0, 0), listOf(trusted, dontTrusted))
        assertEquals(listOf("Don't trust"), focusedTexts())
        // A real press afterwards still works.
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = true)
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = false)
        assertEquals(listOf(0, 1), listOf(trusted, dontTrusted))
    }

    @Test fun strayKeyUpWithoutDownFiresNothing() {
        showForget()
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = false)
        assertEquals(listOf(0, 0), listOf(forgotten, cancelled))
    }

    /** The retry loop runs once per frame, so step frames by hand instead of letting the clock run ahead. */
    private fun stepFrames(n: Int) {
        repeat(n) { rule.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
    }

    @Test fun retryLoopStopsOnceFocusHasLanded() {
        safeInitialFocusRequested = { safeFocusRequests++ }
        showForget()
        stepFrames(3)
        assertEquals(listOf("Cancel"), focusedTexts())
        val landed = safeFocusRequests
        stepFrames(80)
        assertEquals("no further focus requests after landing", landed, safeFocusRequests)
        // The loop stops at the first successful request, so only a handful of requests happen in all.
        assertTrue("only a few requests in all, got $landed", landed <= 5)
    }

    @Test fun retryLoopStopsOnceFocusHasLandedEvenAfterMovingOn() {
        safeInitialFocusRequested = { safeFocusRequests++ }
        showForget()
        leaveTouchMode()
        assertEquals(listOf("Cancel"), focusedTexts())
        val landed = safeFocusRequests
        // Move focus to Forget by keyboard while the retries (up to 60 frames) could still be running.
        dispatchKey(android.view.KeyEvent.KEYCODE_TAB)
        assertEquals(listOf("Forget"), focusedTexts())
        stepFrames(80)
        assertEquals("focus is not pulled back to Cancel", listOf("Forget"), focusedTexts())
        assertEquals("no further focus requests after landing", landed, safeFocusRequests)
        // The loop stops at the first successful request, so only a handful of requests happen in all.
        assertTrue("only a few requests in all, got $landed", landed <= 5)
    }

    @Test fun tabAfterTheFirstEnterIsReleasedMovesFromCancelToForget() {
        // Grace #550 N2 (X4): once the first Enter after touch is released, the press is forgotten and the wrapper leaves,
        // so focus is on Cancel itself and Tab moves on to Forget.
        showForget()
        pressAcrossTouchExit(android.view.KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf(0, 1), listOf(forgotten, cancelled))
        assertEquals(listOf("Cancel"), focusedTexts())
        dispatchKey(android.view.KeyEvent.KEYCODE_TAB)
        assertEquals("Tab moves focus from Cancel to Forget", listOf("Forget"), focusedTexts())
    }

    @Test fun tabWhileTheFirstEnterIsHeldLeavesFocusOnAButton() {
        // Grace #550 N3: Tab while Enter is still held moves focus off the wrapper; the held press is forgotten, so the
        // wrapper leaves and focus stays on a button instead of being lost with the wrapper.
        showSheet(CertPinPrompts.Mode.FirstPin)
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = true)
        leaveTouchMode()
        dispatchKey(android.view.KeyEvent.KEYCODE_TAB)
        val during = focusedTexts()
        sendKey(android.view.KeyEvent.KEYCODE_ENTER, down = false)
        assertTrue("something stays focused after Tab while Enter is held, got $during", during.isNotEmpty())
        assertTrue("something stays focused after Enter is released, got ${focusedTexts()}", focusedTexts().isNotEmpty())
    }
}
