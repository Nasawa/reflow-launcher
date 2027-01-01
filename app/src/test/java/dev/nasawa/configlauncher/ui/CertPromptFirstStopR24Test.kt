
package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Recheck 24 group 2 (Claw 457, L): the first TalkBack stop of the cert prompts is Don't trust (first-pin and changed
 * sheets) or Cancel (Forget dialog); Close sheet, the title and the body stay reachable after it; the drag handle is not a
 * keyboard Tab stop; answering the prompt opened from the detail page returns focus to the row that opened it.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class CertPromptFirstStopR24Test {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val origin = "https://ha.example.com:8123"
    private val fp1 = "A1B2C3D4E5F60718293A4B5C6D7E8F90A1B2C3D4E5F60718293A4B5C6D7E8F90"
    private val fp2 = "11223344556677889900AABBCCDDEEFF11223344556677889900AABBCCDDEEFF"

    private fun label(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    /** TalkBack order: children sorted by traversalIndex (stable), depth first, skipping nodes hidden from accessibility. */
    private fun talkBackOrder(): List<String> {
        val out = ArrayList<String>()
        fun walk(n: SemanticsNode) {
            if (n.config.contains(SemanticsProperties.InvisibleToUser)) return
            if (n.config.contains(androidx.compose.ui.semantics.SemanticsProperties.HideFromAccessibility)) return
            val l = label(n)
            if (l.isNotEmpty()) out += l
            n.children.sortedBy { it.config.getOrNull(SemanticsProperties.TraversalIndex) ?: 0f }.forEach { walk(it) }
        }
        rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach { walk(it) }
        return out
    }

    private var show by mutableStateOf(false)
    private var forget by mutableStateOf(false)
    private var mode = CertPinPrompts.Mode.FirstPin

    private fun openPrompt() {
        rule.setContent {
            Box(Modifier.fillMaxSize())
            if (show) MaterialTheme {
                if (forget) ForgetCertDialog(origin, onForget = {}, onCancel = { show = false })
                else CertPinSheet(
                    CertPinPrompts.Prompt(origin, if (mode == CertPinPrompts.Mode.FirstPin) fp1 else fp2, mode,
                        previousFingerprint = if (mode == CertPinPrompts.Mode.RePin) fp1 else null),
                    onTrust = {}, onDontTrust = { show = false },
                )
            }
        }
        show = true
        rule.waitForIdle()
    }

    private fun checkFirst(first: String, vararg later: String) {
        val order = talkBackOrder()
        val stops = order.filter { it == first || it in later || it.startsWith("Trust this certificate") || it.startsWith("Certificate changed") || it.startsWith("Forget certificate for") }
        assertEquals("first TalkBack stop, order " + order, first, stops.firstOrNull())
        for (l in later) assertTrue(l + " stays reachable after " + first + ": " + order, order.indexOfFirst { l in it } > order.indexOf(first))
    }

    @Test fun firstPinSheetStartsTalkBackOnDontTrust() {
        openPrompt()
        checkFirst("Don't trust", "Close sheet", "Trust this certificate?", "uses a certificate Android doesn't trust")
    }

    @Test fun rePinSheetStartsTalkBackOnDontTrust() {
        mode = CertPinPrompts.Mode.RePin
        openPrompt()
        checkFirst("Don't trust", "Close sheet", "Certificate changed")
    }

    @Test fun forgetDialogStartsTalkBackOnCancel() {
        forget = true
        openPrompt()
        checkFirst("Cancel", "Forget certificate for", "The trusted certificate is removed")
    }

    private fun focusedLabel(): String {
        val f = rule.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        fun text(n: SemanticsNode): String = label(n).ifEmpty { n.children.firstNotNullOfOrNull { c -> text(c).ifEmpty { null } }.orEmpty() }
        return f.joinToString("|") { text(it).ifEmpty { "<nameless>" } }
    }

    private fun tabCycleHasNoNamelessStop(tag: String) {
        rule.runOnUiThread { rule.onAllNodes(isRoot()).fetchSemanticsNodes() }
        val seen = ArrayList<String>()
        repeat(8) {
            rule.onAllNodes(isRoot()).get(rule.onAllNodes(isRoot()).fetchSemanticsNodes().size - 1).performKeyInput { pressKey(Key.Tab) }
            rule.waitForIdle()
            seen += focusedLabel()
        }
        assertFalse(tag + " Tab landed on the drag handle or a nameless stop: " + seen, seen.any { "<nameless>" in it || "Drag handle" in it })
    }

    @Test fun dragHandleIsNotATabStopOnTheFirstPinSheet() {
        openPrompt()
        tabCycleHasNoNamelessStop("first-pin")
    }

    @Test fun dragHandleIsNotATabStopOnTheRePinSheet() {
        mode = CertPinPrompts.Mode.RePin
        openPrompt()
        tabCycleHasNoNamelessStop("changed")
    }

    private fun doc() =
        """{"schemaVersion":1,"grid":{"columns":4,"rows":12},"pages":[{"id":"home","items":[]}],"elements":[{"id":"w-1","type":"card","requires":7,"page":"home","x":0,"y":0,"w":4,"h":3,"title":"Example Co",
        "capabilities":[{"kind":"data.file"},{"kind":"net.fetch","origins":["https://ha.example.com:8123"]}],"layouts":{"1x1":[{"type":"text","text":"hi"}]}}]}"""

    private fun cfg(): LauncherConfig = (ConfigCodec.decode(doc(), featureLevel = Elements.FL_FETCH) as ParseResult.Ok).config

    private fun allowedConsent(c: LauncherConfig): ConsentStore =
        ConsentStore(tmp.newFolder(), clock = { 5L }, featureLevel = Elements.FL_FETCH).also {
            it.settle(c)
            it.allow("w-1", it.report(c).single().lines, c)
        }

    private fun detailWithPrompt(changed: Boolean, row: String, answer: String, a11yClick: Boolean = false) {
        val c = cfg()
        val consent = allowedConsent(c)
        val pins = CertPins(tmp.newFolder(), clock = { 10L })
        val waits = CertWaits()
        val actions = CertPinActions(pins, waits) { }
        val prompts = CertPinPrompts(pins, waits, actions)
        if (changed) { pins.trust(origin, fp1); waits.record(origin, fp2, CertWaits.Why.CertChanged) }
        else waits.record(origin, fp1, CertWaits.Why.NeedsPin)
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
        if (a11yClick) rule.onNodeWithContentDescription(row).performSemanticsAction(SemanticsActions.OnClick)
        else rule.onNodeWithContentDescription(row).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(answer).performClick()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
    }

    @Test fun answeringTheFirstPinPromptFromTheDetailPageReturnsFocusToItsRow() {
        detailWithPrompt(false, "Trust certificate for https://ha.example.com:8123", "Don't trust")
        rule.onNode(hasContentDescription("Trust certificate for https://ha.example.com:8123")).assertIsFocused()
    }

    @Test fun trustingFromTheChangedPromptReturnsFocusToItsRow() {
        detailWithPrompt(true, "Review new certificate for https://ha.example.com:8123", "Don't trust")
        rule.onNode(hasContentDescription("Review new certificate for https://ha.example.com:8123")).assertIsFocused()
    }

    /** Grace #571 B2: an accessibility click (TalkBack, Switch Access) on the row also returns focus to it afterwards. */
    @Test fun answeringTheFirstPinPromptOpenedByAnAccessibilityClickReturnsFocusToItsRow() {
        detailWithPrompt(false, "Trust certificate for https://ha.example.com:8123", "Don't trust", a11yClick = true)
        rule.onNode(hasContentDescription("Trust certificate for https://ha.example.com:8123")).assertIsFocused()
    }

    @Test fun answeringTheChangedPromptOpenedByAnAccessibilityClickReturnsFocusToItsRow() {
        detailWithPrompt(true, "Review new certificate for https://ha.example.com:8123", "Don't trust", a11yClick = true)
        rule.onNode(hasContentDescription("Review new certificate for https://ha.example.com:8123")).assertIsFocused()
    }


    private fun detailPageWithPrompt() {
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

    private fun detailOnly(changed: Boolean) {
        val c = cfg()
        val consent = allowedConsent(c)
        val pins = CertPins(tmp.newFolder(), clock = { 10L })
        val waits = CertWaits()
        val actions = CertPinActions(pins, waits) { }
        if (changed) { pins.trust(origin, fp1); waits.record(origin, fp2, CertWaits.Why.CertChanged) }
        else waits.record(origin, fp1, CertWaits.Why.NeedsPin)
        rule.setContent {
            MaterialTheme {
                val wv by waits.version.collectAsState()
                val pv by actions.version.collectAsState()
                val d = ConsentUi.detail(
                    c, consent.report(c).single(), consent.entry("w-1"),
                    featureLevel = Elements.FL_FETCH,
                    certWait = { o -> wv.let { waits.seen(o)?.why } },
                    certPin = { o -> pv.let { pins.pin(o) } },
                )!!
                DetailScreen(
                    d, { it }, onTurnOff = { null }, onAllow = {}, onForget = {}, onRemoveSite = { null }, onDismiss = {},
                    snack = null, onSnack = {}, onUndo = {},
                    onReviewCert = { },
                    onForgetCert = { o -> actions.forget(o) },
                )
            }
        }
        rule.waitForIdle()
    }

    /** One Tab stop: the focused semantics node id, or null when the stop exposes no focused semantics node. */
    private data class TabStop(val id: Int?, val label: String)

    private fun focusedStop(): TabStop {
        val f = rule.onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes()
        val n = f.firstOrNull() ?: return TabStop(null, "<none>")
        fun text(node: SemanticsNode): String = label(node).ifEmpty { node.children.firstNotNullOfOrNull { c -> text(c).ifEmpty { null } }.orEmpty() }
        return TabStop(n.id, text(n).ifEmpty { "<none>" })
    }

    private fun pressTab() {
        val roots = rule.onAllNodes(isRoot())
        roots.get(roots.fetchSemanticsNodes().size - 1).performKeyInput { pressKey(Key.Tab) }
        rule.waitForIdle()
    }

    private fun pressEnterOnFocused() {
        rule.onAllNodes(isFocused(), useUnmergedTree = true).onFirst().performKeyInput { pressKey(Key.Enter) }
        rule.waitForIdle()
    }

    private fun promptOpen(): Boolean =
        rule.onAllNodes(androidx.compose.ui.test.hasText("Don't trust")).fetchSemanticsNodes().isNotEmpty()

    private fun leaveTouchMode() {
        rule.runOnUiThread { rootsForTab().forEach { windowTouchMode(it, false) } }
        rule.waitForIdle()
    }

    /** Tab until [row] is the focused stop. */
    private fun tabToRow(row: String): TabStop {
        var n = 0
        while (row !in focusedStop().label && n++ < 16) pressTab()
        val here = focusedStop()
        assertTrue("Tab reached the row: " + here, row in here.label)
        return here
    }

    private fun rootsForTab() = rule.onAllNodes(isRoot()).fetchSemanticsNodes().map { n ->
        (n.root!! as Any).let { it.javaClass.methods.first { m -> m.name == "getView" && m.parameterCount == 0 }.invoke(it) as android.view.View }.rootView
    }

    /**
     * Grace #571 B3: the Review certificate row is one Tab stop. Count every stop in one cycle, including stops
     * that expose no name, and check Enter on that stop opens the prompt, including after focus returns to it.
     */
    @Test fun tabCycleHasFiveStopsAndEnterOnTheReviewRowOpensThePrompt() {
        detailPageWithPrompt()
        leaveTouchMode()
        val row = "Trust certificate for https://ha.example.com:8123"
        val onRow = tabToRow(row)
        val cycle = ArrayList<TabStop>()
        cycle += onRow
        var guard = 0
        do {
            pressTab()
            cycle += focusedStop()
            guard++
        } while (guard < 16 && !(cycle.last().id != null && cycle.last().id == onRow.id && cycle.size > 1))
        // The last entry is the row again, so the cycle length is the stops before it.
        val stops = cycle.dropLast(1)
        assertEquals("detail page Tab cycle stops, nameless included: " + stops, 5, stops.size)
        assertEquals("the row appears once in the cycle: " + stops, 1, stops.count { row in it.label })

        pressEnterOnFocused()
        // We are back on the row after the cycle closed.
        assertTrue("Enter on the row opens the prompt", promptOpen())
        rule.onNodeWithText("Don't trust").performClick()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(500)
        rule.waitForIdle()
        val back = focusedStop()
        assertEquals("focus returns to the same row stop: " + back + " was " + onRow, onRow.id, back.id)
        assertTrue("the returned stop is the row: " + back, row in back.label)
        pressEnterOnFocused()
        assertTrue("Enter on the returned row opens the prompt again", promptOpen())
    }
}
