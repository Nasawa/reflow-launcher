package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.ConfigLauncherApp
import dev.nasawa.configlauncher.MainActivity
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.hosted.LongPressHostView
import dev.nasawa.configlauncher.hosted.WidgetBindings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #489: the Undo of a hosted widget's removal must work for as long as the snackbar is up. The window used to have a 10 s timer
 * of its own that kept running while the snackbar's own timeout was paused by focus on Undo or ✕ (and ended a few ticks before
 * it otherwise), so a late Undo found the widget's id already deleted and restored a `Tap to set up` placeholder.
 * Now the window is the snackbar's lifetime: its (pausable) timeout, ✕, a newer snackbar, or home going away end it, once.
 * Every clock here is the test's (`mainClock`).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class HomeHostedUndoWindow489Test {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val seed = HomeScreenSeed.rule(
        pageItems = listOf(HomeScreenSeed.app("a-a", "AppA", 0, 0, HomeScreenSeed.ABSENT)),
        hostedProvider = true, boundWidget = "w-gal" to 7, moreBound = listOf("w-two" to 8),
        extraElements = listOf(HomeScreenSeed.widget("w-gal", 0, 1, 2, 1), HomeScreenSeed.widget("w-two", 0, 2, 2, 1)),
    )
    @get:Rule val chain: RuleChain = RuleChain.outerRule(seed).around(compose)

    private val app get() = compose.activity.application as ConfigLauncherApp
    private val bindings get() = app.store.engine.bindings!!
    private val ended = mutableListOf<String>()
    private val undoLabel get() = compose.activity.getString(R.string.merge_undo)

    @After fun clearHook() { elementWindowReleaseSeen = null }

    private fun frames(n: Int) { repeat(n) { compose.mainClock.advanceTimeByFrame(); shadowOf(android.os.Looper.getMainLooper()).idle() } }
    private fun advance(ms: Long) { compose.mainClock.advanceTimeBy(ms); shadowOf(android.os.Looper.getMainLooper()).idle(); frames(2) }

    /** Frames until [until] holds; the Remove, Undo and release run on the store's threads, so this waits for them (never for time). */
    private fun step(what: String, until: () -> Boolean) {
        var n = 0
        while (!until() && n++ < 1500) { frames(1); Thread.sleep(3) }
        assertTrue("never: $what", until())
    }

    private fun hosts(): List<LongPressHostView> {
        fun find(v: View): List<LongPressHostView> =
            if (v is LongPressHostView) listOf(v) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { find(g.getChildAt(it)) } }.orEmpty()
        return find(compose.activity.window.decorView).sortedBy { h -> IntArray(2).also(h::getLocationOnScreen)[1] }
    }

    private fun snackShown() = compose.onAllNodesWithText(undoLabel, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Remove the widget in the [index]-th host view (top to bottom) from its sheet; returns once the Undo snackbar is up and the write landed. */
    private fun removeWidget(index: Int) {
        val before = hosts().size
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false   // the clock only moves when a test moves it (a second removal keeps the first snackbar's)
        compose.runOnUiThread { hosts()[index].performLongClick() }
        val remove = compose.activity.getString(R.string.action_remove_home)
        step("the item sheet is open") { compose.onAllNodesWithText(remove).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(remove).performClick()
        step("widget gone and Undo up") { hosts().size == before - 1 && snackShown() }
        runBlocking { app.store.engine.flush() }
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun focusedLabel(): String = compose.onAllNodes(
        androidx.compose.ui.test.SemanticsMatcher("input-focused") { it.config.getOrNull(SemanticsProperties.Focused) == true }, useUnmergedTree = true,
    ).fetchSemanticsNodes().joinToString("|") { labelOf(it) ?: "?" }

    private fun labelOf(n: SemanticsNode): String? {
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")?.let { return it }
        n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.let { return it }
        for (c in n.children) { val l = labelOf(c); if (l != null) return l }
        return null
    }

    /** Keyboard focus on the snackbar's Undo button, as Tab from the last dock item gets there; this pauses the snackbar's timeout. */
    private fun focusUndo() {
        frames(GONE_WAIT_FRAMES + FOCUS_RESTORE_FRAMES + 8)   // the removal's own focus move is over
        val dock = compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("DockApp, dock") or androidx.compose.ui.test.hasText("DockApp, dock"), useUnmergedTree = true).onFirst()
        compose.runOnIdle { dock.fetchSemanticsNode().config[SemanticsActions.RequestFocus].action!!.invoke() }
        frames(2)
        compose.onRoot().performKeyInput { pressKey(Key.Tab) }
        frames(2)
        assertEquals("Tab from the last dock item reaches Undo", undoLabel, focusedLabel())
    }

    private fun pressUndo() { compose.onAllNodesWithText(undoLabel).onFirst().performClick() }

    private fun assertLiveAgain() {
        step("the widget is live again") { hosts().size == 2 && hosts().any { it.appWidgetId == 7 } }
        // #499: the widget is drawn live from the held binding as soon as the Undo shows it; its write restores the binding after the debounce.
        step("the Undo's write restored the binding") { bindings.binding("w-gal") != null && !bindings.isAside("w-gal") }
        val b = bindings.binding("w-gal")
        assertNotNull("bound, not a setup placeholder", b)
        assertEquals(7, b!!.appWidgetId)
        assertEquals(WidgetBindings.State.BOUND, b.state)
        assertFalse(bindings.isAside("w-gal"))
    }

    @Test fun undoWhileTheTimeoutIsPausedByFocusRestoresTheLiveWidgetHoweverLateItIs() {
        elementWindowReleaseSeen = { ended += it }
        removeWidget(0)
        assertTrue("held aside for the window", bindings.isAside("w-gal"))
        focusUndo()
        // Far past the 10 s window, as the real 10 s timer used to be: the snackbar waits (focus is on Undo), so does the binding.
        advance(UndoSnack.DURATION_MS + 50_000L)
        assertTrue("the snackbar is still up", snackShown())
        assertTrue("the widget's id is still held", bindings.isAside("w-gal"))
        assertEquals("nothing released the binding", emptyList<String>(), ended)
        pressUndo()
        assertLiveAgain()
        advance(UndoSnack.DURATION_MS * 3)
        assertEquals("a restored widget is never released", emptyList<String>(), ended)
        assertNotNull(bindings.binding("w-gal"))
    }

    /** #499 (device row 159): the restored widget's tile is never "Tap to set up", not for a frame, from the Undo until its write restored the binding. */
    @Test fun undoNeverShowsTheSetupPlaceholderWhileTheRestoredWidgetIsComingBack() {
        val setup = compose.activity.getString(R.string.hosted_tap_to_set_up)
        fun setupShown() = compose.onAllNodes(
            androidx.compose.ui.test.SemanticsMatcher("setup placeholder") { labelOf(it)?.contains(setup) == true }, useUnmergedTree = true,
        ).fetchSemanticsNodes().isNotEmpty()
        removeWidget(0)
        advance(2_000)
        assertFalse(setupShown())
        pressUndo()
        var n = 0
        while ((bindings.binding("w-gal") == null || bindings.isAside("w-gal")) && n++ < 1500) {
            frames(1)
            assertFalse("frame $n: the restored widget is a loading tile, not the setup placeholder", setupShown())
            Thread.sleep(3)
        }
        assertNotNull("the Undo's write restored the binding", bindings.binding("w-gal"))
        frames(3)
        assertFalse(setupShown())
        assertLiveAgain()
    }

    /**
     * #502 review (Grace): remove w-gal -> the agent re-adds the same id (handover binds it again) -> remove it again while the first
     * snackbar is up (which ends the first window) -> Undo on the second snackbar. The second Undo must restore a bound, live widget.
     */
    @Test fun aSecondRemovalAfterAnAgentReAddKeepsItsHeldIdWhenTheFirstWindowEnds() {
        elementWindowReleaseSeen = { ended += it }
        val source = java.io.File(app.filesDir, "config/source/launcher.json")
        compose.waitForIdle()
        val before = app.store.shownConfig()
        removeWidget(0)
        assertTrue(bindings.isAside("w-gal"))
        // The agent re-adds w-gal with the same provider.
        source.writeText(dev.nasawa.configlauncher.config.ConfigCodec.encode(before))
        runBlocking { app.store.engine.poll(force = true) }
        shadowOf(android.os.Looper.getMainLooper()).idle()
        step("the re-added widget is bound again") { bindings.binding("w-gal")?.appWidgetId == 7 && hosts().size == 2 }
        assertTrue("the first snackbar is still up", snackShown())
        // Remove it again: the new snackbar replaces the first one, whose window ends now.
        val idx = hosts().indexOfFirst { it.appWidgetId == 7 }
        removeWidget(idx)
        step("the first window ended") { ended.isNotEmpty() }
        runBlocking { app.store.engine.flush() }
        assertTrue("the second removal still holds the id", bindings.isAside("w-gal"))
        pressUndo()
        step("the second Undo's write restored the binding") { bindings.binding("w-gal") != null }
        assertEquals(7, bindings.binding("w-gal")!!.appWidgetId)
        assertEquals(WidgetBindings.State.BOUND, bindings.binding("w-gal")!!.state)
        step("the widget is live again") { hosts().any { it.appWidgetId == 7 } }
    }

    @Test fun undoAtSixAndNineSecondsWithoutAnyPauseRestoresTheLiveWidget() {
        elementWindowReleaseSeen = { ended += it }
        removeWidget(0)
        advance(6_000)
        assertTrue(snackShown()); assertTrue(bindings.isAside("w-gal")); assertEquals(emptyList<String>(), ended)
        advance(3_000)
        assertTrue("9 s in: still inside the window", snackShown())
        assertTrue(bindings.isAside("w-gal")); assertEquals(emptyList<String>(), ended)
        pressUndo()
        assertLiveAgain()
        assertEquals(emptyList<String>(), ended)
    }

    @Test fun theBindingIsReleasedOnceTheSnackbarTimesOut() {
        elementWindowReleaseSeen = { ended += it }
        removeWidget(0)
        advance(UndoSnack.DURATION_MS - 1_000L)
        assertEquals("not before the window is over", emptyList<String>(), ended)
        advance(2_000L)
        assertFalse("the snackbar timed out", snackShown())
        assertEquals(listOf("w-gal"), ended)
        step("the id is freed") { !bindings.isAside("w-gal") }
        assertNull("the removed widget has no binding any more", bindings.binding("w-gal"))
        assertNotNull("the other widget keeps its own", bindings.binding("w-two"))
        advance(UndoSnack.DURATION_MS * 2)
        assertEquals("released once", listOf("w-gal"), ended)
    }

    @Test fun theBindingIsReleasedWhenTheSnackbarIsDismissed() {
        elementWindowReleaseSeen = { ended += it }
        removeWidget(0)
        compose.onAllNodesWithText("✕").onFirst().performClick()
        frames(2)
        assertFalse(snackShown())
        assertEquals(listOf("w-gal"), ended)
        step("the id is freed") { !bindings.isAside("w-gal") }
        assertNull(bindings.binding("w-gal"))
    }

    @Test fun aSecondRemovalReleasesTheFirstAndHoldsTheSecond() {
        elementWindowReleaseSeen = { ended += it }
        removeWidget(0)
        assertEquals(emptyList<String>(), ended)
        removeWidget(0)   // the other widget is the first one on screen now
        assertEquals("the older snackbar is gone: its window is over", listOf("w-gal"), ended)
        step("the first id is freed") { !bindings.isAside("w-gal") }
        assertNull(bindings.binding("w-gal"))
        assertTrue("the newer one is still held for its Undo", bindings.isAside("w-two"))
        pressUndo()
        step("the second widget is live again") { hosts().size == 1 && hosts()[0].appWidgetId == 8 }
        step("the Undo's write restored the binding") { bindings.binding("w-two") != null }
        assertEquals(WidgetBindings.State.BOUND, bindings.binding("w-two")?.state)
        assertEquals(listOf("w-gal"), ended)
    }

    @Test fun homeLeavingEndsTheWindowAndFreesTheBinding() {
        elementWindowReleaseSeen = { ended += it }
        removeWidget(0)
        compose.mainClock.autoAdvance = true
        compose.activityRule.scenario.recreate()
        assertEquals("the snackbar went with the activity", listOf("w-gal"), ended)
        step("the id is freed") { !bindings.isAside("w-gal") }
        assertNull(bindings.binding("w-gal"))
    }
}
