package dev.nasawa.configlauncher.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Dialog
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import androidx.compose.ui.semantics.CustomAccessibilityAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.onFirst
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Grace #550 B1: removing a consent tile (Remove from home) or moving it to another page (Move to…) from its long-press
 * sheet must not be taken for an approved card still on its way. Focus goes to the neighbour promptly and never parks on
 * the top bar (Apps) while a 90-frame wait runs out. TalkBack on, fake clock, frame by frame.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeConsentTileRemoveMoveFocusTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-c", "AppC", 1, 2, HomeScreenSeed.ABSENT),
        ),
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3)),
        extraPages = 1,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun s(id: Int) = ctx.getString(id)

    @Before fun talkBackOn() {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)
        shadowOf(am).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        compose.activityRule.scenario.recreate()
        compose.waitForIdle()
    }

    private fun labels(n: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun focused(): List<String> = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().map { n -> labels(n).firstOrNull() ?: "?" }

    private fun tilePresent() = compose.onAllNodes(SemanticsMatcher("consent tile") { n -> labels(n).any { it.startsWith("Needs OK") } }, useUnmergedTree = true)
        .fetchSemanticsNodes().isNotEmpty()

    private fun openTileSheet() {
        compose.onNode(SemanticsMatcher("consent tile") { n -> n.config.getOrNull(SemanticsProperties.ContentDescription)?.any { "Needs OK" in it } == true }, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.action_remove_home)).assertExists()
    }

    private fun frame() { compose.mainClock.advanceTimeByFrame(); Thread.sleep(2); org.robolectric.shadows.ShadowLooper.idleMainLooper() }

    /** Steps frames until the tile is gone from page 1, then records focus for [after] more frames. */
    private fun traceAfterGone(after: Int): List<Pair<Int, List<String>>> {
        var frames = 0
        while (tilePresent() && frames++ < 600) frame()
        assertTrue("the tile left page 1", frames < 600)
        val trace = mutableListOf<Pair<Int, List<String>>>()
        for (i in 1..after) { frame(); trace += i to focused() }
        return trace
    }

    private fun assertPromptlyOnNeighbour(trace: List<Pair<Int, List<String>>>) {
        // The first frames after the tile leaves may still show the top bar while the restore starts; parking means staying there.
        val top = trace.filter { (i, f) -> i > 3 && f.any { it == "Apps" } }
        assertTrue("focus never parks on the top bar: $trace", top.isEmpty())
        val at20 = trace.first { it.first == 20 }.second
        assertTrue("focus is on a neighbour by frame 20, not $at20", at20.isNotEmpty() && at20.all { it in listOf("Folder", "AppB", "AppA", "AppC") })
    }

    @Test fun removingTheTileFromItsSheetSendsFocusToTheNeighbourPromptly() {
        openTileSheet()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(s(R.string.action_remove_home)).performClick()
        val trace = traceAfterGone(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 10)
        compose.mainClock.autoAdvance = true
        assertPromptlyOnNeighbour(trace)
    }

    @Test fun movingTheTileToAnotherPageFromItsSheetSendsFocusToTheNeighbourPromptly() {
        openTileSheet()
        compose.onNodeWithText(s(R.string.a11y_move_to)).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Increase: " + ctx.getString(R.string.move_to_page, 1, 2)).performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(s(R.string.move_to_confirm)).performClick()
        val trace = traceAfterGone(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 10)
        compose.mainClock.autoAdvance = true
        assertPromptlyOnNeighbour(trace)
    }
}
