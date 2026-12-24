package dev.nasawa.configlauncher.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * #535 item 1: tapping Allow on a consent prompt turns the tile into the live card, so the stop the prompt was opened
 * from (`t:<id>`) is gone and focus used to go on to a neighbouring card, which kept a keyboard-style outline in touch
 * mode. It now goes back to the approved card (`l:<id>`). In touch mode the restore asks for no input focus at all
 * (TalkBack off and not keyboard input mode), so nothing is outlined; Robolectric starts windows outside touch mode,
 * so these tests check where focus lands.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeConsentAllowFocus535Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
        ),
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun focused(): List<String> = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().map { n -> labels(n).firstOrNull() ?: "?" }

    private fun openPrompt() {
        compose.onAllNodes(SemanticsMatcher("the consent tile, clickable") { n -> n.config.contains(SemanticsActions.OnClick) && labels(n).any { it.startsWith("Needs OK") } }, useUnmergedTree = true)
            .onFirst().performTouchInput { click() }
        compose.waitForIdle()
        assertTrue("the prompt is showing", ShadowDialog.getLatestDialog()?.isShowing == true)
    }

    private fun settle() {
        repeat(GONE_WAIT_FRAMES / 3 + FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() }
    }

    @Test fun allowReturnsFocusToTheApprovedCardNotANeighbour() {
        openPrompt()
        compose.onNodeWithText(ctx.getString(R.string.consent_allow)).performTouchInput { click() }
        compose.waitForIdle()
        settle()
        assertTrue("the tile became the live card", compose.onAllNodes(SemanticsMatcher("live card") { n -> labels(n).any { it == "Needs OK, widget" } }, useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty())
        val f = focused()
        assertEquals("focus is on the approved card only, not " + f, listOf("Needs OK, widget"), f)
    }

    @Test fun allowTargetsTheLiveCardBeforeItIsComposedAndWaitsForIt() {
        val seen = mutableListOf<FocusReturn>()
        restoreFocusSeen = { seen += it }
        try {
            openPrompt()
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText(ctx.getString(R.string.consent_allow)).performTouchInput { click() }
            compose.mainClock.advanceTimeByFrame()
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.autoAdvance = true
            settle()
            val fr = seen.last()
            assertEquals("l:w-ok", fr.key)
            assertTrue("waits for the live card", fr.arriving)
            // Recheck 21 slice 2: and waits for the live card itself, even while a neighbour is attached.
            assertTrue("waits for the approved card itself", fr.awaitSelf)
            val f = focused()
            assertEquals("focus is on the approved card, not $f", listOf("Needs OK, widget"), f)
        } finally { restoreFocusSeen = null; compose.mainClock.autoAdvance = true }
    }

    @Test fun dismissReturnsFocusToTheTile() {
        openPrompt()
        compose.runOnUiThread { ShadowDialog.getLatestDialog()!!.onBackPressed() }
        compose.waitForIdle()
        settle()
        val f = focused()
        assertTrue("focus is back on the tile, not " + f, f.isNotEmpty() && f.all { it.startsWith("Needs OK, widget, needs your OK") })
    }

    @Test fun allowWithTheKeyboardReturnsKeyboardFocusToTheApprovedCard() {
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
        openPrompt()
        compose.onNodeWithText(ctx.getString(R.string.consent_allow)).performTouchInput { click() }
        compose.waitForIdle()
        settle()
        val f = focused()
        assertEquals("keyboard focus is on the approved card, not $f", listOf("Needs OK, widget"), f)
    }
}
