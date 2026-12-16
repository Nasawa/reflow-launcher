package dev.nasawa.configlauncher.ui

import android.view.Menu
import android.view.Window
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.nasawa.configlauncher.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * Grace #522 nit 2: the activity's Window.Callback wrapper must pass onProvideKeyboardShortcuts and
 * onPointerCaptureChanged on to the activity's own callback. Kotlin's interface delegation (by) does not forward Java
 * default methods of an interface (checked below), so the wrapper has to override both and forward them itself. The
 * wrapper's delegate is the activity, which a test can't replace: this checks that the installed wrapper declares both
 * overrides, that keyboard shortcuts asked of the installed wrapper come back from the activity, and that overrides written
 * the same way do reach a wrapped callback.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class MainActivityWindowCallback522Test {
    private class Recording(inner: Window.Callback) : Window.Callback by inner {
        val calls = mutableListOf<String>()
        override fun onProvideKeyboardShortcuts(data: MutableList<android.view.KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) {
            calls += "shortcuts " + deviceId
        }
        override fun onPointerCaptureChanged(hasCapture: Boolean) {
            calls += "capture " + hasCapture
        }
    }

    @Test fun theWrapperForwardsKeyboardShortcutsAndPointerCapture() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val wrapper = activity.window.callback
        assertNotSame("the activity installed its wrapper", activity, wrapper)
        val declared = wrapper.javaClass.declaredMethods.map { it.name }.toSet()
        assertTrue("the wrapper overrides onProvideKeyboardShortcuts itself", "onProvideKeyboardShortcuts" in declared)
        assertTrue("the wrapper overrides onPointerCaptureChanged itself", "onPointerCaptureChanged" in declared)

        // Grace #525 nit: forwarding by the installed wrapper itself. The activity's own onProvideKeyboardShortcuts lists the
        // menu's items that have a shortcut; through the wrapper, that list must come back filled in. (The activity's
        // onPointerCaptureChanged does nothing visible, so for that one the call through the wrapper only must not fail.)
        val menu = android.widget.PopupMenu(activity, activity.window.decorView).menu
        menu.add("Find").setAlphabeticShortcut('f')
        val groups = mutableListOf<android.view.KeyboardShortcutGroup>()
        wrapper.onProvideKeyboardShortcuts(groups, menu, -1)
        assertEquals("the activity's shortcuts came back through the wrapper", listOf("Find"), groups.flatMap { g -> g.items.map { it.label.toString() } })
        wrapper.onPointerCaptureChanged(true)

        val recording = Recording(activity)
        val delegatedOnly: Window.Callback = object : Window.Callback by recording {}
        delegatedOnly.onProvideKeyboardShortcuts(null, null, 8)
        delegatedOnly.onPointerCaptureChanged(false)
        assertEquals("delegation alone does not forward Java default methods", emptyList<String>(), recording.calls)

        val explicit: Window.Callback = object : Window.Callback by recording {
            override fun onProvideKeyboardShortcuts(data: MutableList<android.view.KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) {
                recording.onProvideKeyboardShortcuts(data, menu, deviceId)
            }
            override fun onPointerCaptureChanged(hasCapture: Boolean) {
                recording.onPointerCaptureChanged(hasCapture)
            }
        }
        explicit.onProvideKeyboardShortcuts(null, null, 7)
        explicit.onPointerCaptureChanged(true)
        assertEquals(listOf("shortcuts 7", "capture true"), recording.calls)
        controller.close()
    }
}
