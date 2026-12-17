package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #511 screen level: a hosted widget's views are rebuilt (removed and added again) while keyboard focus is inside it.
 * Focus stays in that widget: on the control with the same view id in the new views, else on the widget's own view.
 * Never a dock icon, the next widget or another item.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeWidgetRebuildFocus511Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1),
            HomeScreenSeed.app("a-c", "AppC", 1, 2),
        ),
        extraPages = 1,
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3), HomeScreenSeed.widget("w-gal", 2, 2)),
        hostedProvider = true, boundWidget = "w-gal" to 7,
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val seen = mutableListOf<String>()
    private var fm: FocusManager? = null
    @Before fun hooks() { HomeTab.focusManagerSeen = { fm = it }; HomeTab.bannerFocusSeen = { seen += it }; compose.waitForIdle() }
    @After fun clearHooks() { HomeTab.focusManagerSeen = null; HomeTab.bannerFocusSeen = null }

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun composeFocused(): String? =
        compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
            .fetchSemanticsNodes().singleOrNull()?.let(::said)

    private fun hostView(): LongPressHostView? {
        fun find(v: View): LongPressHostView? =
            if (v is LongPressHostView) v
            else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(compose.activity.window.decorView)
    }

    private fun focused(): String? {
        val h = hostView()
        val f = h?.findFocus()
        if (f is Button) return f.text.toString()
        if (f != null && f === h) return "HOST"
        return composeFocused()
    }

    private fun tab() { compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }; compose.onRoot().performKeyInput { pressKey(Key.Tab) }; compose.waitForIdle() }
    private fun tabTo(label: String, max: Int = 24) {
        var n = 0
        while (focused()?.startsWith(label) != true) { assertTrue("Tab never reached " + label + " (focus " + focused() + ")", n++ < max); tab() }
    }
    private fun settle() { repeat(FOCUS_RESTORE_FRAMES + 4) { compose.waitForIdle() } }
    private fun dismiss() = compose.onNode(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" })
    private fun bannerShown() = compose.onAllNodes(SemanticsMatcher("Dismiss") { said(it) == "Dismiss" }, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun enterTouchMode() {
        compose.runOnUiThread {
            val decor = compose.activity.window.decorView
            val root: Any = android.view.View::class.java.getDeclaredMethod("getViewRootImpl").apply { isAccessible = true }.invoke(decor)!!
            root.javaClass.getDeclaredMethod("ensureTouchMode", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(root, true)
        }
        compose.waitForIdle()
    }

    private fun takeFocusAway() {
        enterTouchMode()
        compose.runOnUiThread { fm!!.clearFocus(force = true) }
        compose.waitForIdle()
    }

    /** The A51 order on the close button: focus lost before the finger lands, then the click. */
    private fun touchClose() {
        takeFocusAway()
                dismiss().performTouchInput { click() }
        settle()
    }

    private fun labels(n: SemanticsNode): List<String> =
        listOfNotNull(n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
            n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }) + n.children.flatMap(::labels)

    private fun removeViaTalkBackAction(desc: String) {
        val label = ctx.getString(R.string.action_remove_home)
        val n = compose.onAllNodes(SemanticsMatcher("offers " + label) { x ->
            x.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == label } == true && labels(x).any { desc in it }
        }, useUnmergedTree = true).fetchSemanticsNodes().first()
        compose.runOnUiThread { n.config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == label }.action() }
        compose.waitForIdle()
        val undo = ctx.getString(R.string.merge_undo)
        assertTrue("snackbar shown", compose.onAllNodesWithText(undo, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    private fun addControls(prefix: String = "B") {
        val host = hostView()!!
        for (t in listOf("1", "2", "3")) host.addView(Button(compose.activity).apply { text = prefix + t; isFocusable = true; id = 1000 + t.toInt() })
        compose.waitForIdle()
    }
    private fun rebuild(sameIds: Boolean) {
        val host = hostView()!!
        compose.runOnUiThread {
            host.removeAllViews()
            // Recheck 18: host.context, not compose.activity: that getter drains the main looper, which ran the (now frame-driven)
            // rebuild restore between the removal and the new views, something a real RemoteViews apply never does.
            for (t in listOf("1", "2", "3")) host.addView(Button(host.context).apply { text = "N" + t; isFocusable = true; if (sameIds) id = 1000 + t.toInt() })
        }
        compose.waitForIdle()
        settle()
    }
    @Test fun aRebuildWithTheSameIdsKeepsFocusOnTheControlWithThatId() {
        compose.waitForIdle(); addControls()
        tabTo("B2")
        rebuild(true)
        assertEquals("N2", focused())
    }

    @Test fun aRebuildWithNewIdsLandsOnTheWidgetsOwnView() {
        compose.waitForIdle(); addControls()
        tabTo("B2")
        rebuild(false)
        assertEquals("HOST", focused())
        // Tab then walks the widget's new controls, so the widget still takes keyboard input.
        tab()
        assertEquals("N1", focused())
    }

    /**
     * #511 first case: a keyboard removal shows the Undo snackbar; focus is on a control inside the hosted widget; when the
     * snackbar times out the grid grows back. The widget is only re-laid out (its views are not detached), and focus must
     * stay on that control, not jump to a dock icon.
     */
    @Test fun theSnackbarLeavingAndTheGridGrowingKeepsFocusInTheWidget() {
        compose.waitForIdle(); addControls()
        val host = hostView()!!
        val before = host.height
        removeViaTalkBackAction("AppA")
        tabTo("B2")
        val heightWithSnack = host.height
        compose.mainClock.advanceTimeBy(11_000)
        compose.waitForIdle(); settle()
        val undo = ctx.getString(R.string.merge_undo)
        assertTrue("snackbar gone", compose.onAllNodesWithText(undo, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertEquals("B2", focused())
        // Grace #516 nit: the widget area really was laid out again at another size.
        assertTrue("the widget's height changed (" + before + " -> " + host.height + ")", host.height != heightWithSnack)
    }

    /**
     * #511 widened (recheck 14): the snackbar leaving re-lays out the widget area while the widget's views stay attached; during
     * that relayout the focused control briefly can't hold focus (here: hidden for the pass, as a RemoteViews reapply can do),
     * and the framework hands focus elsewhere (on the A51: the next widget's search field). No key or touch came in between, so
     * focus goes back to the same control.
     */
    @Test fun aRelayoutThatKeepsTheViewsAttachedGivesFocusBackToTheSameControl() {
        compose.waitForIdle(); addControls()
        val host = hostView()!!
        removeViaTalkBackAction("AppA")
        tabTo("B2")
        val b2 = (0 until (host as ViewGroup).childCount).map { host.getChildAt(it) }.first { (it as? Button)?.text == "B2" }
        var hid = 0
        host.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop && hid++ == 0) { b2.visibility = View.GONE; host.post { b2.visibility = View.VISIBLE } }
        }
        val heightWithSnack = host.height
        compose.mainClock.advanceTimeBy(11_000)
        compose.waitForIdle(); settle()
        assertTrue("the widget area was re-laid out at another size", host.height != heightWithSnack)
        assertEquals("the relayout hid the control once", 1, hid)
        assertTrue("B2 is still attached (no rebuild)", b2.isAttachedToWindow)
        assertEquals("B2", focused())
    }

    /** Focus had left the widget before its old views were removed: the removal doesn't pull focus back into the widget. */
    @Test fun removingViewsOfAWidgetThatNoLongerHasFocusDoesNotPullFocusBack() {
        compose.waitForIdle(); addControls()
        tabTo("B2")
        tabTo("DockApp")
        val host = hostView()!!
        compose.runOnUiThread { host.removeAllViews() }
        compose.waitForIdle(); settle()
        assertEquals("DockApp, dock", focused())
    }
}
