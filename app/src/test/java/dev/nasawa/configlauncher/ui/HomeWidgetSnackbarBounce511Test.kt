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
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * #511 (recheck 15 row 267): two hosted widgets, keyboard focus on a control of the first (W1), a keyboard removal shows the
 * Undo snackbar. When the snackbar leaves, the grid grows back and W1 is laid out again at its full size; during that pass
 * its focused control can't hold focus and the framework hands focus to the second widget's (W2's) first control, as the A51
 * did with W2's search pill. Exactly one restore runs for that relayout: focus goes back to W1's control and stays there.
 * Before the fix, W2's control was treated as a focus to restore too, and the two restores took turns (a bounce).
 * No real clock: the test clock is advanced by frames.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeWidgetSnackbarBounce511Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(
            HomeScreenSeed.folder("f-folder", "Folder", 0, 0),
            HomeScreenSeed.app("a-b", "AppB", 1, 0, HomeScreenSeed.ABSENT),
            HomeScreenSeed.app("a-a", "AppA", 0, 1),
            HomeScreenSeed.app("a-c", "AppC", 1, 2),
        ),
        extraPages = 1,
        hostedProvider = true, boundWidget = "w-gal" to 7, moreBound = listOf("w-two" to 8),
        extraElements = listOf(HomeScreenSeed.consentCard("w-ok", 0, 3), HomeScreenSeed.widget("w-gal", 2, 2), HomeScreenSeed.widget("w-two", 2, 4, 2, 1)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun said(n: SemanticsNode): String =
        (n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
            ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }).orEmpty()

    private fun hosts(): List<LongPressHostView> {
        fun find(v: View): List<LongPressHostView> =
            if (v is LongPressHostView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { find(g.getChildAt(it)) } }.orEmpty()
        return find(compose.activity.window.decorView).sortedBy { h -> IntArray(2).also(h::getLocationOnScreen)[1] }
    }
    private fun button(h: ViewGroup, text: String): Button = (0 until h.childCount).map { h.getChildAt(it) }.first { (it as? Button)?.text == text } as Button

    private fun focused(): String {
        hosts().firstNotNullOfOrNull { it.findFocus() as? Button }?.let { return it.text.toString() }
        if (hosts().any { it.isFocused }) return "HOST"
        return compose.onAllNodes(SemanticsMatcher("focused") { it.config.getOrNull(SemanticsProperties.Focused) == true })
            .fetchSemanticsNodes().joinToString("|") { said(it) }
    }

    /** What has focus, read from the views only (no wait for Compose to be idle, which a bounce would never let happen). */
    private fun viewFocus(): String {
        hosts().firstNotNullOfOrNull { it.findFocus() as? Button }?.let { return it.text.toString() }
        if (hosts().any { it.isFocused }) return "HOST"
        return compose.activity.window.decorView.findFocus()?.javaClass?.simpleName ?: "null"
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        // The looper's clock moves too (Robolectric's, not the real one), so view layout passes and posted work run.
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
    }

    private fun addControls() {
        compose.waitForIdle()
        val hs = hosts()
        assertEquals("both widgets are bound and on screen", 2, hs.size)
        hs.forEachIndexed { i, h -> for (t in 1..3) h.addView(Button(compose.activity).apply { text = "BC"[i].toString() + t; isFocusable = true; id = 2000 + 10 * i + t }) }
        compose.waitForIdle()
    }

    private fun tab() {
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false) }
        compose.onAllNodes(isRoot()).onFirst().performKeyInput { pressKey(Key.Tab) }; compose.waitForIdle()
    }
    private fun reach(control: String) { var n = 0; while (focused() != control) { assertTrue("never reached " + control + " (" + focused() + ")", n++ < 30); tab() } }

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
        assertTrue("snackbar shown", snackShown())
    }
    private fun snackShown() = compose.onAllNodesWithText(ctx.getString(R.string.merge_undo), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /**
     * Sets up row 267: focus on [control] of W1 while the snackbar is up; when W1 is next laid out at another size, the control
     * can't hold focus for that pass and focus falls to W2's first control. Returns the focus changes seen from then on.
     */
    private fun snackbarLeavesWithFocusOn(control: String): MutableList<String> {
        addControls()
        removeViaTalkBackAction("AppA")
        reach(control)
        val (w1, w2) = hosts()
        val held = button(w1, control)
        val fallback = button(w2, "C1")
        val withSnack = w1.height
        var hid = 0
        w1.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top > withSnack && bottom - top != oldBottom - oldTop && hid++ == 0) {
                held.visibility = View.GONE
                fallback.requestFocus()
                w1.post { held.visibility = View.VISIBLE }
            }
        }
        val changes = mutableListOf<String>()
        compose.activity.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, n -> changes += ((n as? Button)?.text?.toString() ?: n?.javaClass?.simpleName ?: "null") }
        compose.mainClock.autoAdvance = false
        repeat(11_000 / 16 + 60) { frame() }
        assertEquals("W1 grew back once (" + withSnack + " -> " + w1.height + "), with the control hidden for that pass", 1, hid)
        return changes
    }

    @Test fun theSnackbarLeavingKeepsFocusOnW1sControlWithoutABounce() {
        val changes = snackbarLeavesWithFocusOn("B2")
        assertEquals("back on W1's control (changes: " + changes.take(12) + ")", "B2", viewFocus())
        val settledAt = changes.size
        // 45 s at 60 frames a second, as on the device; nothing may move focus on its own.
        repeat(45 * 60) { frame() }
        assertEquals("focus stays on W1's control (changes after it settled: " + changes.drop(settledAt).take(12) + ")", "B2", viewFocus())
        assertEquals("no focus change at all once settled: " + changes.drop(settledAt).take(12), 0, changes.size - settledAt)
        assertTrue("the hand-off away and back is all there was (" + changes.take(12) + ")", changes.size <= 3)
        compose.mainClock.autoAdvance = true
        assertTrue("snackbar gone", !snackShown())
    }

    @Test fun tabAfterTheSnackbarLeftStartsFromW1() {
        snackbarLeavesWithFocusOn("B2")
        repeat(120) { frame() }
        assertEquals("B2", viewFocus())
        compose.mainClock.autoAdvance = true
        assertEquals("B2", focused())
        tab()
        assertEquals("Tab goes on from W1's control", "B3", focused())
    }

    /** When the held control is gone after the relayout (no view with its id), focus ends on W1's own view, not on W2. */
    @Test fun aControlThatIsGoneAfterTheRelayoutEndsOnW1sOwnView() {
        addControls()
        removeViaTalkBackAction("AppA")
        reach("B2")
        val (w1, w2) = hosts()
        val held = button(w1, "B2")
        val fallback = button(w2, "C1")
        val withSnack = w1.height
        var hid = 0
        w1.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top > withSnack && bottom - top != oldBottom - oldTop && hid++ == 0) {
                held.visibility = View.GONE
                fallback.requestFocus()
            }
        }
        compose.mainClock.autoAdvance = false
        repeat(11_000 / 16 + 60 + 45 * 60) { frame() }
        compose.mainClock.autoAdvance = true
        assertEquals("W1 grew back once (" + withSnack + " -> " + w1.height + ")", 1, hid)
        assertEquals("W1's own view, never W2's control", "HOST", focused())
        assertTrue("and that is W1, not W2", w1.isFocused)
    }

    /** A key or touch after the restore was scheduled and before it ran: the restore bails out, focus stays where the user is. */
    @Test fun aRestoreBailsOutIfAKeyOrTouchCameAfterItWasScheduled() {
        addControls()
        removeViaTalkBackAction("AppA")
        reach("B2")
        val (w1, w2) = hosts()
        val held = button(w1, "B2")
        val fallback = button(w2, "C1")
        val withSnack = w1.height
        var hid = 0
        w1.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top > withSnack && bottom - top != oldBottom - oldTop && hid++ == 0) {
                held.visibility = View.GONE
                fallback.requestFocus()
                UserInput.pulse()
                w1.post { held.visibility = View.VISIBLE }
            }
        }
        compose.mainClock.autoAdvance = false
        repeat(11_000 / 16 + 60 + 600) { frame() }
        assertEquals(1, hid)
        assertEquals("the input came after the fallback: no restore", "C1", viewFocus())
        compose.mainClock.autoAdvance = true
    }

    /**
     * Once the restore has settled, nothing moves focus again until the next key, touch or relayout: focus moved off W1's
     * control afterwards by something that is not the user (here: a direct request, no size change) is not pulled back.
     */
    @Test fun afterTheRestoreSettledNoRestoreRunsUntilTheNextInputOrRelayout() {
        snackbarLeavesWithFocusOn("B2")
        assertEquals("B2", viewFocus())
        val (_, w2) = hosts()
        compose.mainClock.autoAdvance = true
        compose.runOnUiThread { button(w2, "C1").requestFocus() }
        repeat(20) { compose.waitForIdle(); compose.mainClock.advanceTimeByFrame() }
        assertEquals("not pulled back to W1: the restore for that relayout already ran", "C1", viewFocus())
    }

    /**
     * Grace #524 should-fix: W1's focused control's views are rebuilt, which schedules a rebuild restore. Before it runs, a
     * newer size-only relayout happens on W2, and then focus is moved to W2's control by something that is not the user. The
     * older rebuild restore must not run any more: it would pull focus back to W1.
     */
    private fun rebuildThenMaybeRelayout(sizeChange: Boolean): String {
        addControls()
        if (sizeChange) removeViaTalkBackAction("AppA")
        reach("B2")
        val (w1, w2) = hosts()
        val held = button(w1, "B2")
        val next = button(w2, "C1")
        val h0 = w1.height
        compose.mainClock.autoAdvance = false
        if (sizeChange) repeat(608) { frame() }
        compose.runOnUiThread {
            w1.removeView(held)
            w1.addView(Button(compose.activity).apply { text = "N2"; isFocusable = true; id = 2002 })
            next.requestFocus()
        }
        if (sizeChange) repeat(11_000 / 16 + 60) { frame() } else { compose.runOnUiThread { compose.activity.window.decorView.requestLayout() }; repeat(30) { frame() } }
        val f = viewFocus()
        compose.mainClock.autoAdvance = true
        return f
    }

    @Test fun aRebuildRestoreRunsWhenNoNewerRelayoutFollows() {
        assertEquals("N2", rebuildThenMaybeRelayout(false))
    }

    @Test fun aRebuildRestoreBailsOutAfterANewerSizeOnlyRelayout() {
        assertEquals("C1", rebuildThenMaybeRelayout(true))
    }

    /**
     * Grace #524 nit: after a restore settled, a later relayout lets restores run again. After the first snackbar left and
     * focus settled on B2, a second removal shows the snackbar again; when it leaves, W1 is laid out again, B2 is hidden for
     * that pass and focus falls to C1. That relayout is newer than the settle, so B2 gets focus back.
     */
    @Test fun aLaterRelayoutLetsRestoresRunAgainAfterASettle() {
        snackbarLeavesWithFocusOn("B2")
        assertEquals("B2", viewFocus())
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        removeViaTalkBackAction("AppC")
        if (viewFocus() != "B2") compose.runOnUiThread { button(hosts()[0], "B2").requestFocus() }
        compose.waitForIdle()
        assertEquals("B2", viewFocus())
        val (w1, w2) = hosts()
        val held = button(w1, "B2")
        val fallback = button(w2, "C1")
        val withSnack = w1.height
        var hid = 0
        w1.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top > withSnack && bottom - top != oldBottom - oldTop && hid++ == 0) {
                held.visibility = View.GONE
                fallback.requestFocus()
                w1.post { held.visibility = View.VISIBLE }
            }
        }
        compose.mainClock.autoAdvance = false
        repeat(11_000 / 16 + 60) { frame() }
        assertEquals("the second snackbar leaving laid W1 out again, hiding B2 for that pass", 1, hid)
        assertEquals("the later relayout let the restore run again: back on B2", "B2", viewFocus())
        compose.mainClock.autoAdvance = true
    }
}
