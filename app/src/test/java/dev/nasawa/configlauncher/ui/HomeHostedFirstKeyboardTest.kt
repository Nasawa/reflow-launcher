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

/**
 * #453: Tab and Shift+Tab around a bound widget with controls, wherever it sits on the page: Tab always enters its first
 * control and Shift+Tab its last, both leave to the adjacent stop, and the walk reaches the page label, `⋮` and `Apps`
 * instead of looping. The card sits at (2,0) in every case, so the grid order is AppA, card, then the widgets by row.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeHostedFirstKeyboardTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = emptyList(),
        pageItemsFor = { name -> listOf(HomeScreenSeed.app("a-a", "AppA", 0, if ("firstOnPage" in name) 1 else 0, HomeScreenSeed.ABSENT)) },
        page2Items = listOf(HomeScreenSeed.app("a-p2", "P2App", 0, 0, HomeScreenSeed.ABSENT)),
        extraPages = 1, hostedProvider = true, boundWidget = "w-gal" to 7, moreBound = listOf("w-two" to 8),
        extraElementsFor = { name ->
            when {
                // First: the widget is row 1 and an icon sits below it.
                "firstOnPage" in name -> listOf(HomeScreenSeed.widget("w-gal", 0, 0, 2, 1))
                // Third: an icon in row 1, a widget in row 2 and another in row 3.
                "thirdOnPage" in name -> listOf(HomeScreenSeed.widget("w-gal", 0, 1, 2, 1), HomeScreenSeed.widget("w-two", 0, 2, 2, 1))
                // Second: an icon in row 1, the widget in row 2.
                else -> listOf(HomeScreenSeed.widget("w-gal", 0, 1, 2, 1))
            }
        },
        layouts = """{"4x3":[{"type":"row","children":[{"type":"button","label":"Refresh","tap":{"kind":"ui.reload"}}]},
                       {"type":"metric","label":"CPU","value":"12"}]}""",
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val label = "Page 1, page 1 of 2"

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun hosts(): List<LongPressHostView> {
        fun find(v: View): List<LongPressHostView> =
            if (v is LongPressHostView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { find(g.getChildAt(it)) } }.orEmpty()
        return find(compose.activity.window.decorView).sortedBy { h -> IntArray(2).also(h::getLocationOnScreen)[1] }
    }

    /** The focused stop: a widget control (a view) or the one Compose node holding focus. */
    private fun focused(): String {
        hosts().firstNotNullOfOrNull { it.findFocus() as? Button }?.let { return it.text.toString() }
        return compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }).fetchSemanticsNodes().joinToString("|") { said(it).ifEmpty { "?" } }
    }

    /** Each widget's own controls, as its RemoteViews would draw them: B1..B3 on the first host, C1..C3 on the second. */
    private fun addControls() {
        compose.waitForIdle()
        val hs = hosts()
        assertTrue("the widgets are bound and their host views are on screen", hs.isNotEmpty())
        hs.forEachIndexed { i, h -> for (t in 1..3) h.addView(Button(compose.activity).apply { text = "${"BC"[i]}$t"; isFocusable = true }) }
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

    private fun walk(shift: Boolean, steps: Int) = List(steps) { tab(shift); focused() }

    private fun reach(name: String, shift: Boolean) {
        var n = 0
        while (focused() != name) { assertTrue("never reached $name (last was ${focused()})", n++ < 20); tab(shift) }
    }

    @Test fun firstOnPageTabFromThePageLabelEntersTheWidgetAtItsFirstControl() {
        addControls()
        reach(label, shift = false)
        assertEquals(listOf("B1", "B2", "B3", "Agent usage, widget", "Reload data", "AppA", "DockApp, dock", "Apps", "More options", label), walk(false, 10))
    }

    @Test fun firstOnPageShiftTabWalksBackToThePageLabelAndTheChromeWithoutLooping() {
        addControls()
        reach("DockApp, dock", shift = false)
        assertEquals(
            listOf("AppA", "Reload data", "Agent usage, widget", "B3", "B2", "B1", label, "More options", "Apps", "DockApp, dock"),
            walk(true, 10),
        )
    }

    @Test fun secondOnPageTabAndShiftTabAreTheMirrorOfEachOther() {
        addControls()
        reach(label, shift = false)
        val fwd = walk(false, 9)
        assertEquals(listOf("AppA", "Agent usage, widget", "Reload data", "B1", "B2", "B3", "DockApp, dock", "Apps", "More options"), fwd)
        reach("DockApp, dock", shift = true)
        assertEquals(listOf("B3", "B2", "B1", "Reload data", "Agent usage, widget", "AppA", label, "More options", "Apps"), walk(true, 9))
    }

    @Test fun thirdOnPageShiftTabFromAWidgetBelowEntersTheWidgetAboveAtItsLastControl() {
        addControls()
        reach("DockApp, dock", shift = false)
        val back = walk(true, 10)
        assertEquals(listOf("C3", "C2", "C1", "B3", "B2", "B1", "Reload data", "Agent usage, widget", "AppA", label), back)
        assertEquals(listOf("More options", "Apps", "DockApp, dock"), walk(true, 3))
    }

    @Test fun thirdOnPageTabEntersEachWidgetAtItsFirstControl() {
        addControls()
        reach(label, shift = false)
        assertEquals(
            listOf("AppA", "Agent usage, widget", "Reload data", "B1", "B2", "B3", "C1", "C2", "C3", "DockApp, dock", "Apps", "More options", label),
            walk(false, 13),
        )
    }

    /** The unbind case from #447 still holds with the new wiring: a widget that loses its controls drops out of the walk. */
    @Test fun firstOnPageAWidgetWithoutControlsIsSkippedAndTheWalkStillReachesTheChrome() {
        compose.waitForIdle()
        reach(label, shift = false)
        assertEquals(listOf("Agent usage, widget", "Reload data", "AppA", "DockApp, dock", "Apps", "More options", label), walk(false, 7))
        assertEquals(listOf("More options", "Apps", "DockApp, dock", "AppA"), walk(true, 4))
    }

    /** A bind or unbind that adds or removes controls changes the walk: the widget is entered once it has them and skipped once it has none. */
    @Test fun firstOnPageControlsAddedLaterAreEnteredAndRemovedOnesAreSkipped() {
        compose.waitForIdle()
        reach(label, shift = false)
        assertEquals("Agent usage, widget", walk(false, 1).single())
        addControls()
        reach(label, shift = true)
        assertEquals(listOf("B1", "B2", "B3", "Agent usage, widget"), walk(false, 4))
        compose.runOnUiThread { hosts().forEach { it.removeAllViews() } }
        compose.waitForIdle()
        reach(label, shift = false)
        assertEquals("Agent usage, widget", walk(false, 1).single())
    }
}
