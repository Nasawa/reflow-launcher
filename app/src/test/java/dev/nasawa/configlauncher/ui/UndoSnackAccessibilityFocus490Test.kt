package dev.nasawa.configlauncher.ui

import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.model.Edit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * #490 (b): the Undo snackbar's timeout pauses while TalkBack's accessibility focus is on its message, Undo or ✕ (it already did for
 * keyboard focus on Undo or ✕), for both the icon snackbar ([UndoSnackbar]) and the card snackbar ([ElementUndoSnackbar]). It resumes
 * when that focus leaves, with the time it had left (no restart, no lost time). Accessibility focus on anything else does not pause it.
 * Robolectric, the test's clock only (frames advanced by hand), no real clock.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-port-xhdpi")
class UndoSnackAccessibilityFocus490Test {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private var dismissed = 0
    private val message = "Removed \"Clock\" from home."

    private fun talkBack(on: Boolean) {
        val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(on)
        shadowOf(am).setTouchExplorationEnabled(on)
    }

    private fun show(element: Boolean, talkBack: Boolean = true) {
        talkBack(talkBack)
        dismissed = 0
        rule.mainClock.autoAdvance = false
        val elementSnack = ElementSnack(ElementUndo.Removed("w-a", kotlinx.serialization.json.JsonObject(emptyMap()), 0), "Clock", message)
        val iconSnack = UndoSnack(message, Edit.Unhide("com.example"), "Clock")
        rule.setContent { MaterialTheme { Column {
            Text("Outside the snackbar")
            if (element) ElementUndoSnackbar(elementSnack, 10_000, onUndo = {}, onDismiss = { dismissed++ })
            else UndoSnackbar(iconSnack, onUndo = {}, onDismiss = { dismissed++ })
        } } }
        rule.mainClock.advanceTimeByFrame()
    }

    private fun node(text: String): SemanticsNode = rule.onNodeWithText(text).fetchSemanticsNode()
    private fun act(n: SemanticsNode, action: Int) = rule.runOnUiThread { assertTrue((n.root as View).accessibilityNodeProvider!!.performAction(n.id, action, null)) }
    private fun focus(text: String) = act(node(text), AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
    private fun clear(text: String) = act(node(text), AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
    private fun advance(ms: Long) = rule.mainClock.advanceTimeBy(ms, ignoreFrameDuration = true)

    /** 4 s on the clock, accessibility focus on [text] for 30 s (nothing happens), then 5.8 s (still up), then 0.4 s: the 10 s are up. */
    private fun pausesWhileFocusedThenResumesWithTheTimeLeft(element: Boolean, text: String) {
        show(element)
        advance(4_000)
        assertEquals("up after 4 s", 0, dismissed)
        focus(text)
        advance(30_000)
        assertEquals("paused for 30 s while accessibility focus is on '$text'", 0, dismissed)
        clear(text)
        advance(5_800)
        assertEquals("resumed with 6 s left, not restarted: 9.8 s used", 0, dismissed)
        advance(400)
        assertEquals("the 10 s are up (4 s + 5.8 s + 0.4 s unpaused)", 1, dismissed)
    }

    @Test fun iconSnackbarPausesOnTheMessage() = pausesWhileFocusedThenResumesWithTheTimeLeft(false, message)
    @Test fun iconSnackbarPausesOnUndo() = pausesWhileFocusedThenResumesWithTheTimeLeft(false, "Undo")
    @Test fun iconSnackbarPausesOnClose() = pausesWhileFocusedThenResumesWithTheTimeLeft(false, "✕")
    @Test fun cardSnackbarPausesOnTheMessage() = pausesWhileFocusedThenResumesWithTheTimeLeft(true, message)
    @Test fun cardSnackbarPausesOnUndo() = pausesWhileFocusedThenResumesWithTheTimeLeft(true, "Undo")
    @Test fun cardSnackbarPausesOnClose() = pausesWhileFocusedThenResumesWithTheTimeLeft(true, "✕")

    /** Swiping from Undo to ✕ keeps it paused (focus never leaves the snackbar), and swiping out of it resumes the count. */
    private fun staysPausedAcrossTheSnackbarsStopsAndResumesWhenFocusLeaves(element: Boolean) {
        show(element)
        focus(message); advance(12_000)
        focus("Undo"); advance(12_000)
        focus("✕"); advance(12_000)
        assertEquals("paused across message, Undo and ×", 0, dismissed)
        focus("Outside the snackbar")
        advance(9_800)
        assertEquals("counting again with the full 10 s left", 0, dismissed)
        advance(400)
        assertEquals(1, dismissed)
    }

    @Test fun iconSnackbarStaysPausedAcrossItsStops() = staysPausedAcrossTheSnackbarsStopsAndResumesWhenFocusLeaves(false)
    @Test fun cardSnackbarStaysPausedAcrossItsStops() = staysPausedAcrossTheSnackbarsStopsAndResumesWhenFocusLeaves(true)

    /** Accessibility focus outside the snackbar, or no screen reader, does not hold it open. */
    private fun focusOutsideDoesNotPause(element: Boolean) {
        show(element)
        focus("Outside the snackbar")
        advance(10_200)
        assertEquals("focus outside the snackbar does not pause it", 1, dismissed)
    }

    @Test fun iconSnackbarIgnoresFocusOutsideIt() = focusOutsideDoesNotPause(false)
    @Test fun cardSnackbarIgnoresFocusOutsideIt() = focusOutsideDoesNotPause(true)

    private fun unchangedWithoutAScreenReader(element: Boolean) {
        show(element, talkBack = false)
        advance(9_800)
        assertEquals(0, dismissed)
        advance(400)
        assertEquals("10 s", 1, dismissed)
    }

    @Test fun iconSnackbarTimeoutIsUnchangedWithoutAScreenReader() = unchangedWithoutAScreenReader(false)
    @Test fun cardSnackbarTimeoutIsUnchangedWithoutAScreenReader() = unchangedWithoutAScreenReader(true)
}
