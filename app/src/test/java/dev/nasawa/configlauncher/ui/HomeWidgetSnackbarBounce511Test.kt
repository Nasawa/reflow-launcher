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
    /**
     * Records focus changes into [changes], leaving out a park (#511 recheck 19): focus moved onto a widget's own view while
     * its views may be rebuilt, and handed back to the same view right after. Those two hops never leave the widget.
     */
    private fun recordChanges(changes: MutableList<String>) {
        var cur: View? = compose.activity.window.decorView.findFocus()
        var parkedFrom: View? = null
        compose.activity.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, n ->
            val was = cur
            cur = n
            if (n is LongPressHostView && was != null && was !== n && inside(n, was)) { parkedFrom = was; return@addOnGlobalFocusChangeListener }
            val from = parkedFrom
            parkedFrom = null
            if (from != null && n === from) return@addOnGlobalFocusChangeListener
            changes += ((n as? Button)?.text?.toString() ?: n?.javaClass?.simpleName ?: "null")
        }
    }

    private fun snackbarLeavesWithFocusOn(control: String, afterHandOff: (w1: ViewGroup, w2: ViewGroup) -> Unit = { _, _ -> }): MutableList<String> {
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
                afterHandOff(w1, w2)
            }
        }
        val changes = mutableListOf<String>()
        recordChanges(changes)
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
        assertTrue("not W1's first control (B1)", !button(w1, "B1").isFocused)
        assertTrue("not any control inside W1", (w1 as ViewGroup).findFocus() === w1)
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
     * Once the restore has settled, a key or touch ends the claim: focus moved off W1's control after that (here: a direct
     * request, no size change) is not pulled back. (Recheck 17: without the key it is; see the tests below.)
     */
    @Test fun afterTheRestoreSettledAKeyOrTouchEndsTheClaim() {
        snackbarLeavesWithFocusOn("B2")
        assertEquals("B2", viewFocus())
        val (_, w2) = hosts()
        compose.mainClock.autoAdvance = true
        compose.runOnUiThread { UserInput.pulse(); button(w2, "C1").requestFocus() }
        repeat(20) { compose.waitForIdle(); compose.mainClock.advanceTimeByFrame() }
        assertEquals("not pulled back to W1: the user acted since", "C1", viewFocus())
    }

    /**
     * Grace #524 should-fix: W1's focused control's views are rebuilt, which schedules a rebuild restore. Before it runs, a
     * newer size-only relayout happens on W2, and then focus is moved to W2's control by something that is not the user. The
     * older rebuild restore must not run any more: it would pull focus back to W1.
     */
    private fun rebuildThenMaybeRelayout(sizeChange: Boolean): String {
        addControls()
        reach("B2")
        val (w1, w2) = hosts()
        val held = button(w1, "B2")
        val next = button(w2, "C1")
        val decor = compose.activity.window.decorView
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            w1.removeView(held)
            w1.addView(Button(w1.context).apply { text = "N2"; isFocusable = true; id = 2002 })
            next.requestFocus()
            // Recheck 18: the rebuild restore now also runs on the next frame, so the newer size-only relayout comes in the
            // same message as the rebuild, before that restore runs.
            if (sizeChange) w1.layout(w1.left, w1.top, w1.right, w1.bottom - 20)
        }
        compose.runOnUiThread { decor.requestLayout() }
        repeat(30) { frame() }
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
    /**
     * Recheck 17 (rows 283 to 287): after the relayout restore put focus back on W1's control, something that is not the user
     * moves focus to W2's first control about 0.3 s after W1 was laid out again (W1's size doesn't change again). Focus goes
     * back to W1's control once, and then stays there: no bounce.
     */
    @Test fun focusThatMovesToW2AfterTheRestoreRanGoesBackToW1sControl() {
        var moves = 0
        val changes = snackbarLeavesWithFocusOn("B2") { w1, w2 ->
            w1.postDelayed({ moves++; button(w2, "C1").requestFocus() }, 300)
        }
        assertEquals("W2 took focus once, 0.3 s after the relayout", 1, moves)
        assertEquals("back on W1's control (changes: " + changes.take(12) + ")", "B2", viewFocus())
        val settledAt = changes.size
        repeat(45 * 60) { frame() }
        assertEquals("focus stays on W1's control (changes after: " + changes.drop(settledAt).take(12) + ")", "B2", viewFocus())
        assertEquals("nothing moves focus once it is back: " + changes.drop(settledAt).take(12), settledAt, changes.size)
        assertEquals("away, back, away to W2, back: no bounce (" + changes.take(12) + ")", listOf("C1", "B2", "C1", "B2"), changes.filter { it == "B2" || it == "C1" })
        compose.mainClock.autoAdvance = true
        assertEquals("B2", focused())
        tab()
        assertEquals("Tab goes on from W1's control", "B3", focused())
    }

    /** Something keeps moving focus to W2: W1's control is restored a bounded number of times, then focus is left where it is. */
    @Test fun focusThatKeepsMovingToW2IsRestoredOnlyABoundedNumberOfTimes() {
        var moves = 0
        val changes = snackbarLeavesWithFocusOn("B2") { w1, w2 ->
            for (i in 1..8) w1.postDelayed({ moves++; button(w2, "C1").requestFocus() }, 100L * i)
        }
        assertEquals(8, moves)
        val backs = changes.count { it == "B2" }
        // Grace #527 follow-up (b), tightened: the relayout restore plus exactly MAX_RESTORES_AGAIN (2) run-agains, then none.
        assertEquals("restored a bounded number of times, not after every move (" + changes.take(24) + ")", 3, backs)
        val at = changes.size
        repeat(45 * 60) { frame() }
        assertEquals("then nothing moves focus at all: " + changes.drop(at).take(12), at, changes.size)
        compose.mainClock.autoAdvance = true
    }

    /**
     * Recheck 17: the restore runs while neither W1's control nor W1 itself can take focus yet (here: both disabled for two
     * frames). It doesn't count as settled: it tries again on the next layout pass and ends on W1's control.
     */
    @Test fun aRestoreThatCannotLandYetTriesAgainOnTheNextPass() {
        val changes = snackbarLeavesWithFocusOn("B2") { w1, _ ->
            val held = button(w1, "B2")
            w1.isEnabled = false; held.isEnabled = false
            w1.postDelayed({ w1.isEnabled = true; held.isEnabled = true }, 40)
        }
        assertEquals("on W1's control once it could take focus (changes: " + changes.take(12) + ")", "B2", viewFocus())
        compose.mainClock.autoAdvance = true
    }
    /**
     * Grace #525 should-fix (A51 rows 316/317): a relayout restore is pending (W1's control is still hidden, so it waits for
     * another pass), and a newer size change of W1 comes in a later layout pass before it runs. The older restore must not
     * run any more, even once the control is back. The size changes of the pass the restore was scheduled in (W2 is laid
     * out in it too) don't cancel it: see theSnackbarLeavingKeepsFocusOnW1sControlWithoutABounce.
     */
    @Test fun aPendingRelayoutRestoreBailsOutAfterANewerSizeChange() {
        var resized = 0
        val changes = snackbarLeavesWithFocusOnHidden("B2") { w1, held ->
            w1.postDelayed({ resized++; w1.layout(w1.left, w1.top, w1.right, w1.bottom - 20) }, 20)
            w1.postDelayed({ held.visibility = View.VISIBLE }, 60)
        }
        assertEquals(1, resized)
        assertEquals("the older restore didn't run after the newer relayout (changes: " + changes.take(12) + ")", "C1", viewFocus())
        compose.mainClock.autoAdvance = true
    }

    /** The control case for the test above: no newer size change, so the pending restore runs once the control is back. */
    @Test fun aPendingRelayoutRestoreRunsOnceTheControlIsBack() {
        val changes = snackbarLeavesWithFocusOnHidden("B2") { w1, held -> w1.postDelayed({ held.visibility = View.VISIBLE }, 40) }
        assertEquals("back on W1's control (changes: " + changes.take(12) + ")", "B2", viewFocus())
        compose.mainClock.autoAdvance = true
    }

    /** Like [snackbarLeavesWithFocusOn], but the control stays hidden until [then] shows it again. */
    private fun snackbarLeavesWithFocusOnHidden(control: String, then: (w1: ViewGroup, held: View) -> Unit): MutableList<String> {
        addControls()
        removeViaTalkBackAction("AppA")
        reach(control)
        val (w1, w2) = hosts()
        val held = button(w1, control)
        val withSnack = w1.height
        var hid = 0
        w1.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top > withSnack && bottom - top != oldBottom - oldTop && hid++ == 0) {
                held.visibility = View.GONE
                button(w2, "C1").requestFocus()
                then(w1, held)
            }
        }
        val changes = mutableListOf<String>()
        recordChanges(changes)
        compose.mainClock.autoAdvance = false
        repeat(11_000 / 16 + 60) { frame() }
        assertTrue("W1 grew back (" + withSnack + " -> " + w1.height + ")", hid >= 1)
        return changes
    }
    /**
     * Recheck 17 (row 286): the control is gone after the relayout, so the restore lands on W1's own view; 0.3 s later
     * something that is not the user moves focus to W2. It goes back to W1's own view, never staying on W2.
     */
    @Test fun focusMovedOffW1sOwnViewToW2GoesBackToW1() {
        addControls()
        removeViaTalkBackAction("AppA")
        reach("B2")
        val (w1, w2) = hosts()
        val held = button(w1, "B2")
        val fallback = button(w2, "C1")
        val withSnack = w1.height
        var hid = 0
        var moved = 0
        w1.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top > withSnack && bottom - top != oldBottom - oldTop && hid++ == 0) {
                held.visibility = View.GONE
                fallback.requestFocus()
                w1.postDelayed({ moved++; fallback.requestFocus() }, 300)
            }
        }
        compose.mainClock.autoAdvance = false
        repeat(11_000 / 16 + 60 + 45 * 60) { frame() }
        compose.mainClock.autoAdvance = true
        assertEquals(1, hid)
        assertEquals(1, moved)
        assertEquals("W1's own view again, not W2's control", "HOST", focused())
        assertTrue(w1.isFocused)
    }
    /**
     * Recheck 18: when the snackbar leaves, W1 grows back and its provider's views for the larger size replace the compact ones
     * (an AppWidgetHostView applying another RemoteViews layout re-inflates its views), so the focused control's views are
     * rebuilt; [sameIds] says whether the new views keep the control's id. Then [afterRebuild] runs (0.3 s later moves etc.).
     * Returns the focus changes seen from the start of the leave.
     */
    private fun snackbarLeavesAndW1Rebuilds(sameIds: Boolean, addLaterMs: Long = 0, afterRebuild: (w1: ViewGroup, w2: ViewGroup) -> Unit = { _, _ -> }): MutableList<String> {
        addControls()
        removeViaTalkBackAction("AppA")
        reach("B2")
        val (w1, w2) = hosts()
        val withSnack = w1.height
        var rebuilt = 0
        w1.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top > withSnack && bottom - top != oldBottom - oldTop && rebuilt++ == 0) {
                w1.post {
                    w1.removeAllViews()
                    // w1.context, not compose.activity: that getter drains the main looper, which would run posted work mid-rebuild.
                    val add = {
                        for (t in 1..3) w1.addView(Button(w1.context).apply { text = "N" + t; isFocusable = true; id = if (sameIds) 2000 + t else 3000 + t })
                        afterRebuild(w1, w2)
                    }
                    if (addLaterMs > 0) w1.postDelayed(add, addLaterMs) else add()
                }
            }
        }
        val changes = mutableListOf<String>()
        compose.activity.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, n -> changes += ((n as? Button)?.text?.toString() ?: (if (n === w1) "HOST" else n?.javaClass?.simpleName) ?: "null") }
        compose.mainClock.autoAdvance = false
        repeat(11_000 / 16 + 60) { frame() }
        assertEquals("W1 grew back once and its views were rebuilt", 1, rebuilt)
        return changes
    }

    @Test fun afterTheCompactRebuildFocusMovedToW2GoesBackToTheSameControl() {
        var moved = 0
        val changes = snackbarLeavesAndW1Rebuilds(true) { w1, w2 -> w1.postDelayed({ moved++; button(w2, "C1").requestFocus() }, 300) }
        assertEquals(1, moved)
        assertEquals("back on the control with the same id (changes: " + changes.take(12) + ")", "N2", viewFocus())
        val at = changes.size
        repeat(45 * 60) { frame() }
        assertEquals("no bounce: nothing moves afterwards (" + changes.drop(at).take(12) + ")", at, changes.size)
        assertEquals("N2", viewFocus())
        compose.mainClock.autoAdvance = true
        assertEquals("N2", focused())
        tab()
        assertEquals("Tab goes on from W1's control", "N3", focused())
    }

    @Test fun afterTheCompactRebuildWithoutTheControlFocusMovedToW2GoesBackToW1sOwnView() {
        val changes = snackbarLeavesAndW1Rebuilds(false) { w1, w2 -> w1.postDelayed({ button(w2, "C1").requestFocus() }, 300) }
        repeat(45 * 60) { frame() }
        compose.mainClock.autoAdvance = true
        assertEquals("W1's own view, not W2 or a sibling control (changes: " + changes.take(12) + ")", "HOST", focused())
        assertTrue(hosts()[0].isFocused)
        assertTrue("not W1's first control (N1)", !button(hosts()[0], "N1").isFocused)
        assertTrue("not any control inside W1", hosts()[0].findFocus() === hosts()[0])
    }

    @Test fun afterTheCompactRebuildAKeyBeforeTheMoveLeavesFocusOnW2() {
        val changes = snackbarLeavesAndW1Rebuilds(true) { w1, w2 -> w1.postDelayed({ UserInput.pulse(); button(w2, "C1").requestFocus() }, 300) }
        repeat(600) { frame() }
        assertEquals("the user acted: focus stays on W2 (changes: " + changes.take(12) + ")", "C1", viewFocus())
        compose.mainClock.autoAdvance = true
    }
    /**
     * Recheck 18 (Grace's nit): the held control stays hidden, so every pass finds nothing to restore; once the passes run
     * out, focus ends on W1's own view, never on another control of W1 (B1, its "mic") and never on W2.
     */
    @Test fun aRelayoutRestoreOutOfPassesEndsOnW1sOwnViewNotASiblingControl() {
        val changes = snackbarLeavesWithFocusOnHidden("B2") { _, _ -> }
        repeat(600) { frame() }
        compose.mainClock.autoAdvance = true
        assertEquals("W1's own view (changes: " + changes.take(12) + ")", "HOST", focused())
        assertTrue(hosts()[0].isFocused)
    }

    /**
     * Recheck 18: nothing of W1's own can take focus (W1 and its held control disabled for good), only its other controls can.
     * The passes run out without settling for a sibling: focus never ends on B1 or B3.
     */
    @Test fun aRelayoutRestoreThatCannotLandNeverFallsBackToASiblingControl() {
        val changes = snackbarLeavesWithFocusOn("B2") { w1, _ -> w1.isEnabled = false; button(w1, "B2").isEnabled = false }
        repeat(600) { frame() }
        val f = viewFocus()
        assertTrue("not another control of W1: " + f + " (changes: " + changes.take(12) + ")", f != "B1" && f != "B3")
        compose.mainClock.autoAdvance = true
    }

    /** Recheck 18: the same for the rebuild restore: the new views keep the id, but neither W1 nor its new control can take focus. */
    @Test fun aRebuildRestoreThatCannotLandNeverFallsBackToASiblingControl() {
        val changes = snackbarLeavesAndW1Rebuilds(true) { w1, _ -> w1.isEnabled = false; button(w1, "N2").isEnabled = false }
        repeat(600) { frame() }
        val f = viewFocus()
        assertTrue("not another control of W1: " + f + " (changes: " + changes.take(12) + ")", f != "N1" && f != "N3")
        compose.mainClock.autoAdvance = true
    }

    /** Recheck 18: the rebuild restore ran while the new control couldn't take focus yet; it tries again and ends on it. */
    @Test fun aRebuildRestoreThatCannotLandYetTriesAgain() {
        val changes = snackbarLeavesAndW1Rebuilds(true) { w1, _ ->
            val n2 = button(w1, "N2")
            w1.isEnabled = false; n2.isEnabled = false
            w1.postDelayed({ w1.isEnabled = true; n2.isEnabled = true }, 40)
        }
        assertEquals("on the new control with the held id (changes: " + changes.take(12) + ")", "N2", viewFocus())
        compose.mainClock.autoAdvance = true
    }
    /** Recheck 18: the new views come a frame after the old ones left; the restore waits for them and ends on the same control. */
    @Test fun aRebuildWhoseNewViewsComeAFrameLaterEndsOnTheSameControl() {
        val changes = snackbarLeavesAndW1Rebuilds(true, addLaterMs = 20)
        assertEquals("the control with the held id (changes: " + changes.take(12) + ")", "N2", viewFocus())
        compose.mainClock.autoAdvance = true
    }
    /**
     * Recheck 18: a rebuild with no window layout pass after it (a widget's requestLayout inside Compose only remeasures it), as a
     * provider redraw on its own can be: the rebuild restore still runs, on the next frame.
     */
    @Test fun aRebuildRestoreRunsWithoutAWindowLayoutPass() {
        addControls()
        reach("B2")
        val (w1, w2) = hosts()
        val held = button(w1, "B2")
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            w1.removeView(held)
            w1.addView(Button(w1.context).apply { text = "N2"; isFocusable = true; id = 2002 })
            button(w2, "C1").requestFocus()
        }
        repeat(30) { frame() }
        assertEquals("N2", viewFocus())
        compose.mainClock.autoAdvance = true
    }
    /**
     * Archimedes (#527): during the relayout neither the held control nor W1's own view can take focus (both disabled for about
     * 0.3 s). The restore does nothing and doesn't settle: afterwards, with no key, touch or new relayout, focus put back on the
     * held control and then moved off it to W2 is restored again. (Had it settled, that move would stay on W2.)
     */
    @Test fun aRelayoutRestoreWhoseOwnViewCannotTakeFocusDoesNotSettle() {
        val changes = snackbarLeavesWithFocusOn("B2") { w1, _ ->
            w1.isEnabled = false; button(w1, "B2").isEnabled = false
            w1.postDelayed({ w1.isEnabled = true; button(w1, "B2").isEnabled = true }, 300)
        }
        repeat(60) { frame() }
        val (w1, w2) = hosts()
        assertTrue("nothing in W1 took focus while it couldn't (changes: " + changes.take(12) + ")", !w1.isFocused)
        assertTrue("not W1's first control (changes: " + changes.take(12) + ")", !button(w1, "B1").isFocused)
        compose.runOnUiThread { button(w1, "B2").requestFocus() }
        repeat(5) { frame() }
        assertEquals("B2", viewFocus())
        compose.runOnUiThread { button(w2, "C1").requestFocus() }
        repeat(60) { frame() }
        assertEquals("not settled, so the later move off B2 was restored (changes: " + changes.take(16) + ")", "B2", viewFocus())
        compose.mainClock.autoAdvance = true
    }

    /**
     * Archimedes (#527), rebuild restore: the new views have the held id, but neither that control nor W1's own view can take
     * focus for about 0.3 s. Nothing moves into another control, and it doesn't settle (checked as in the relayout test).
     */
    @Test fun aRebuildRestoreWhoseOwnViewCannotTakeFocusDoesNotSettle() {
        val changes = snackbarLeavesAndW1Rebuilds(true) { w1, _ ->
            w1.isEnabled = false; button(w1, "N2").isEnabled = false
            w1.postDelayed({ w1.isEnabled = true; button(w1, "N2").isEnabled = true }, 300)
        }
        repeat(60) { frame() }
        val (w1, w2) = hosts()
        assertTrue("nothing in W1 took focus while it couldn't (changes: " + changes.take(12) + ")", !w1.isFocused)
        assertTrue("not W1's first control (changes: " + changes.take(12) + ")", !button(w1, "N1").isFocused)
        compose.runOnUiThread { button(w1, "N2").requestFocus() }
        repeat(5) { frame() }
        assertEquals("N2", viewFocus())
        compose.runOnUiThread { button(w2, "C1").requestFocus() }
        repeat(60) { frame() }
        assertEquals("not settled, so the later move off N2 was restored (changes: " + changes.take(16) + ")", "N2", viewFocus())
        compose.mainClock.autoAdvance = true
    }
    /**
     * Grace #527 follow-up: right after the rebuild (before the rebuild restore runs) focus lands on N1, a sibling of the held
     * control, with no input. That leaves the rebuild unsettled for run-again, so focus moved on to W2 later, with no key or
     * touch, stays on W2.
     */
    @Test fun afterTheRebuildFocusOnASiblingThenMovedToW2StaysOnW2() {
        val changes = snackbarLeavesAndW1Rebuilds(true) { w1, w2 ->
            button(w1, "N1").requestFocus()
            w1.postDelayed({ button(w2, "C1").requestFocus() }, 300)
        }
        repeat(120) { frame() }
        assertEquals("stays on W2 (changes: " + changes.take(12) + ")", "C1", viewFocus())
        compose.mainClock.autoAdvance = true
    }

    // #511 recheck 19 (Archimedes: prevent the loss): focus is parked on W1's own view while its views are rebuilt.

    private fun inside(w: View, v: View?): Boolean { var p = v; while (p != null) { if (p === w) return true; p = p.parent as? View }; return false }

    private fun remoteViews(layout: Int): android.widget.RemoteViews {
        val pi = android.app.PendingIntent.getActivity(ctx, 0, android.content.Intent(), android.app.PendingIntent.FLAG_IMMUTABLE)
        return android.widget.RemoteViews(ctx.packageName, layout).apply {
            // Clickable views are keyboard-focusable (focusable auto).
            setTextViewText(android.R.id.text1, "T1"); setOnClickPendingIntent(android.R.id.text1, pi)
            if (layout != android.R.layout.simple_list_item_1) { setTextViewText(android.R.id.text2, "T2"); setOnClickPendingIntent(android.R.id.text2, pi) }
        }
    }

    /** Every view that gets focus from now on, with whether it is inside [w1]. */
    private fun watchFocus(w1: View): MutableList<Pair<String, Boolean>> {
        val seen = mutableListOf<Pair<String, Boolean>>()
        compose.activity.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, n -> seen += FocusTrace.name(n) to inside(w1, n) }
        return seen
    }

    private fun providerUpdate(next: Int): Triple<ViewGroup, MutableList<Pair<String, Boolean>>, MutableList<String>> {
        compose.waitForIdle()
        val (w1, _) = hosts()
        compose.runOnUiThread { w1.updateAppWidget(remoteViews(android.R.layout.simple_list_item_2)) }
        compose.waitForIdle()
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false); w1.findViewById<View>(android.R.id.text2).requestFocus() }
        compose.waitForIdle()
        assertTrue("T2 has focus", w1.findViewById<View>(android.R.id.text2).isFocused)
        val old = w1.findViewById<View>(android.R.id.text2)
        val seen = watchFocus(w1)
        val trace = mutableListOf<String>()
        FocusTrace.clock = { 4242L }
        FocusTrace.sink = { trace += it }
        try {
            compose.runOnUiThread { w1.updateAppWidget(remoteViews(next)) }
            compose.mainClock.autoAdvance = false
            repeat(120) { frame() }
            compose.mainClock.autoAdvance = true
        } finally { FocusTrace.sink = null; FocusTrace.clock = { android.os.SystemClock.uptimeMillis() } }
        assertTrue("the provider's new layout rebuilt the views", !old.isAttachedToWindow)
        return Triple(w1, seen, trace)
    }

    /** A provider update with another layout rebuilds W1's views (same ids): focus never leaves W1, and ends on the same control. */
    @Test fun aProviderRebuildNeverPutsFocusOnAnotherWidget() {
        val (w1, seen, trace) = providerUpdate(android.R.layout.two_line_list_item)
        assertTrue("focus never left W1, at any point: " + seen, seen.all { it.second })
        assertTrue("it went somewhere (the park): " + seen, seen.isNotEmpty())
        val now = w1.findFocus()
        assertTrue("ends on the control with the same id (" + FocusTrace.name(now) + ")", now != null && now.id == android.R.id.text2 && now.isFocused)
        assertEquals("the widget's descendant focusability is back", ViewGroup.FOCUS_BEFORE_DESCENDANTS, w1.descendantFocusability)
        assertTrue("the trace saw the park, with the injected clock: " + trace, trace.any { it.startsWith("t=4242 park update on") })
        assertTrue("and the hand-back: " + trace, trace.any { it.contains("unpark update -> 'T2'") })
    }

    /** The new layout has no control with the held id: focus ends on W1's own view, never on another widget or W1's first control. */
    @Test fun aProviderRebuildWithoutTheControlEndsOnW1sOwnView() {
        val (w1, seen, _) = providerUpdate(android.R.layout.simple_list_item_1)
        assertTrue("focus never left W1, at any point: " + seen, seen.all { it.second })
        assertTrue("W1's own view", w1.isFocused)
        assertEquals(ViewGroup.FOCUS_BEFORE_DESCENDANTS, w1.descendantFocusability)
    }

    /**
     * The size-change path: on API 31+ AppWidgetHostView switches a sized RemoteViews layout inside its own onLayout, not
     * through updateAppWidget. Here W1's content rebuilds its controls (same ids) inside W1's layout pass when W1 grows back
     * as the snackbar leaves. Focus never leaves W1, at any point, and ends on the same control.
     */
    @Test fun aRebuildInsideW1sLayoutWhenItGrowsNeverPutsFocusOnAnotherWidget() {
        compose.waitForIdle()
        val (w1, _) = hosts()
        class Content(c: android.content.Context) : android.widget.FrameLayout(c) {
            var rebuilds = 0
            var armed = false
            fun fill(prefix: String) {
                removeAllViews()
                val row = android.widget.LinearLayout(context)
                for (t in 1..3) row.addView(Button(context).apply { text = prefix + t; isFocusable = true; id = 4000 + t })
                addView(row)
            }
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                if (changed && armed) { armed = false; rebuilds++; fill("S") }   // the layout for the new size, inflated in this pass
                super.onLayout(changed, l, t, r, b)
            }
        }
        val content = Content(w1.context).apply { fill("R") }
        compose.runOnUiThread { w1.addView(content) }
        compose.waitForIdle()
        removeViaTalkBackAction("AppA")
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false); w1.findViewById<View>(4002).requestFocus() }
        compose.waitForIdle()
        assertEquals("R2", (w1.findFocus() as? Button)?.text?.toString())
        content.armed = true
        val seen = watchFocus(w1)
        val trace = mutableListOf<String>()
        FocusTrace.clock = { 7L }
        FocusTrace.sink = { trace += it }
        compose.mainClock.autoAdvance = false
        try { repeat(11_000 / 16 + 60 + 120) { frame() } } finally { FocusTrace.sink = null; FocusTrace.clock = { android.os.SystemClock.uptimeMillis() } }
        compose.mainClock.autoAdvance = true
        assertTrue("W1's content was rebuilt inside its layout (" + content.rebuilds + ")", content.rebuilds >= 1)
        assertTrue("focus never left W1, at any point: " + seen, seen.all { it.second })
        assertEquals("the same control (by id) in the new views (" + seen + ")", "S2", (w1.findFocus() as? Button)?.text?.toString())
        assertEquals(ViewGroup.FOCUS_BEFORE_DESCENDANTS, w1.descendantFocusability)
        assertTrue("the trace saw the resize park, with the injected clock: " + trace, trace.any { it.startsWith("t=7 park resize on") })
        assertTrue("and the hand-back once the new control was laid out: " + trace, trace.any { it.contains("unpark resize -> 'S2'") })
    }

    // Grace #528 test gaps (test-only follow-ups).

    /**
     * Grace #528 nit 2 (GRACE_UNPARK_other_focus_overridden): W1's content is rebuilt inside its layout pass, so the hand-back
     * is deferred until the new control is laid out. Before that, something else (here W2's C1) takes focus. The deferred
     * hand-back must leave it there, not pull focus back to W1.
     */
    @Test fun aDeferredHandBackLeavesFocusWhereSomethingElseMovedIt() {
        compose.waitForIdle()
        val (w1, w2) = hosts()
        class Content(c: android.content.Context) : android.widget.FrameLayout(c) {
            var rebuilds = 0
            var armed = false
            fun fill(prefix: String) {
                removeAllViews()
                val row = android.widget.LinearLayout(context)
                for (t in 1..3) row.addView(Button(context).apply { text = prefix + t; isFocusable = true; id = 4000 + t })
                addView(row)
            }
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                if (changed && armed) { armed = false; rebuilds++; fill("S") }
                super.onLayout(changed, l, t, r, b)
            }
        }
        val content = Content(w1.context).apply { fill("R") }
        compose.runOnUiThread { w1.addView(content) }
        compose.waitForIdle()
        removeViaTalkBackAction("AppA")
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false); w1.findViewById<View>(4002).requestFocus() }
        compose.waitForIdle()
        assertEquals("R2", (w1.findFocus() as? Button)?.text?.toString())
        compose.runOnUiThread { w2.addView(Button(w2.context).apply { text = "C1"; isFocusable = true; id = 5001 }) }
        compose.waitForIdle()
        content.armed = true
        var moved = 0
        val trace = mutableListOf<String>()
        FocusTrace.clock = { 9L }
        FocusTrace.sink = { line ->
            trace += line
            if (moved == 0 && line.contains("unpark resize deferred")) {
                moved++
                // Not button(): while W2 lays out, its control may sit deeper than its direct children.
                fun find(v: View): Button? { if (v is Button && v.text.toString() == "C1") return v; if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }; return null }
                find(w2)!!.requestFocus()
            }
        }
        compose.mainClock.autoAdvance = false
        try { repeat(11_000 / 16 + 60 + 120) { frame() } } finally { FocusTrace.sink = null; FocusTrace.clock = { android.os.SystemClock.uptimeMillis() } }
        compose.mainClock.autoAdvance = true
        assertTrue("W1's content was rebuilt inside its layout", content.rebuilds >= 1)
        assertEquals("the hand-back was deferred (" + trace + ")", 1, moved)
        assertEquals("focus stays where it was moved meanwhile (" + trace + ")", "C1", viewFocus())
    }

    /**
     * Grace #528 nit 3 (GRACE_HANDBACK_to_any_view): W1's content is rebuilt inside its layout pass (the size-change path), and
     * in that same pass, before the new controls are added, the held control is moved out of W1 into W2 (still attached,
     * focusable and shown). The hand-back must not follow it there: focus goes to the control with the same id in the new views.
     */
    @Test fun aHandBackDoesNotFollowTheHeldControlOutOfItsWidget() {
        compose.waitForIdle()
        val (w1, w2) = hosts()
        class Content(c: android.content.Context) : android.widget.FrameLayout(c) {
            var rebuilds = 0
            var armed = false
            var held: View? = null
            var movedOut = 0
            fun fill(prefix: String) {
                removeAllViews()
                val row = android.widget.LinearLayout(context)
                for (t in 1..3) row.addView(Button(context).apply { text = prefix + t; isFocusable = true; id = 4000 + t })
                addView(row)
            }
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                if (changed && armed) {
                    armed = false; rebuilds++
                    val h = held!!
                    (h.parent as ViewGroup).removeView(h)
                    w2.addView(h)
                    movedOut++
                    fill("S")
                }
                super.onLayout(changed, l, t, r, b)
            }
        }
        val content = Content(w1.context).apply { fill("R") }
        compose.runOnUiThread { w1.addView(content) }
        compose.waitForIdle()
        removeViaTalkBackAction("AppA")
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false); w1.findViewById<View>(4002).requestFocus() }
        compose.waitForIdle()
        val held = w1.findViewById<View>(4002)
        assertTrue("R2 has focus", held.isFocused)
        content.held = held
        content.armed = true
        val seen = watchFocus(w1)
        val trace = mutableListOf<String>()
        FocusTrace.clock = { 11L }
        FocusTrace.sink = { trace += it }
        compose.mainClock.autoAdvance = false
        try { repeat(11_000 / 16 + 60 + 120) { frame() } } finally { FocusTrace.sink = null; FocusTrace.clock = { android.os.SystemClock.uptimeMillis() } }
        compose.mainClock.autoAdvance = true
        assertTrue("W1's content was rebuilt inside its layout", content.rebuilds >= 1)
        assertEquals("the held control was moved out of W1", 1, content.movedOut)
        assertTrue("focus never went to the control that left W1 (" + seen + ")", !held.isFocused)
        assertEquals("ends on the control with the same id in the new views (" + seen + ")", "S2", (w1.findFocus() as? Button)?.text?.toString())
    }

    /**
     * Grace #528 nit 2, the guard at the start of unpark: W1 only grows (its controls stay, laid out), so the hand-back is not
     * deferred. While W1 lays out at the new size, after the park and before the unpark, something else (W2's C1) takes focus.
     * The unpark must leave it there.
     */
    @Test fun anUnparkLeavesFocusWhereSomethingElseMovedItDuringTheLayout() {
        compose.waitForIdle()
        val (w1, w2) = hosts()
        class Content(c: android.content.Context) : android.widget.FrameLayout(c) {
            var armed = false
            var moved = 0
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                if (changed && armed) { armed = false; moved++; button(w2, "C1").requestFocus() }
            }
        }
        val content = Content(w1.context)
        val row = android.widget.LinearLayout(w1.context)
        for (t in 1..3) row.addView(Button(w1.context).apply { text = "R" + t; isFocusable = true; id = 4000 + t })
        content.addView(row)
        compose.runOnUiThread {
            w1.addView(content)
            w2.addView(Button(w2.context).apply { text = "C1"; isFocusable = true; id = 5001 })
        }
        compose.waitForIdle()
        removeViaTalkBackAction("AppA")
        compose.runOnUiThread { windowTouchMode(compose.activity.window.decorView, false); w1.findViewById<View>(4002).requestFocus() }
        compose.waitForIdle()
        assertEquals("R2", (w1.findFocus() as? Button)?.text?.toString())
        content.armed = true
        val trace = mutableListOf<String>()
        FocusTrace.clock = { 13L }
        FocusTrace.sink = { trace += it }
        compose.mainClock.autoAdvance = false
        try { repeat(11_000 / 16 + 60 + 120) { frame() } } finally { FocusTrace.sink = null; FocusTrace.clock = { android.os.SystemClock.uptimeMillis() } }
        compose.mainClock.autoAdvance = true
        assertEquals("C1 took focus during W1's layout", 1, content.moved)
        assertTrue("the resize park happened: " + trace, trace.any { it.contains("park resize on") })
        assertTrue("the hand-back was not deferred: " + trace, trace.none { it.contains("deferred") })
        assertEquals("focus stays where it was moved meanwhile (" + trace + ")", "C1", viewFocus())
    }
}
