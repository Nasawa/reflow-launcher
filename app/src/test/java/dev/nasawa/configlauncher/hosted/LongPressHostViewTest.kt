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

    private fun key(v: android.view.View, action: Int, repeat: Int, t: Long, code: Int = android.view.KeyEvent.KEYCODE_ENTER, flags: Int = 0) =
        v.dispatchKeyEvent(android.view.KeyEvent(0L, t, action, code, repeat, 0, 0, 0, flags))

    /** A widget whose own view records the key events it is given (a clickable clock root, say). */
    private fun hostWithChild(onLong: (() -> Unit)?, got: MutableList<String>): LongPressHostView {
        val v = LongPressHostView(ctx).apply { onLongPress = onLong }
        v.addView(object : android.view.View(ctx) {
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean { got += "${event.action}/${event.repeatCount}"; return true }
        }.apply { isFocusable = true; isFocusableInTouchMode = true }, android.view.ViewGroup.LayoutParams(10, 10))
        val exactly = android.view.View.MeasureSpec.makeMeasureSpec(10, android.view.View.MeasureSpec.EXACTLY)
        v.measure(exactly, exactly); v.layout(0, 0, 10, 10)   // key events reach the focused child only through a laid-out parent
        v.getChildAt(0).requestFocus()
        assertTrue("the child has focus", v.getChildAt(0).hasFocus())
        return v
    }

    @Test fun aHeldEnterOpensTheSheetOnceOnTheFirstRepeatAndTheWidgetNeverSeesIt() {
        // #190: the widget's own click or long-click never runs for a held Enter; the key up is swallowed.
        var n = 0
        val got = mutableListOf<String>()
        lateinit var v: LongPressHostView
        v = hostWithChild({ n++; assertTrue("keyboard open", v.assistedLong) }, got)
        assertTrue(key(v, android.view.KeyEvent.ACTION_DOWN, 0, 0L))
        assertEquals("nothing opens on the first down", 0, n)
        assertTrue(key(v, android.view.KeyEvent.ACTION_DOWN, 1, 500L))
        assertEquals(1, n)
        assertTrue(key(v, android.view.KeyEvent.ACTION_DOWN, 2, 550L))
        assertTrue(key(v, android.view.KeyEvent.ACTION_UP, 0, 900L))
        assertEquals("one sheet for one hold", 1, n)
        assertEquals("the widget saw none of it", emptyList<String>(), got)
    }

    @Test fun aShortEnterIsReplayedToTheWidgetOnReleaseAndOpensNothing() {
        var n = 0
        val got = mutableListOf<String>()
        val v = hostWithChild({ n++ }, got)
        key(v, android.view.KeyEvent.ACTION_DOWN, 0, 0L)
        assertEquals("held back until the release", emptyList<String>(), got)
        key(v, android.view.KeyEvent.ACTION_UP, 0, 80L)
        assertEquals(listOf("${android.view.KeyEvent.ACTION_DOWN}/0", "${android.view.KeyEvent.ACTION_UP}/0"), got)
        assertEquals(0, n)
    }

    @Test fun aKeyDownWithTheLongPressFlagOpensTheSheetForKeyboardsThatDoNotRepeat() {
        for (code in listOf(android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER, android.view.KeyEvent.KEYCODE_DPAD_CENTER)) {
            var n = 0
            val got = mutableListOf<String>()
            val v = hostWithChild({ n++ }, got)
            key(v, android.view.KeyEvent.ACTION_DOWN, 0, 0L, code)
            key(v, android.view.KeyEvent.ACTION_DOWN, 0, 500L, code, android.view.KeyEvent.FLAG_LONG_PRESS)
            key(v, android.view.KeyEvent.ACTION_UP, 0, 600L, code)
            assertEquals("code $code", 1, n)
            assertEquals(emptyList<String>(), got)
        }
    }

    @Test fun aBareRepeatWithNoDownBeforeItDoesNotOpenTheSheet() {
        // Focus arrived mid-hold: the repeats and the up belong to no press here.
        var n = 0
        val v = hostWithChild({ n++ }, mutableListOf())
        key(v, android.view.KeyEvent.ACTION_DOWN, 3, 500L)
        key(v, android.view.KeyEvent.ACTION_UP, 0, 600L)
        assertEquals(0, n)
    }

    @Test fun withNoLongPressHandlerEnterGoesStraightToTheWidget() {
        val got = mutableListOf<String>()
        val v = hostWithChild(null, got)
        key(v, android.view.KeyEvent.ACTION_DOWN, 0, 0L)
        key(v, android.view.KeyEvent.ACTION_UP, 0, 40L)
        assertEquals(listOf("${android.view.KeyEvent.ACTION_DOWN}/0", "${android.view.KeyEvent.ACTION_UP}/0"), got)
    }
}
