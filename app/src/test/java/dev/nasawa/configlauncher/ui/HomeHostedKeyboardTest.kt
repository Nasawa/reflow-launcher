package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.isRoot
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeHostedKeyboardTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1),
            HomeScreenSeed.app("a-c", "AppC", 1, 2),
        ),
        page2Items = listOf(HomeScreenSeed.app("a-p2", "P2App", 0, 0, HomeScreenSeed.ABSENT)),
        extraPages = 1, hostedProvider = true, boundWidget = "w-gal" to 7,
        extraElementsFor = { name ->
            // Mid-chain: a 1×1 widget between AppA (0,1) and AppC (1,2). End-of-chain: 2×2 at (2,2), last grid stop.
            if ("MidChain" in name) listOf(HomeScreenSeed.widget("w-gal", 1, 1, 1, 1))
            else listOf(HomeScreenSeed.widget("w-gal", 2, 2))
        },
        layouts = """{"4x3":[{"type":"row","children":[{"type":"button","label":"Refresh","tap":{"kind":"ui.reload"}}]},
                       {"type":"metric","label":"CPU","value":"12"}]}""",
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    /** The focused stop: a widget control (a view) or the one Compose node holding focus. */
    private fun focused(): String {
        val h = hostView()
        val f = h?.findFocus()
        if (f is Button) return f.text.toString()
        if (f != null && f === h) return "HOST"   // #515: the widget's own view
        return compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }).fetchSemanticsNodes().joinToString("|") { said(it).ifEmpty { "{" + it.id + ":" + it.layoutInfo.width + "x" + it.layoutInfo.height + " " + it.config.map { c -> c.key.name }.joinToString(",") + "}" } }
    }

    private fun hostView(): LongPressHostView? {
        fun find(v: View): LongPressHostView? = if (v is LongPressHostView) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(compose.activity.window.decorView)
    }

    /** The widget's own controls: three buttons the provider's RemoteViews would draw, added to the real host view. */
    private fun addControls() {
        compose.waitForIdle()
        val host = hostView()
        assertNotNull("the widget is bound and its host view is on screen", host)
        for (t in listOf("B1", "B2", "B3")) host!!.addView(Button(compose.activity).apply { text = t; isFocusable = true })
        compose.waitForIdle()
    }

    private fun tab(shift: Boolean = false) {
        compose.onAllNodes(isRoot()).onFirst().performKeyInput {
            if (shift) keyDown(Key.ShiftLeft)
            pressKey(Key.Tab)
            if (shift) keyUp(Key.ShiftLeft)
        }
        compose.waitForIdle()
    }

    private fun toDock() {
        var n = 0
        while (focused() != "DockApp, dock") { assertTrue("Tab never reached the dock (last was ${focused()})", n++ < 20); tab() }
    }

    private fun toFolder() {
        var n = 0
        while (focused() != "Folder") { assertTrue("Tab never reached Folder (last was ${focused()})", n++ < 20); tab() }
    }

    /** #442: Tab reaches a bound widget's controls, in order, between the icon before it and the dock, and stays on page 1. */
    @Test fun tabEntersABoundWidgetAtItsFirstControlAndLeavesToTheDockOnTheSamePage() {
        addControls()
        toFolder()
        val seen = listOf(focused()) + List(9) { tab(); focused() }
        assertEquals(
            listOf("Folder", "AppB", "Agent usage, widget", "Reload data", "AppA", "AppC", "B1", "B2", "B3", "DockApp, dock"), seen,
        )
        // Past the dock Tab wraps to the top bar; page 2's icon was never the next stop.
        repeat(3) { tab(); assertNotEquals("Tab flipped the pager", "P2App", focused()) }
    }

    /** #442: Shift+Tab is the same order reversed: the widget's last control first, then each stop, a card at its last stop. */
    @Test fun shiftTabWalksTheWidgetAndTheCardBackwardsAndNeverFlipsThePager() {
        addControls()
        toDock()
        val back = List(10) { tab(shift = true); focused() }
        assertEquals(
            listOf("B3", "B2", "B1", "AppC", "AppA", "Reload data", "Agent usage, widget", "AppB", "Folder", "Page 1, page 1 of 2"), back,
        )
        assertTrue("page 2's icon was never a stop", "P2App" !in back)
    }

    /** #442: Shift+Tab from the first top-bar button wraps back to the dock, as Tab wraps forward from it. */
    @Test fun shiftTabFromTheFirstTopBarButtonWrapsToTheDock() {
        addControls()
        toDock()
        tab()   // the dock's last item → Apps
        assertEquals("Apps", focused())
        tab(shift = true)
        assertEquals("DockApp, dock", focused())
    }

    private fun labels(n: SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    /**
     * #442 S1: a bound widget with no focusable control (a clock or a photo; [LongPressHostView] with no children)
     * is not a Tab stop. Tab still reaches the dock, and Shift+Tab from Apps is not trapped on it.
     */
    @Test fun tabSkipsAControlLessBoundWidgetAtTheEndOfTheChainAndStillReachesTheDock() {
        compose.waitForIdle()
        assertTrue("the host is on screen and has no control", hostView() != null && hostView()!!.childCount == 0)
        toFolder()
        val seen = listOf(focused()) + List(7) { tab(); focused() }
        assertEquals(
            listOf("Folder", "AppB", "Agent usage, widget", "Reload data", "AppA", "AppC", "DockApp, dock", "Apps"), seen,
        )
        tab(shift = true)
        assertEquals("DockApp, dock", focused())
        val stuck = List(9) { tab(shift = true); focused() }
        assertTrue("Shift+Tab left the dock (was $stuck)", stuck.first() != "DockApp, dock" && "DockApp, dock" !in stuck.take(3))
        assertTrue("page 2's icon was never a stop", "P2App" !in seen && "P2App" !in stuck)
    }

    @Test fun shiftTabSkipsAControlLessBoundWidgetAtTheEndOfTheChain() {
        compose.waitForIdle()
        toDock()
        val back = List(7) { tab(shift = true); focused() }
        assertEquals(
            listOf("AppC", "AppA", "Reload data", "Agent usage, widget", "AppB", "Folder", "Page 1, page 1 of 2"), back,
        )
        assertTrue("never stuck on the dock", back.count { it == "DockApp, dock" } == 0)
        assertTrue("page 2's icon was never a stop", "P2App" !in back)
    }

    @Test fun tabSkipsAControlLessBoundWidgetMidChainAndStillReachesTheDock() {
        compose.waitForIdle()
        assertTrue("the host is mid-chain and has no control", hostView() != null && hostView()!!.childCount == 0)
        toFolder()
        val seen = listOf(focused()) + List(7) { tab(); focused() }
        assertEquals(
            listOf("Folder", "AppB", "Agent usage, widget", "Reload data", "AppA", "AppC", "DockApp, dock", "Apps"), seen,
        )
        // The widget sits between AppA and AppC; it must not appear and must not block the dock.
        assertTrue("P2App" !in seen)
    }

    @Test fun shiftTabSkipsAControlLessBoundWidgetMidChain() {
        compose.waitForIdle()
        toDock()
        val back = List(7) { tab(shift = true); focused() }
        assertEquals(
            listOf("AppC", "AppA", "Reload data", "Agent usage, widget", "AppB", "Folder", "Page 1, page 1 of 2"), back,
        )
        assertTrue("never stuck on the dock", back.none { it == "DockApp, dock" })
    }

    /** #443: removing the last icon on a page that still has a bound widget sends keyboard focus to the widget's first control. */
    @Test fun removingTheLastIconBeforeABoundWidgetSendsFocusToTheWidget() {
        addControls()
        tab()   // keyboard input mode
        val remove = compose.activity.getString(dev.nasawa.configlauncher.R.string.action_remove_home)
        compose.mainClock.autoAdvance = false
        val node = compose.onAllNodes(SemanticsMatcher("AppC's remove action") { n ->
            n.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions)?.any { it.label == remove } == true && labels(n).any { it == "AppC" }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        val action = node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions)!!.first { it.label == remove }
        compose.runOnUiThread { action.action() }
        var frames = 0
        while (compose.onAllNodes(SemanticsMatcher("AppC") { n -> labels(n).any { it == "AppC" } }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() && frames++ < 600) {
            compose.mainClock.advanceTimeByFrame(); Thread.sleep(2)
        }
        assertTrue("AppC was removed", frames < 600)
        repeat(12) { compose.mainClock.advanceTimeByFrame() }
        // #515: focus sent to a hosted widget after a removal lands on the widget's own view, with TalkBack on or off.
        assertEquals("HOST", focused())
    }
}
