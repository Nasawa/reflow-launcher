package dev.nasawa.configlauncher.hosted

import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.time.Duration

/** #300: a long-press on a live widget is ours (sheet), never the widget's click; a move past slop isn't one. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class LongPressHostViewTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun ev(action: Int, x: Float, y: Float) = MotionEvent.obtain(0L, SystemClock.uptimeMillis(), action, x, y, 0)

    @Test fun holdFiresOnceAndInterceptsTheRest() {
        var n = 0
        val v = LongPressHostView(ctx).apply { onLongPress = { n++ } }
        assertFalse(v.onInterceptTouchEvent(ev(MotionEvent.ACTION_DOWN, 10f, 10f)))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(v.timeoutMs + 10))
        assertEquals(1, n)
        // The widget's children get ACTION_CANCEL from here on: its own click can't fire.
        assertTrue(v.onInterceptTouchEvent(ev(MotionEvent.ACTION_MOVE, 11f, 11f)))
        assertTrue(v.onInterceptTouchEvent(ev(MotionEvent.ACTION_UP, 11f, 11f)))
        // The next gesture starts clean.
        assertFalse(v.onInterceptTouchEvent(ev(MotionEvent.ACTION_DOWN, 10f, 10f)))
        v.onInterceptTouchEvent(ev(MotionEvent.ACTION_UP, 10f, 10f))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(v.timeoutMs + 10))
        assertEquals(1, n)
    }

    @Test fun aSwipePastSlopIsNotALongPress() {
        var n = 0
        val v = LongPressHostView(ctx).apply { onLongPress = { n++ } }
        v.onInterceptTouchEvent(ev(MotionEvent.ACTION_DOWN, 10f, 10f))
        assertFalse(v.onInterceptTouchEvent(ev(MotionEvent.ACTION_MOVE, 200f, 12f)))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(v.timeoutMs + 10))
        assertEquals(0, n)
    }

    // #309 review nit 1: a live widget with the §16.5 cue tells TalkBack.
    @Test fun sizeCueIsAppendedForTalkBack() {
        val v = LongPressHostView(ctx).apply { contentDescription = "Search" }
        assertFalse(v.createAccessibilityNodeInfo().contentDescription?.toString().orEmpty().contains("size"))
        v.sizeCue = ", size may be wrong"
        assertEquals("Search, size may be wrong", v.createAccessibilityNodeInfo().contentDescription.toString())
    }

    @Test fun theMenuKeyOpensTheSheetOnceAndIsAssisted() {
        // #460: KEYCODE_MENU opens the same sheet as a held Enter, marked as a keyboard open.
        var n = 0
        val v = LongPressHostView(ctx).apply { onLongPress = { n++; assertTrue("keyboard / a11y open", assistedLong) } }
        val t = SystemClock.uptimeMillis()
        assertTrue(v.dispatchKeyEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MENU, 0)))
        assertEquals(1, n)
        assertTrue(v.dispatchKeyEvent(android.view.KeyEvent(t, t + 40, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MENU, 0)))
        assertEquals("up does not open again", 1, n)
        assertTrue(v.dispatchKeyEvent(android.view.KeyEvent(t, t + 80, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MENU, 1)))
        assertEquals("repeats do not re-open", 1, n)
    }
}
