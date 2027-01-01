package dev.nasawa.configlauncher.ui

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.window.DialogWindowProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.fetch.CertPinPrompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Grace #562: on home, a certificate prompt that replaces another in place must get its own composition stamp.
 * A press that starts on A and is released after B replaced A must not press B's button.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeCertPromptReplaceR22Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    // Recheck 24 group 0: this test sends keys through a window callback that records held keys in the shared KeysDown.
    @org.junit.Before fun clearKeysDownBefore() { KeysDown.clear() }
    @org.junit.After fun clearKeysDownAfter() { KeysDown.clear() }
    private val seed = HomeScreenSeed.rule(pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 1)))
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val app get() = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()

    private fun viewOf(root: Any): View =
        root.javaClass.methods.first { it.name == "getView" && it.parameterCount == 0 }.invoke(root) as View

    private fun roots(): List<View> = compose.onAllNodes(isRoot()).fetchSemanticsNodes().map { viewOf(it.root!! as Any).rootView }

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

    private fun send(window: android.view.Window, action: Int, downTime: Long) {
        compose.runOnUiThread {
            window.callback.dispatchKeyEvent(KeyEvent(downTime, android.os.SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_ENTER, 0))
        }
        compose.waitForIdle()
    }

    private fun sheet() = compose.onAllNodesWithText("Trust this certificate?").fetchSemanticsNodes().isNotEmpty()

    @Test fun pressStartedOnPromptADoesNotFireWhenPromptBReplacesIt() {
        compose.waitForIdle()
        val a = CertPinPrompts.Prompt("https://a.example.com:8123", "A1B2C3D4".repeat(8), CertPinPrompts.Mode.FirstPin)
        val b = CertPinPrompts.Prompt("https://b.example.com:8123", "11223344".repeat(8), CertPinPrompts.Mode.FirstPin)
        compose.runOnUiThread { app.certPinPrompts.ask(a); app.certPinPrompts.ask(b) }
        compose.waitForIdle()
        assertTrue("prompt A is showing", sheet())
        assertEquals(a.origin, app.certPinPrompts.current.value?.origin)
        val down = android.os.SystemClock.uptimeMillis()
        send(promptWindow(), KeyEvent.ACTION_DOWN, down)
        // Answering A advances the queue, so B replaces A in the same sheet slot.
        compose.runOnUiThread { app.certPinPrompts.dontTrust() }
        compose.waitForIdle()
        assertEquals("prompt B replaced A", b.origin, app.certPinPrompts.current.value?.origin)
        assertTrue("prompt B is showing", sheet())
        send(promptWindow(), KeyEvent.ACTION_UP, down)
        assertEquals("the release of a press begun on A leaves B showing", b.origin, app.certPinPrompts.current.value?.origin)
        assertTrue("B's sheet is still open", sheet())
    }

    private fun replaceAndRelease(a: CertPinPrompts.Prompt, b: CertPinPrompts.Prompt) {
        compose.waitForIdle()
        compose.runOnUiThread { app.certPinPrompts.ask(a) }
        compose.waitForIdle()
        assertEquals(a.fingerprint, app.certPinPrompts.current.value?.fingerprint)
        val down = android.os.SystemClock.uptimeMillis()
        send(promptWindow(), KeyEvent.ACTION_DOWN, down)
        compose.runOnUiThread { app.certPinPrompts.dontTrust(); app.certPinPrompts.ask(b) }
        compose.waitForIdle()
        assertEquals("prompt B replaced A", b.fingerprint, app.certPinPrompts.current.value?.fingerprint)
        assertEquals(b.origin, app.certPinPrompts.current.value?.origin)
        send(promptWindow(), KeyEvent.ACTION_UP, down)
        assertEquals("the release of a press begun on A leaves B showing", b.fingerprint, app.certPinPrompts.current.value?.fingerprint)
        assertTrue("B's sheet is still open", sheet())
    }

    /** Grace #563: same origin, rotated fingerprint. An origin-only key would keep A's stamp. */
    @Test fun pressStartedOnPromptADoesNotFireWhenTheSameOriginRotatesItsFingerprint() {
        replaceAndRelease(
            CertPinPrompts.Prompt("https://a.example.com:8123", "A1B2C3D4".repeat(8), CertPinPrompts.Mode.FirstPin),
            CertPinPrompts.Prompt("https://a.example.com:8123", "11223344".repeat(8), CertPinPrompts.Mode.FirstPin),
        )
    }

    /** Grace #563: different origin, same fingerprint. A fingerprint-only key would keep A's stamp. */
    @Test fun pressStartedOnPromptADoesNotFireWhenAnotherOriginShowsTheSameFingerprint() {
        replaceAndRelease(
            CertPinPrompts.Prompt("https://a.example.com:8123", "A1B2C3D4".repeat(8), CertPinPrompts.Mode.FirstPin),
            CertPinPrompts.Prompt("https://b.example.com:8123", "A1B2C3D4".repeat(8), CertPinPrompts.Mode.FirstPin),
        )
    }
}
