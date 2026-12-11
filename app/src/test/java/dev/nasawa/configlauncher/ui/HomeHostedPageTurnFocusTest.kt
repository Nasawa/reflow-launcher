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
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #479: a hosted widget's view holds keyboard focus (a control inside it) while its page changes under it: a launcher.json
 * write moves it to another page (after a Resize that was cancelled with Esc), and the user swipes to another page. In both
 * the widget's focus is released before its composable leaves, and a widget that stays on the page is untouched.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeHostedPageTurnFocusTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT)),
        extraPages = 1,
        hostedProvider = true, boundWidget = "w-gal" to 7, moreBound = listOf("w-two" to 8),
        extraElements = listOf(HomeScreenSeed.widget("w-gal", 0, 1, 2, 1), HomeScreenSeed.widget("w-two", 0, 2, 2, 1)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val released = mutableListOf<String>()
    @After fun clearHook() { HomeTab.hostFocusReleased = null; ElementRemoveFailure.failNext = false }

    private fun s(id: Int) = compose.activity.getString(id)

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    /** Every bound widget's host view that is on screen, top to bottom. */
    private fun hosts(): List<LongPressHostView> {
        fun find(v: View): List<LongPressHostView> =
            if (v is LongPressHostView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { find(g.getChildAt(it)) } }.orEmpty()
        return find(compose.activity.window.decorView).sortedBy { h -> IntArray(2).also(h::getLocationOnScreen)[1] }
    }

    private fun focused(): String {
        hosts().firstNotNullOfOrNull { it.findFocus() as? Button }?.let { return it.text.toString() }
        return compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
            .fetchSemanticsNodes().joinToString("|") { said(it) }
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun settle() { repeat(60) { frame(); Thread.sleep(3) }; repeat(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 4) { frame() } }

    /** Each widget's own controls, as its RemoteViews would draw them: B1..B3 on the first host, C1..C3 on the second. */
    private fun addControls(count: Int) {
        compose.waitForIdle()
        val hs = hosts()
        assertEquals("the widgets are bound and on screen", count, hs.size)
        hs.forEachIndexed { i, h -> for (t in 1..3) h.addView(Button(compose.activity).apply { text = "${"BC"[i]}$t"; isFocusable = true }) }
        compose.waitForIdle()
    }

    private fun tab() {
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }
        compose.waitForIdle()
    }

    private fun reach(control: String) {
        var n = 0
        while (focused() != control) { assertTrue("never reached $control (${focused()})", n++ < 30); tab() }
    }

    private fun moveToPage2(id: String) {
        val app = ApplicationProvider.getApplicationContext<ConfigLauncherApp>()
        val ok = kotlinx.coroutines.runBlocking { app.store.tryEdit(dev.nasawa.configlauncher.model.Edit.MoveElement(id, "p2", 0, 0)) }
        assertTrue("the move was written", ok)
    }

    @Test fun aFileMoveOfTheFocusedWidgetAfterAResizeEscReleasesItsFocusAndKeepsTheOtherWidget() {
        HomeTab.hostFocusReleased = { released += it }
        addControls(2)
        reach("B1")
        // Resize from the sheet, then Esc (Cancel): focus goes back to the widget's own view.
        compose.runOnUiThread { hosts()[0].performLongClick() }
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.menu_resize)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(s(R.string.cancel)).performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        settle()
        assertNotNull("focus is back inside the first widget (on ${focused()})", hosts()[0].findFocus())
        val second = hosts()[1]
        released.clear()
        moveToPage2("w-gal")
        settle()
        assertEquals("the moved widget's focus was released before it left the page", listOf("h:w-gal"), released)
        assertEquals("one widget is on this page now", 1, hosts().size)
        assertSame("the widget that stayed keeps its own view", second, hosts()[0])
        assertTrue(second.isAttachedToWindow)
    }

    @Test fun aFileMoveOfTheSecondWidgetLeavesTheFirstWidgetsFocusAlone() {
        HomeTab.hostFocusReleased = { released += it }
        addControls(2)
        reach("B1")
        compose.mainClock.autoAdvance = false
        moveToPage2("w-two")
        settle()
        assertEquals("only the moved widget is released (it had no focus, so nothing was cleared)", emptyList<String>(), released)
        assertEquals("the first widget keeps focus on its control", "B1", focused())
    }

    @Test fun swipingToAnotherPageReleasesTheWidgetsFocusFirst() {
        HomeTab.hostFocusReleased = { released += it }
        addControls(2)
        reach("B1")
        compose.mainClock.autoAdvance = false
        compose.onAllNodes(isRoot()).onFirst().performTouchInput { swipeLeft() }
        settle()
        assertTrue("the first widget's focus was released when the turn began (released=$released)", "h:w-gal" in released)
        assertTrue("the page turned, so the widgets are not on screen (hosts=${hosts().size})", hosts().isEmpty())
    }
}
