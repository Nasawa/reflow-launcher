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
 * Recheck 22 slice 5: an activation key held before a certificate prompt opens must not press the safe button when it
 * is released. On a device the hold reaches the new window as a fresh down (repeatCount 0), not as a repeat, so these
 * tests send that fresh down to the prompt window after it opens.
 *
 * Keys are sent through each window's Window.Callback, which is where the device delivers them and where held keys
 * are recorded. MainActivity records keys on its window callback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class HeldEnterAcrossPromptR22Test {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    // Recheck 24 group 0: this test sends keys through a window callback that records held keys in the shared KeysDown.
    @org.junit.Before fun clearKeysDownBefore() { KeysDown.clear() }
    @org.junit.After fun clearKeysDownAfter() { KeysDown.clear() }

    private val fp1 = "A1B2C3D4".repeat(8)
    private val fp2 = "11223344".repeat(8)
    private val origin = "https://ha.example.com:8123"

    private var trusted = 0
    private var dontTrusted = 0
    private var forgotten = 0
    private var cancelled = 0
    private var showPrompt by mutableStateOf(false)
    private var mode = CertPinPrompts.Mode.FirstPin
    private var forget = false
    private var showSheet by mutableStateOf(false)

    private fun viewOf(root: Any): View =
        root.javaClass.methods.first { it.name == "getView" && it.parameterCount == 0 }.invoke(root) as View

    private fun roots(): List<View> = rule.onAllNodes(isRoot()).fetchSemanticsNodes().map { viewOf(it.root!! as Any).rootView }

    private fun findCompose(v: View): View? {
        if (v.javaClass.simpleName == "AndroidComposeView") return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findCompose(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun activityWindow(): android.view.Window = rule.activity.window

    private fun promptWindow(): android.view.Window {
        val cv = findCompose(roots().last())!!
        var p: Any? = cv.parent
        while (p != null) {
            if (p is DialogWindowProvider) return p.window
            p = (p as? View)?.parent
        }
        error("prompt is not in a dialog window")
    }

    /** downTime of the hold that starts on home, kept by the repeats and the up that continue it. */
    private var heldDownTime = 0L

    private fun send(window: android.view.Window, keyCode: Int, action: Int, repeat: Int = 0, downTime: Long? = null) {
        rule.runOnUiThread {
            val now = android.os.SystemClock.uptimeMillis()
            val dt = downTime ?: now
            window.callback.dispatchKeyEvent(KeyEvent(dt, now, action, keyCode, repeat))
        }
        rule.waitForIdle()
    }

    private fun focusedTexts(): List<String> =
        rule.onAllNodes(isFocused()).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.Text)?.joinToString().orEmpty() }

    private fun promptShowing(): Boolean = roots().size > 1

    private fun startHome() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
        rule.setContent {
            Box(Modifier.fillMaxSize())
            if (showSheet) MaterialTheme {
                androidx.compose.material3.AlertDialog(onDismissRequest = { showSheet = false }, confirmButton = {}, text = { androidx.compose.material3.Text("Item sheet") })
            }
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

    private fun openPrompt() {
        showPrompt = true
        rule.waitForIdle()
        assertTrue("prompt window opened", promptShowing())
    }

    /** Hold [keyCode] on home, open the prompt, then the device delivers the hold to the new window as a fresh down. */
    private fun heldBeforePromptThenRelease(keyCode: Int, repeatsInPrompt: Int = 1) {
        heldDownTime = android.os.SystemClock.uptimeMillis()
        send(activityWindow(), keyCode, KeyEvent.ACTION_DOWN, downTime = heldDownTime)
        openPrompt()
        val prompt = promptWindow()
        // The continuing hold keeps its original downTime, even when delivered as a down with repeatCount 0.
        send(prompt, keyCode, KeyEvent.ACTION_DOWN, repeat = 0, downTime = heldDownTime)
        repeat(repeatsInPrompt) { send(prompt, keyCode, KeyEvent.ACTION_DOWN, repeat = it + 1, downTime = heldDownTime) }
        send(prompt, keyCode, KeyEvent.ACTION_UP, downTime = heldDownTime)
    }

    private fun freshPress(keyCode: Int) {
        val prompt = promptWindow()
        send(prompt, keyCode, KeyEvent.ACTION_DOWN)
        send(prompt, keyCode, KeyEvent.ACTION_UP)
    }

    @Test fun enterHeldBeforeFirstPinSheetThenReleasedFiresNothing() {
        startHome()
        heldBeforePromptThenRelease(KeyEvent.KEYCODE_ENTER)
        assertEquals("releasing Enter held from before the sheet presses nothing", listOf(0, 0), listOf(trusted, dontTrusted))
        assertTrue("the sheet stays open", promptShowing())
        assertEquals(listOf("Don't trust"), focusedTexts())
    }

    @Test fun enterHeldBeforeRePinSheetThenReleasedFiresNothing() {
        mode = CertPinPrompts.Mode.RePin
        startHome()
        heldBeforePromptThenRelease(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf(0, 0), listOf(trusted, dontTrusted))
        assertTrue("the sheet stays open", promptShowing())
    }

    @Test fun spaceHeldBeforeFirstPinSheetThenReleasedFiresNothing() {
        startHome()
        heldBeforePromptThenRelease(KeyEvent.KEYCODE_SPACE)
        assertEquals(listOf(0, 0), listOf(trusted, dontTrusted))
        assertTrue("the sheet stays open", promptShowing())
    }

    @Test fun centreHeldBeforeRePinSheetThenReleasedFiresNothing() {
        mode = CertPinPrompts.Mode.RePin
        startHome()
        heldBeforePromptThenRelease(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf(0, 0), listOf(trusted, dontTrusted))
        assertTrue("the sheet stays open", promptShowing())
    }

    @Test fun numpadEnterHeldBeforeFirstPinSheetThenReleasedFiresNothing() {
        startHome()
        heldBeforePromptThenRelease(KeyEvent.KEYCODE_NUMPAD_ENTER)
        assertEquals(listOf(0, 0), listOf(trusted, dontTrusted))
        assertTrue("the sheet stays open", promptShowing())
    }

    @Test fun freshEnterAfterTheHeldReleaseFiresOnce() {
        startHome()
        heldBeforePromptThenRelease(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf(0, 0), listOf(trusted, dontTrusted))
        freshPress(KeyEvent.KEYCODE_ENTER)
        assertEquals("a fresh press after the prompt opened fires once", listOf(0, 1), listOf(trusted, dontTrusted))
    }

    @Test fun freshEnterAfterOpeningFiresOnce() {
        startHome()
        heldBeforePromptThenRelease(KeyEvent.KEYCODE_ENTER)
        assertEquals("the hold from before the sheet fires nothing", listOf(0, 0), listOf(trusted, dontTrusted))
        freshPress(KeyEvent.KEYCODE_ENTER)
        assertEquals("a fresh press after opening fires once", listOf(0, 1), listOf(trusted, dontTrusted))
    }

    @Test fun enterHeldBeforeForgetDialogThenTabThenReleaseFiresNothing() {
        forget = true
        startHome()
        heldDownTime = android.os.SystemClock.uptimeMillis()
        send(activityWindow(), KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, downTime = heldDownTime)
        openPrompt()
        val prompt = promptWindow()
        // The hold arrives in the dialog window as a fresh down, keeping its original downTime.
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, repeat = 0, downTime = heldDownTime)
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, downTime = heldDownTime)
        assertEquals("Tab while Enter is held, then release, presses nothing", listOf(0, 0), listOf(forgotten, cancelled))
        assertTrue("the dialog stays open", promptShowing())
    }

    @Test fun freshEnterAfterForgetDialogOpenedFiresOnce() {
        forget = true
        startHome()
        heldDownTime = android.os.SystemClock.uptimeMillis()
        send(activityWindow(), KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, downTime = heldDownTime)
        openPrompt()
        val prompt = promptWindow()
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, repeat = 0, downTime = heldDownTime)
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, downTime = heldDownTime)
        assertEquals("the hold from before the dialog fires nothing", listOf(0, 0), listOf(forgotten, cancelled))
        freshPress(KeyEvent.KEYCODE_ENTER)
        assertEquals("a fresh press after the dialog opened fires once", listOf(0, 1), listOf(forgotten, cancelled))
    }

    /**
     * Grace #562 B1 h1: Enter goes down on home, the hold opens another window, and the up lands there.
     * A cert prompt opened later must still act on its first real Enter.
     */
    @Test fun upInAnotherWindowDoesNotSwallowTheNextPromptsFirstEnter() {
        startHome()
        val down = android.os.SystemClock.uptimeMillis()
        send(activityWindow(), KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, downTime = down)
        // The up is delivered to a different window, not back through home. Model that by not sending it to home.
        showSheet = true
        rule.waitForIdle()
        val other = promptWindow()
        send(other, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, downTime = down)
        showSheet = false
        rule.waitForIdle()
        openPrompt()
        freshPress(KeyEvent.KEYCODE_ENTER)
        assertEquals("the first Enter on the later prompt fires Don't trust once", listOf(0, 1), listOf(trusted, dontTrusted))
    }

    /** Grace #562 B1 h2: Space held across a background round trip and window-focus loss, then a later prompt. */
    @Test fun spaceHeldAcrossBackgroundDoesNotSwallowTheNextPromptsFirstSpace() {
        startHome()
        val down = android.os.SystemClock.uptimeMillis()
        send(activityWindow(), KeyEvent.KEYCODE_SPACE, KeyEvent.ACTION_DOWN, downTime = down)
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        rule.waitForIdle()
        rule.runOnUiThread {
            activityWindow().decorView.dispatchWindowFocusChanged(false)
            activityWindow().decorView.dispatchWindowFocusChanged(true)
        }
        rule.waitForIdle()
        openPrompt()
        freshPress(KeyEvent.KEYCODE_SPACE)
        assertEquals("the first Space on the later prompt fires Don't trust once", listOf(0, 1), listOf(trusted, dontTrusted))
    }

    /**
     * Grace #562 N3: Tab moves focus off Cancel, then the held Enter up arrives through the dialog window callback.
     * The window wrapper must consume that up before the focused button sees it.
     */
    @Test fun heldEnterUpAfterTabIsConsumedByTheDialogWindowCallback() {
        forget = true
        startHome()
        heldDownTime = android.os.SystemClock.uptimeMillis()
        send(activityWindow(), KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, downTime = heldDownTime)
        openPrompt()
        val prompt = promptWindow()
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, repeat = 0, downTime = heldDownTime)
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_DOWN)
        send(prompt, KeyEvent.KEYCODE_TAB, KeyEvent.ACTION_UP)
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, downTime = heldDownTime)
        assertEquals("the held up after Tab presses neither button", listOf(0, 0), listOf(forgotten, cancelled))
        assertTrue("the dialog stays open", promptShowing())
    }

    /** Grace #562: downTime 0 (a synthesized press) is a fresh press, not a hold from before the prompt. */
    @Test fun enterWithDownTimeZeroAfterOpeningFiresOnce() {
        startHome()
        openPrompt()
        val prompt = promptWindow()
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, downTime = 0L)
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, downTime = 0L)
        assertEquals("a press stamped downTime 0 fires once", listOf(0, 1), listOf(trusted, dontTrusted))
    }

    /** Grace #562: a downTime later than the prompt's composition is a fresh press. */
    @Test fun enterWithAFutureDownTimeAfterOpeningFiresOnce() {
        startHome()
        openPrompt()
        val prompt = promptWindow()
        val future = android.os.SystemClock.uptimeMillis() + 60_000L
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, downTime = future)
        send(prompt, KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_UP, downTime = future)
        assertEquals("a press stamped in the future fires once", listOf(0, 1), listOf(trusted, dontTrusted))
    }

}
