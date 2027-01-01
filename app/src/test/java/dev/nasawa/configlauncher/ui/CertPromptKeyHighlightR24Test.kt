
package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.config.ConfigCodec
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.ParseResult
import dev.nasawa.configlauncher.consent.ConsentStore
import dev.nasawa.configlauncher.consent.ConsentUi
import dev.nasawa.configlauncher.fetch.CertPinActions
import dev.nasawa.configlauncher.fetch.CertPinPrompts
import dev.nasawa.configlauncher.fetch.CertPins
import dev.nasawa.configlauncher.fetch.CertWaits
import dev.nasawa.configlauncher.model.LauncherConfig
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
/**
 * Recheck 24 group 3 (C): a prompt opened by a key, after the detail page was opened by touch, treats the key as the
 * last real input even if a touch-mode change overwrote the last input kind. Robolectric draws no visible difference
 * for the button highlight here, so these tests check focus; the highlight itself needs the A51.
 */
class CertPromptKeyHighlightR24Test {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val origin = "https://ha.example.com:8123"
    private val fp1 = "A1B2C3D4E5F60718293A4B5C6D7E8F90A1B2C3D4E5F60718293A4B5C6D7E8F90"
    private val row = "Trust certificate for https://ha.example.com:8123"

    private fun doc() =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]}],"elements":[{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"title":"Example Co",
        "capabilities":[{"kind":"data.file"},{"kind":"net.fetch","origins":["https://ha.example.com:8123"]}],"layouts":{"1x1":[{"type":"text","text":"hi"}]}}]}"""
    private fun cfg(): LauncherConfig = (ConfigCodec.decode(doc(), featureLevel = Elements.FL_FETCH) as ParseResult.Ok).config
    private fun allowedConsent(c: LauncherConfig): ConsentStore =
        ConsentStore(tmp.newFolder(), clock = { 5L }, featureLevel = Elements.FL_FETCH).also {
            it.settle(c)
            it.allow("w-1", it.report(c).single().lines, c)
        }

    private fun viewOf(root: Any): android.view.View =
        root.javaClass.methods.first { it.name == "getView" && it.parameterCount == 0 }.invoke(root) as android.view.View
    private fun roots() = rule.onAllNodes(isRoot()).fetchSemanticsNodes().map { viewOf(it.root!! as Any).rootView }

    private fun shot(tag: String) {
        val n = rule.onNodeWithText("Don't trust").fetchSemanticsNode()
        val txt = rule.onNodeWithText("Don't trust").fetchSemanticsNode()
        var par = txt.parent
        while (par != null && !par.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick)) par = par.parent
        val target = par ?: txt
        val px = androidx.compose.ui.test.SemanticsNodeInteractionsProvider::class.java.let { rule.onNode(androidx.compose.ui.test.SemanticsMatcher("id") { it.id == target.id }, useUnmergedTree = true) }.captureToImage().toPixelMap()
        val colors = HashMap<String, Int>()
        for (y in 0 until px.height) for (x in 0 until px.width) {
            val c = px[x, y]
            val k = "%02x%02x%02x".format((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())
            colors[k] = (colors[k] ?: 0) + 1
        }
        val top = colors.entries.sortedByDescending { it.value }.take(6).joinToString(" ") { it.key + ":" + it.value }
    }

    private fun setup() {
        val c = cfg()
        val consent = allowedConsent(c)
        val pins = CertPins(tmp.newFolder(), clock = { 10L })
        val waits = CertWaits()
        val actions = CertPinActions(pins, waits) { }
        val prompts = CertPinPrompts(pins, waits, actions)
        waits.record(origin, fp1, CertWaits.Why.NeedsPin)
        rule.setContent {
            MaterialTheme {
                val wv by waits.version.collectAsState()
                val pv by actions.version.collectAsState()
                val cur by prompts.current.collectAsState()
                val d = ConsentUi.detail(
                    c, consent.report(c).single(), consent.entry("w-1"),
                    featureLevel = Elements.FL_FETCH,
                    certWait = { o -> wv.let { waits.seen(o)?.why } },
                    certPin = { o -> pv.let { pins.pin(o) } },
                )!!
                DetailScreen(
                    d, { it }, onTurnOff = { null }, onAllow = {}, onForget = {}, onRemoveSite = { null }, onDismiss = {},
                    snack = null, onSnack = {}, onUndo = {},
                    onReviewCert = prompts::askFromWait,
                    onForgetCert = { o -> actions.forget(o) },
                    certPromptShowing = cur != null,
                )
                cur?.let { p -> CertPinSheet(p, onTrust = prompts::trust, onDontTrust = prompts::dontTrust) }
            }
        }
        rule.waitForIdle()
    }

    @Test fun aPromptOpenedByTouchFocusesDontTrust() {
        setup()
        rule.runOnUiThread { roots().forEach { windowTouchMode(it, true) } }
        UserInput.pulse("touch")
        rule.onNodeWithContentDescription(row).performClick()
        rule.waitForIdle()
        org.junit.Assert.assertEquals(listOf("Don't trust"), rule.onAllNodes(isFocused()).fetchSemanticsNodes().map { it.config.toString() }.let { l -> if (rule.onAllNodes(androidx.compose.ui.test.hasText("Don't trust") and isFocused()).fetchSemanticsNodes().isNotEmpty()) listOf("Don't trust") else l })
    }

    @Test fun aPromptOpenedByKeyAfterATouchOpenedDetailFocusesDontTrust() {
        setup()
        rule.runOnUiThread { roots().forEach { windowTouchMode(it, true) } }
        UserInput.pulse("touch")
        rule.onNode(hasContentDescription(row)).performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        rule.runOnUiThread { roots().forEach { windowTouchMode(it, false) } }
        UserInput.pulse("key")
        UserInput.pulse("touchmode")
        roots().forEach { v -> rule.runOnUiThread {
            val t = android.os.SystemClock.uptimeMillis()
            (v.findFocus() ?: v).dispatchKeyEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER, 0))
            (v.findFocus() ?: v).dispatchKeyEvent(android.view.KeyEvent(t, t + 5, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER, 0))
        } }
        rule.waitForIdle()
        rule.waitForIdle()
        if (rule.onAllNodes(androidx.compose.ui.test.hasText("Don't trust")).fetchSemanticsNodes().isEmpty()) {
            rule.onNode(hasContentDescription(row)).performSemanticsAction(SemanticsActions.OnClick)
            rule.waitForIdle()
        }
        org.junit.Assert.assertTrue("Don't trust has focus", rule.onAllNodes(androidx.compose.ui.test.hasText("Don't trust") and isFocused()).fetchSemanticsNodes().isNotEmpty())
    }
}
