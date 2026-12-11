package dev.nasawa.configlauncher.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #480: in landscape (a Galaxy A51-like window, 914 × 340 dp once the system bars are out, 4 × 5 grid, rail) the Undo snackbar used to take height from the
 * pager. The grid's cells shrank under 48 dp while it was up and grew back when it left, which re-created the tiles
 * (short cells and tall cells are different branches of the grid), and keyboard focus on the neighbour was lost to the
 * page label. The snackbar now overlays the bottom of the page column in landscape: the grid keeps its size, so nothing is
 * clipped or re-created, and focus stays where it was.
 * The clock is the test's (`mainClock.autoAdvance = false`, frames advanced by hand); no real clock.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w914dp-h340dp-land-420dpi")
class HomeSnackLandscape480Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-b", "AppB", 1, 0),
            HomeScreenSeed.app("a-c", "AppC", 3, 4),
        ),
        // The card on the first rows (2 × 2) and a consent tile on the bottom rows: the card's button is what was clipped.
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3)),
        dock = { listOf(HomeScreenSeed.dockApp("d-1", "DockOne"), HomeScreenSeed.dockApp("d-2", "DockTwo")) },
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val undoLabel get() = ctx.getString(R.string.merge_undo)

    @After fun clearHook() { snackLeaveTargetSeen = null }

    private fun labelOrNull(n: SemanticsNode): String? {
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")?.let { return it }
        n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.let { return it }
        for (c in n.children) { val l = labelOrNull(c); if (l != null) return l }
        return null
    }

    private fun focusNow(): String = compose.onAllNodes(
        SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().joinToString("|") { labelOrNull(it) ?: "?" }.ifEmpty { "(none)" }

    private fun frames(n: Int) { repeat(n) { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle() } }
    private fun advance(ms: Long) { compose.mainClock.advanceTimeBy(ms); shadowOf(android.os.Looper.getMainLooper()).idle(); frames(2) }
    private fun node(desc: String) = compose.onAllNodes(hasContentDescription(desc) or hasText(desc), useUnmergedTree = true).onFirst()
    private fun focus(desc: String) {
        val n = compose.onAllNodes(SemanticsMatcher("focusable $desc") { x ->
            x.config.getOrNull(SemanticsActions.RequestFocus) != null && labelsOf(x).any { desc in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        compose.runOnIdle { n.config[SemanticsActions.RequestFocus].action!!.invoke() }
        frames(2)
    }
    private fun tab(shift: Boolean = false) {
        compose.onRoot().performKeyInput {
            if (shift) keyDown(Key.ShiftLeft)
            pressKey(Key.Tab)
            if (shift) keyUp(Key.ShiftLeft)
        }
        frames(2)
    }
    private fun snackShown() = compose.onAllNodesWithText(undoLabel, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun bounds(desc: String): Rect = node(desc).fetchSemanticsNode().boundsInRoot

    private fun removeViaTalkBackAction(desc: String) {
        val label = ctx.getString(R.string.action_remove_home)
        val n = compose.onAllNodes(SemanticsMatcher("offers $label") { x ->
            x.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labelsOf(x).any { desc in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        compose.runOnUiThread { n.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }.action() }
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
    }
    private fun labelsOf(n: SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labelsOf)

    private val consentTile = "Agent usage"
    /** The live card's own node. */
    private fun consentBounds(): Rect = compose.onAllNodes(SemanticsMatcher("card") { x ->
        x.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") == "Agent usage, widget"
    }, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot

    @Test fun theTimeoutWithFocusOnTheNeighbourLeavesFocusOnTheNeighbour() {
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("AppA")
        assertTrue("snackbar shown", snackShown())
        assertEquals("removal focus is on the neighbour", "AppB", focusNow())
        advance(UndoSnack.DURATION_MS + 2_000L)
        assertFalse("timed out", snackShown())
        assertEquals("focus stays on the neighbour (it went to the page label on the A51)", "AppB", focusNow())
    }

    @Test fun theTimeoutAfterTabbingIntoTheSnackbarAndBackToTheNeighbourKeepsFocusThere() {
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("AppA")
        focus("DockTwo, dock")
        tab()
        assertEquals(undoLabel, focusNow())
        focus("AppB")
        assertEquals("AppB", focusNow())
        advance(UndoSnack.DURATION_MS + 2_000L)
        assertFalse("timed out", snackShown())
        assertEquals("AppB", focusNow())
    }

    @Test fun theGridKeepsItsSizeAndPlaceWhileTheSnackbarIsUpAndWhenItLeaves() {
        compose.mainClock.autoAdvance = false
        val names = listOf("AppB", "AppC")
        fun now() = names.associateWith { bounds(it) } + ("card" to consentBounds())
        val before = now()
        removeViaTalkBackAction("AppA")
        assertTrue("snackbar shown", snackShown())
        val during = now()
        assertEquals("cells keep their size and place while the Undo snackbar is up", before, during)
        advance(UndoSnack.DURATION_MS + 2_000L)
        assertFalse("timed out", snackShown())
        assertEquals("and when it leaves", before, now())
    }

    @Test fun theSnackbarOverlaysTheBottomOfThePageColumnAndTheCardKeepsItsFullHeight() {
        compose.mainClock.autoAdvance = false
        val card = consentBounds()
        removeViaTalkBackAction("AppA")
        val snack = compose.onAllNodes(hasText(undoLabel) and androidx.compose.ui.test.hasClickAction()).onFirst().fetchSemanticsNode().boundsInRoot
        val appC = bounds("AppC")
        assertEquals("the card is not shortened by the snackbar", card, consentBounds())
        assertTrue("the snackbar sits at the bottom of the window: $snack", snack.bottom > 340f * 2.625f * 0.6f)
        assertTrue("it overlays the grid's last row (snackbar $snack, AppC $appC), not squeezed in below it", snack.top < appC.bottom)
    }

    /** The overlay still takes touches: Undo on it brings the item back, and focus goes to the restored item (#448). */
    @Test fun undoOnTheOverlayedSnackbarStillWorks() {
        compose.mainClock.autoAdvance = false
        removeViaTalkBackAction("AppA")
        assertTrue(snackShown())
        compose.onAllNodes(hasText(undoLabel) and androidx.compose.ui.test.hasClickAction()).onFirst().performClick()
        frames(3)
        var f = 0
        while (compose.onAllNodes(hasText("AppA"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() && f++ < 600) { frames(1); Thread.sleep(4) }
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)
        assertFalse(snackShown())
        assertEquals("AppA", focusNow())
    }
}
