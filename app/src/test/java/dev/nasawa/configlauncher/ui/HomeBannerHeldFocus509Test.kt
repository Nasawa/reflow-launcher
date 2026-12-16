package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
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
import androidx.compose.ui.focus.FocusManager
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #509 / #510 screen level (recheck 13 rows 220, 221, 227, 228): touching the permissions banner's close button decides by
 * what had focus at the touch's first down. Nothing focused: nothing is focused afterwards. Focus on a control inside a hosted
 * widget: that same control keeps it, or the widget's own view if the control was rebuilt away. Touches are modelled as in
 * HomeBanner497Test. The clock is the test's; no real clock.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeBannerHeldFocus509Test {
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
    /** Set before the activity launches (field initializers run before the rules), so the first composition reports it. */
    private var seenTab: HomeTab? = null
    init { HomeTab.homeTabSeen = { seenTab = it } }
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val seen = mutableListOf<String>()
    private var fm: FocusManager? = null
    @Before fun hooks() { HomeTab.focusManagerSeen = { fm = it }; HomeTab.bannerFocusSeen = { seen += it }; compose.waitForIdle() }
    @After fun clearHooks() { HomeTab.homeTabSeen = null; HomeTab.focusManagerSeen = null; HomeTab.bannerFocusSeen = null }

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
        (hostView()?.findFocus() as? Button)?.let { return it.text.toString() }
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

    private fun rootFocus(): String {
        val f = compose.activity.window.decorView.findFocus() ?: return "null"
        return f.javaClass.simpleName + (if (f is Button) "(" + f.text + ")" else "") + "#" + Integer.toHexString(System.identityHashCode(f))
    }

    private fun hostLabel(): String {
        val h = hostView() ?: return "(no host)"
        val f = h.findFocus()
        if (f is Button) return f.text.toString()
        if (f != null && f === h) return "HOST"
        return focused() ?: "(none)"
    }
    private fun addControls(ids: Boolean = false) {
        val host = hostView()!!
        for (t in listOf("1", "2", "3")) host.addView(Button(compose.activity).apply { text = "B" + t; isFocusable = true; if (ids) id = 1000 + t.toInt() })
        compose.waitForIdle()
    }
    private fun gridTapThatDropsFocus() {
        // The device order: the window enters touch mode, then the grid finger's down is delivered, then focus goes.
        enterTouchMode()
        compose.onRoot().performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.9f, height * 0.62f)) }
        compose.runOnUiThread { fm!!.clearFocus(force = true) }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { up() }
        settle()
    }

    /** Rows 220, 221: a grid tap dropped focus, then close is touched: nothing is focused afterwards, not the page label. */
    @Test fun closeAfterAGridTapThatDroppedFocusRefocusesNothing() {
        tabTo("Apps")
        gridTapThatDropsFocus()
        assertEquals("nothing focused before close", "(none)", focused() ?: "(none)")
        dismiss().performTouchInput { click() }
        settle()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("nothing is refocused", "(none)", focused() ?: "(none)")
    }

    /**
     * #509 (Archimedes, recheck 14): after a close that found nothing focused, nothing may take focus until the next key or
     * touch, however late: here a view that can take focus in touch mode asks for it well after FOCUS_RESTORE_FRAMES, and
     * Apps asks too. Both are cleared. The next key ends the hold.
     */
    @Test fun focusTakenLongAfterANothingFocusedCloseIsStillCleared() {
        tabTo("Apps")
        gridTapThatDropsFocus()
        dismiss().performTouchInput { click() }
        settle()
        assertEquals("(none)", focused() ?: "(none)")
        repeat(FOCUS_RESTORE_FRAMES * 3) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
        val late = Button(compose.activity).apply { text = "LATE"; isFocusable = true; isFocusableInTouchMode = true }
        compose.runOnUiThread { hostView()!!.addView(late) }
        compose.waitForIdle()
        compose.runOnUiThread { late.requestFocus() }
        compose.waitForIdle(); settle()
        assertEquals("a late view focus is cleared", "(none)", focused() ?: "(none)")
        compose.runOnUiThread { fm!!.moveFocus(androidx.compose.ui.focus.FocusDirection.Enter) }
        runCatching { compose.onAllNodesWithText("Apps").onFirst().performSemanticsAction(SemanticsActions.RequestFocus) }
        compose.waitForIdle(); settle()
        assertEquals("late Compose focus (Apps included) is cleared", "(none)", focused() ?: "(none)")
        tab()
        assertNotNull("the next key ends the hold", focused())
    }

    /** Row 220 variant: close takes focus itself during the touch (the probe that reproduced the page-label landing). */
    @Test fun closeThatTakesFocusItselfAfterAGridTapStillRefocusesNothing() {
        tabTo("Apps")
        gridTapThatDropsFocus()
        dismiss().performTouchInput { down(center) }
        compose.runOnUiThread {
            val decor = compose.activity.window.decorView
            val root: Any = android.view.View::class.java.getDeclaredMethod("getViewRootImpl").apply { isAccessible = true }.invoke(decor)!!
            root.javaClass.getDeclaredMethod("ensureTouchMode", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(root, false)
        }
        compose.waitForIdle()
        dismiss().performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        // #509: the banner was blocked from focus at this touch's first down, not only after the click.
        assertTrue("close could not take focus during the touch (focus " + focused() + ")", focused() != "Dismiss")
        dismiss().performTouchInput { up() }
        settle()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("nothing is refocused", "(none)", focused() ?: "(none)")
        // Grace #516 should-fix 3 (R09): the keep-nothing clearing gave focusability back; the keyboard reaches a stop again.
        tab()
        assertNotNull("Tab after the collapse focuses something", focused())
    }

    /** Row 227: focus on a control inside a hosted widget, then close: the same control keeps it. */
    @Test fun closeWithFocusOnAHostedWidgetControlKeepsThatControl() {
        compose.waitForIdle(); addControls()
        tabTo("B2")
        touchClose()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("B2", hostLabel())
    }

    @Test fun closeWithFocusOnAppsKeepsApps() {
        tabTo("Apps")
        touchClose()
        assertEquals("Apps", focused())
    }

    /** Row 228: the widget's views were rebuilt (same ids) while a control had focus; #511 keeps focus in the widget, and close keeps it there. */
    @Test fun closeAfterTheWidgetWasRebuiltKeepsFocusInThatWidget() {
        compose.waitForIdle(); addControls(ids = true)
        tabTo("B2")
        val host = hostView()!!
        compose.runOnUiThread {
            host.removeAllViews()
            for (t in listOf("1", "2", "3")) host.addView(Button(compose.activity).apply { text = "N" + t; isFocusable = true })
        }
        compose.waitForIdle(); settle()
        assertEquals("HOST", hostLabel())
        touchClose()
        assertEquals("HOST", hostLabel())
    }

    /**
     * #509 / #511: focus on a control inside a hosted widget; during the close touch (after its first down, before the click)
     * the widget's views are rebuilt with new ids. The held control is gone, so focus ends on that widget's own view, never
     * on the page label or another item.
     */
    @Test fun closeWhoseHeldWidgetControlIsGoneEndsOnThatWidgetsOwnView() {
        compose.waitForIdle(); addControls()
        tabTo("B2")
        takeFocusAway()
        dismiss().performTouchInput { down(center) }
        compose.waitForIdle()
        val host = hostView()!!
        compose.runOnUiThread {
            host.removeAllViews()
            for (t in listOf("1", "2", "3")) host.addView(Button(compose.activity).apply { text = "N" + t; isFocusable = true })
        }
        compose.waitForIdle()
        dismiss().performTouchInput { up() }
        settle()
        assertFalse("the banner collapsed", bannerShown())
        assertEquals("HOST", hostLabel())
    }

    /**
     * Grace #516 nit (mutant R01): focus on a control inside the hosted widget; during the close touch the widget gets a new host
     * view (its old views are forgotten). The held control is dropped but its widget is not: focus goes to that widget's stop,
     * never the page label.
     */
    @Test fun closeAfterTheWidgetsHostViewWasSwappedMidTouchStaysOnThatWidget() {
        val tab = seenTab
        try {
            assertNotNull("the home screen's HomeTab was seen", tab)
            compose.waitForIdle(); addControls()
            tabTo("B2")
            takeFocusAway()
            dismiss().performTouchInput { down(center) }
            compose.waitForIdle()
            compose.runOnUiThread { tab!!.setHostView("h:w-gal", android.widget.FrameLayout(compose.activity)) }
            dismiss().performTouchInput { up() }
            settle()
            assertFalse("the banner collapsed", bannerShown())
            val f = focused()
            assertNotNull("something is focused", f)
            assertTrue("focus stays with the widget, not the page label (was " + f + ")", f!!.startsWith("B") || f.contains("widget", ignoreCase = true) || f.contains("Gallery", ignoreCase = true))
        } finally { HomeTab.homeTabSeen = null }
    }

    /** Grace #520 should-fix 2: can [label] take keyboard focus now? (Focus is requested out of touch mode, as a key would.) */
    private fun canTakeFocus(label: String): Boolean {
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }
        val node = compose.onAllNodes(SemanticsMatcher(label) { said(it) == label && it.config.contains(SemanticsActions.RequestFocus) }, useUnmergedTree = true)
        if (node.fetchSemanticsNodes().isEmpty()) return false
        runCatching { node.onFirst().performSemanticsAction(SemanticsActions.RequestFocus) }
        compose.waitForIdle()
        val ok = focused() == label
        compose.runOnUiThread { fm!!.clearFocus(force = true); windowTouchMode(compose.activity.window.decorView, true) }
        compose.waitForIdle()
        return ok
    }

    /**
     * Grace #520 should-fix 2 (mutant M09): a grid tap dropped focus, then a touch on × that held nothing is dragged off ×
     * and lifted, so it never clicks. The banner stays, and × must be focusable again: the first-down block is lifted when
     * the press ends.
     */
    @Test fun aNothingHeldTouchOnCloseDraggedOffLeavesCloseFocusable() {
        tabTo("Apps")
        gridTapThatDropsFocus()
        dismiss().performTouchInput { down(center) }
        compose.waitForIdle()
        dismiss().performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, height * 3f)) }
        dismiss().performTouchInput { up() }
        settle()
        assertTrue("the banner stays (the touch was not a click)", bannerShown())
        assertTrue("x can take focus again after the dragged-off touch", canTakeFocus("Dismiss"))
    }

    /**
     * Grace #520 should-fix 2 (mutant M06): after a close that found nothing focused, the next key ends the hold, so the
     * focus that key gives is kept.
     */
    @Test fun theHoldEndsOnTheNextKey() {
        tabTo("Apps")
        gridTapThatDropsFocus()
        dismiss().performTouchInput { click() }
        settle()
        assertEquals("(none)", focused() ?: "(none)")
        repeat(FOCUS_RESTORE_FRAMES * 3) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }
        tab()
        settle()
        assertNotNull("Tab after the hold focuses something and keeps it", focused())
        settle()
        assertNotNull("that focus stays", focused())
    }

    /**
     * Grace #520 should-fix 2 (mutant M07): after a close that found nothing focused, the next touch ends the hold, so focus
     * that arrives afterwards is not cleared.
     */
    @Test fun theHoldEndsOnTheNextTouch() {
        tabTo("Apps")
        gridTapThatDropsFocus()
        dismiss().performTouchInput { click() }
        settle()
        assertEquals("(none)", focused() ?: "(none)")
        // A new touch on the grid (its down is counted), then a key-like focus request out of touch mode.
        compose.onRoot().performTouchInput { down(androidx.compose.ui.geometry.Offset(width * 0.9f, height * 0.62f)) }
        compose.onRoot().performTouchInput { up() }
        settle()
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false); fm!!.moveFocus(androidx.compose.ui.focus.FocusDirection.Next) }
        compose.waitForIdle(); settle()
        assertNotNull("focus given after the next touch is kept", focused())
    }
}
