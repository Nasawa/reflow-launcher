package dev.nasawa.configlauncher.ui

import android.widget.Button
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/** #507: [focusHostItself] focuses the host view itself, never a control inside it, and leaves the host as it found it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class FocusHostItself507Test {
    private fun host(): Pair<FrameLayout, Button> {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val h = FrameLayout(activity)
        val b = Button(activity).apply { text = "inner"; isFocusable = true }
        h.addView(b)
        activity.setContentView(h)
        h.layout(0, 0, 400, 400); b.layout(0, 0, 200, 100)
        return h to b
    }

    @Test fun theHostItselfTakesFocusNotItsInnerControl() {
        val (h, b) = host()
        val was = h.descendantFocusability
        assertTrue(focusHostItself(h))
        assertTrue("the host itself is focused", h.isFocused)
        assertFalse("the inner control is not focused", b.isFocused)
        assertEquals("descendants are unblocked again", was, h.descendantFocusability)
    }

    @Test fun theHostStopsBeingFocusableOnceItLosesFocus() {
        val (h, b) = host()
        assertFalse(h.isFocusable)
        assertTrue(focusHostItself(h))
        assertTrue(h.isFocusable)
        assertTrue(b.requestFocus())
        assertSame(b, h.findFocus())
        assertFalse("put back once the host lost focus", h.isFocusable)
    }

    @Test fun aFailedFocusLeavesTheHostUnfocusable() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val h = FrameLayout(activity).apply { visibility = android.view.View.GONE }
        activity.setContentView(h)
        assertFalse(focusHostItself(h))
        assertFalse(h.isFocusable)
    }

    /** Grace #508 nit: the one-shot listener chains a listener the host already had, and puts it back afterwards. */
    @Test fun anExistingFocusListenerIsChainedAndPutBack() {
        val (h, b) = host()
        val calls = mutableListOf<Boolean>()
        val previous = android.view.View.OnFocusChangeListener { _, has -> calls += has }
        h.onFocusChangeListener = previous
        assertTrue(focusHostItself(h))
        assertTrue("the previous listener saw the host gain focus", calls.contains(true))
        assertTrue(b.requestFocus())
        assertTrue("the previous listener saw the host lose focus", calls.contains(false))
        assertSame("the previous listener is put back", previous, h.onFocusChangeListener)
        assertFalse(h.isFocusable)
    }
}
