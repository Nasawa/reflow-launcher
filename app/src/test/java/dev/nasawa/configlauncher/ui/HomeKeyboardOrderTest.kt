package dev.nasawa.configlauncher.ui

import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * #440: Tab on the real HomeScreen visits every focusable in TalkBack's order (top bar, grid row by row with each
 * card's own stop and buttons where the card sits, then the dock) and Enter on a focused icon or dock item activates it.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeKeyboardOrderTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1),
            HomeScreenSeed.app("a-c", "AppC", 1, 2),
        ),
        dock = { m -> if (m.startsWith("withNoDock")) emptyList() else listOf(HomeScreenSeed.dockApp("d-settings", "DockApp")) },
        layouts = """{"4x3":[{"type":"row","children":[{"type":"button","label":"Refresh","tap":{"kind":"ui.reload"}}]},
                       {"type":"metric","label":"CPU","value":"12"}]}""",
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun focused(): List<String> =
        compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }).fetchSemanticsNodes().map(::said)

    private fun tab(shift: Boolean = false) {
        compose.runOnUiThread { windowPress(compose.activity, KeyEvent.KEYCODE_TAB, meta = if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0) }
        compose.waitForIdle()
    }

    /** Nothing has focus until the first Tab, which lands on Apps; from the first grid item on, the order is checked. */
    private fun walk(n: Int): List<String> {
        assertEquals("nothing has focus before a key", emptyList<String>(), focused())
        tab()
        assertEquals(listOf("Apps"), focused())
        while (focused().singleOrNull() != "Folder") tab()
        return walkOn(n)
    }
    private fun walkOn(n: Int): List<String> = listOf(focused().single()) + List(n) { tab(); focused().singleOrNull() ?: "?${focused()}" }

    @Test fun tabVisitsTheGridRowMajorWithTheCardWhereItSitsThenTheDockAndWraps() {
        val seen = walk(14)
        assertEquals(
            listOf(
                "Folder", "AppB", "Agent usage, widget", "Reload data", "AppA", "AppC", "DockApp, dock",
                // Past the dock it wraps to the top of the window: the top bar, then the grid again.
                "Apps", "More options", "Folder", "AppB",
            ),
            seen.take(11),
        )
    }

    @Test fun shiftTabWalksTheSameOrderBackwards() {
        walk(6)
        assertEquals("tabbed to the dock", listOf("DockApp, dock"), focused())
        val back = List(7) { tab(shift = true); focused().single() }
        // #442: Shift+Tab enters a card at its last focusable (Reload data), then its own stop: the forward order reversed.
        assertEquals(listOf("AppC", "AppA", "Reload data", "Agent usage, widget", "AppB", "Folder", "More options"), back)
    }

    @Test fun enterActivatesTheFocusedIconAndTheFocusedDockItem() {
        ShadowToast.reset()
        walk(0)
        tab() // AppB (not installed here, so opening it says so)
        assertEquals(listOf("AppB"), focused())
        compose.onRoot().performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle()
        assertEquals("Not installed", ShadowToast.getTextOfLatestToast())

        ShadowToast.reset()
        run {
            var n = 0
            while (focused().singleOrNull() != "DockApp, dock") {
                assertTrue("Tab never reached the dock (last was ${focused()})", n++ < 20)
                tab()
            }
        }
        compose.onRoot().performKeyInput { pressKey(Key.NumPadEnter) }
        compose.waitForIdle()
        assertEquals("Not installed", ShadowToast.getTextOfLatestToast())
    }

    /** A rail posture: the rail's head (`Apps`, `⋮`) is TalkBack's first stop and the dock is last, so Tab wraps from the dock to the head and then on to the grid. */
    @Test @Config(qualifiers = "w960dp-h600dp-land-xhdpi")
    fun onARailTabWrapsFromTheDockToTheRailHeadThenTheGridAgain() {
        val seen = walk(11)
        assertEquals(
            listOf("Folder", "AppB", "Agent usage, widget", "Reload data", "AppA", "AppC", "DockApp, dock", "Apps", "More options", "Folder"),
            seen.take(10),
        )
        // And Shift+Tab from the first stop goes back to the head's last.
        run {
            var n = 0
            while (focused().singleOrNull() != "Folder") {
                assertTrue("Tab never reached Folder (last was ${focused()})", n++ < 20)
                tab()
            }
        }
        tab(shift = true)
        assertEquals(listOf("More options"), focused())
    }

    @Test fun withNoDockTabWrapsFromTheLastGridStopStraightToTheTop() {
        val seen = walk(8)
        assertEquals(listOf("Folder", "AppB", "Agent usage, widget", "Reload data", "AppA", "AppC", "Apps", "More options", "Folder"), seen.take(9))
    }
}
