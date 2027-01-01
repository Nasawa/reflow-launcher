package dev.nasawa.configlauncher.ui

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.window.DialogWindowProvider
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
 * Recheck 23 group 1 (Claw 431): while a key that was already down when a prompt opened is still held, the prompt ignores
 * every key, Tab included, until that key is released.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class PreHeldKeysR23Test {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val fp1 = "A1B2C3D4".repeat(8)
    private val fp2 = "11223344".repeat(8)
    private val origin = "https://ha.example.com:8123"

    private var trusted = 0
    private var dontTrusted = 0
    private var forgotten = 0
    private var cancelled = 0
    private var showPrompt by mutableStateOf(false)
    /** Deliver the continuing hold to the prompt before Tab (a window that records keys, like MainActivity, needs no such event). */
    private var deliverHold = true
    private var mode = CertPinPrompts.Mode.FirstPin
    private var forget = false

    private fun viewOf(root: Any): View =
        root.javaClass.methods.first { it.name == "getView" && it.parameterCount == 0 }.invoke(root) as View

    private fun roots(): List<View> = rule.onAllNodes(isRoot()).fetchSemanticsNodes().map { viewOf(it.root!! as Any).rootView }

    private fun findCompose(v: View): View? {
        if (v.javaClass.simpleName == "AndroidComposeView") return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findCompose(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun promptWindow(): android.view.Window {
        val cv = findCompose(roots().last())!!
        var p: Any? = cv.parent
        while (p != null) {
            if (p is DialogWindowProvider) return p.window
            p = (p as? View)?.parent
        }
        error("prompt is not in a dialog window")
    }

    private fun send(window: android.view.Window, keyCode: Int, action: Int, repeat: Int = 0, downTime: Long? = null) {
        rule.runOnUiThread {
            val now = android.os.SystemClock.uptimeMillis()
            window.callback.dispatchKeyEvent(KeyEvent(downTime ?: now, now, action, keyCode, repeat))
        }
        rule.waitForIdle()
    }

    private fun focusedTexts(): List<String> =
        rule.onAllNodes(isFocused()).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.Text)?.joinToString().orEmpty() }

    private fun startHome() {
        KeysDown.clear()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        rule.setContent {
            Box(Modifier.fillMaxSize())
            if (showPrompt) MaterialTheme {
                if (forget) ForgetCertDialog(origin, onForget = { forgotten++ }, onCancel = { cancelled++ })
                else {
                    val p = CertPinPrompts.Prompt(origin, if (mode == CertPinPrompts.Mode.FirstPin) fp1 else fp2, mode,
                        previousFingerprint = if (mode == CertPinPrompts.Mode.RePin) fp1 else null)
                    CertPinSheet(p, onTrust = { trusted++ }, onDontTrust = { dontTrusted++ })
                }
            }
        }
        rule.waitForIdle()
    }

    private var heldDownTime = 0L
    private var recordedCanceledUp = false

    /** Enter goes down on home and stays held; the prompt opens; no event of the hold reaches the prompt before [during]. */
    private fun holdEnterThenOpenPrompt(during: (android.view.Window) -> Unit) {
        startHome()
        if (recordedCanceledUp) {
            val w = rule.activity.window
            val original = w.callback
            w.callback = object : android.view.Window.Callback by original {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    KeysDown.record(event)
                    return original.dispatchKeyEvent(event)
                }
            }
        }
        heldDownTime = android.os.SystemClock.uptimeMillis()
        send(rule.activity.window, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, downTime = heldDownTime)
        showPrompt = true
        rule.waitForIdle()
        assertTrue("prompt window opened", roots().size > 1)
        if (deliverHold) send(promptWindow(), KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, repeat = 0, downTime = heldDownTime)
        if (recordedCanceledUp) {
            val w = rule.activity.window
            val original = w.callback
            w.callback = object : android.view.Window.Callback by original {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    KeysDown.record(event)
                    return original.dispatchKeyEvent(event)
                }
            }
            rule.runOnUiThread {
                w.callback.dispatchKeyEvent(KeyEvent(heldDownTime, heldDownTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, 0, 0, 0, KeyEvent.FLAG_CANCELED))
            }
            rule.waitForIdle()
        }
        // Keyboard mode: in touch mode a Tab press does not move focus between buttons on Robolectric.
        rule.runOnUiThread { roots().forEach { windowTouchMode(it, false) } }
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.waitForIdle()
        during(promptWindow())
    }

    private fun tabDuringHoldThenReleaseAndPressEnter(prompt: android.view.Window) {
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, downTime = heldDownTime)
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN)
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP)
    }

    @Test fun forgetDialogIgnoresTabWhileEnterHeldFromBefore() {
        forget = true
        holdEnterThenOpenPrompt { prompt ->
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
            assertEquals("Tab during the hold does not move focus off Cancel", listOf("Cancel"), focusedTexts())
            send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, downTime = heldDownTime)
            assertEquals(listOf(0, 0), listOf(forgotten, cancelled))
        }
    }

    @Test fun firstPinSheetIgnoresTabWhileEnterHeldFromBefore() {
        holdEnterThenOpenPrompt { prompt ->
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
            assertEquals("Tab during the hold does not move focus to Trust certificate", listOf("Don't trust"), focusedTexts())
        }
    }

    @Test fun rePinSheetIgnoresTabWhileEnterHeldFromBefore() {
        mode = CertPinPrompts.Mode.RePin
        holdEnterThenOpenPrompt { prompt ->
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
            assertEquals("Tab during the hold does not move focus to Trust new certificate", listOf("Don't trust"), focusedTexts())
        }
    }

    @Test fun forgetDialogIgnoresArrowsWhileEnterHeldFromBefore() {
        forget = true
        holdEnterThenOpenPrompt { prompt ->
            send(prompt, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_DOWN)
            send(prompt, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_UP)
            assertEquals(listOf("Cancel"), focusedTexts())
        }
    }

    @Test fun tabAfterTheHeldKeyIsReleasedMovesFocus() {
        forget = true
        holdEnterThenOpenPrompt { prompt ->
            send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, downTime = heldDownTime)
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
            assertEquals("after the release Tab works again", listOf("Forget"), focusedTexts())
            assertEquals(listOf(0, 0), listOf(forgotten, cancelled))
        }
    }

    /**
     * The activity window recorded the hold (MainActivity records every key its window gets), so Tab is ignored even
     * before any event of the hold reaches the prompt. This test's activity is a plain ComponentActivity, so it records
     * the same way here.
     */
    @Test fun recordedHoldBlocksTabBeforeTheHoldReachesThePrompt() {
        forget = true
        deliverHold = false
        startHome()
        val w = rule.activity.window
        val original = w.callback
        w.callback = object : android.view.Window.Callback by original {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                KeysDown.record(event)
                return original.dispatchKeyEvent(event)
            }
        }
        heldDownTime = android.os.SystemClock.uptimeMillis()
        send(w, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, downTime = heldDownTime)
        showPrompt = true
        rule.waitForIdle()
        rule.runOnUiThread { roots().forEach { windowTouchMode(it, false) } }
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.waitForIdle()
        promptWindow().let { prompt ->
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
            assertEquals(listOf("Cancel"), focusedTexts())
        }
    }

    @Test fun freshEnterAfterReleaseStillPressesTheSafeButton() {
        holdEnterThenOpenPrompt { prompt ->
            tabDuringHoldThenReleaseAndPressEnter(prompt)
            assertEquals("a fresh Enter after the hold presses Don't trust once", listOf(0, 1), listOf(trusted, dontTrusted))
        }
    }

    private var fakeNow = 10_000L
    // Recheck 24 group 0: KeysDown is shared by the whole test process, so no hold recorded here leaks into a later test.
    @org.junit.Before fun clearKeysDownBefore() { KeysDown.clear() }
    @org.junit.After fun restoreClock() { KeysDown.clock = { android.os.SystemClock.uptimeMillis() }; KeysDown.clear() }

    private fun sendMeta(window: android.view.Window, keyCode: Int, action: Int, meta: Int, downTime: Long) {
        rule.runOnUiThread {
            window.callback.dispatchKeyEvent(KeyEvent(downTime, downTime, action, keyCode, 0, meta))
        }
        rule.waitForIdle()
    }

    /** Hold [keyCode] on home, open the Forget dialog, and hand the prompt to [during]. */
    private fun holdThenOpenForget(keyCode: Int, during: (android.view.Window) -> Unit) {
        forget = true
        startHome()
        val w = rule.activity.window
        val original = w.callback
        w.callback = object : android.view.Window.Callback by original {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                KeysDown.record(event)
                return original.dispatchKeyEvent(event)
            }
        }
        heldDownTime = android.os.SystemClock.uptimeMillis()
        send(w, keyCode, KeyEvent.ACTION_DOWN, downTime = heldDownTime)
        showPrompt = true
        rule.waitForIdle()
        assertTrue("prompt window opened", roots().size > 1)
        // The hold continues into the prompt: its next down reaches the prompt with the original downTime.
        send(promptWindow(), keyCode, KeyEvent.ACTION_DOWN, downTime = heldDownTime)
        rule.runOnUiThread { roots().forEach { windowTouchMode(it, false) } }
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.waitForIdle()
        during(promptWindow())
    }

    /** Grace #569 N1: a held Shift does not block Shift+Tab. */
    @Test fun aHeldShiftDoesNotBlockShiftTab() {
        holdThenOpenForget(KeyEvent.KEYCODE_SHIFT_LEFT) { prompt ->
            sendMeta(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON, android.os.SystemClock.uptimeMillis())
            sendMeta(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON, android.os.SystemClock.uptimeMillis())
            assertTrue("Shift+Tab moved focus off Cancel, focus is " + focusedTexts(), focusedTexts() != listOf("Cancel"))
        }
    }

    /** Grace #569 N1: a held Volume key does not block Tab. */
    @Test fun aHeldVolumeKeyDoesNotBlockTab() {
        holdThenOpenForget(KeyEvent.KEYCODE_VOLUME_UP) { prompt ->
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
            assertEquals("Tab moved focus to Forget", listOf("Forget"), focusedTexts())
        }
    }

    /** Grace #569 N1: a canceled key-up releases the hold. */
    @Test fun aCanceledKeyUpReleasesTheHold() {
        forget = true
        deliverHold = false
        recordedCanceledUp = true
        holdEnterThenOpenPrompt { prompt ->
            // The canceled up went to the activity window only; the prompt never sees it.
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
            send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
            assertEquals("after the canceled up Tab works again", listOf("Forget"), focusedTexts())
            assertEquals(listOf(0, 0), listOf(forgotten, cancelled))
        }
    }

    /** Grace #569 N1: a hold whose up was missed ends after 600 ms without a repeat, and nothing is activated. */
    @Test fun theTimeoutReleasesAMissedKeyUpWithoutActivatingAnything() {
        KeysDown.clock = { fakeNow }
        forget = true
        deliverHold = false
        startHome()
        val w = rule.activity.window
        val original = w.callback
        w.callback = object : android.view.Window.Callback by original {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                KeysDown.record(event)
                return original.dispatchKeyEvent(event)
            }
        }
        heldDownTime = android.os.SystemClock.uptimeMillis()
        send(w, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, downTime = heldDownTime)
        showPrompt = true
        rule.waitForIdle()
        rule.runOnUiThread { roots().forEach { windowTouchMode(it, false) } }
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.waitForIdle()
        val prompt = promptWindow()
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
        assertEquals("before the timeout the missed hold still blocks Tab", listOf("Cancel"), focusedTexts())
        fakeNow += KeysDown.HOLD_TIMEOUT_MS + 1
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
        assertEquals("after the timeout Tab works again", listOf("Forget"), focusedTexts())
        assertEquals(listOf(0, 0), listOf(forgotten, cancelled))
    }

    /** Recheck 24 group 0 (Grace #569 N1): auto-repeats refresh the hold, so a key held past 600 ms by repeats still blocks Tab. */
    @Test fun autoRepeatsKeepTheHoldAlivePastTheTimeout() {
        KeysDown.clock = { fakeNow }
        forget = true
        deliverHold = false
        startHome()
        val w = rule.activity.window
        val original = w.callback
        w.callback = object : android.view.Window.Callback by original {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                KeysDown.record(event)
                return original.dispatchKeyEvent(event)
            }
        }
        heldDownTime = android.os.SystemClock.uptimeMillis()
        send(w, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, downTime = heldDownTime)
        showPrompt = true
        rule.waitForIdle()
        rule.runOnUiThread { roots().forEach { windowTouchMode(it, false) } }
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        rule.waitForIdle()
        val prompt = promptWindow()
        // Repeats every 400 ms: each gap is within the timeout, but the hold lasts well past 600 ms in total.
        for (r in 1..4) {
            fakeNow += 400
            send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, repeat = r, downTime = heldDownTime)
        }
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
        assertEquals("a hold kept alive by repeats past 600 ms still blocks Tab", listOf("Cancel"), focusedTexts())
        assertEquals(listOf(0, 0), listOf(forgotten, cancelled))
    }
}
