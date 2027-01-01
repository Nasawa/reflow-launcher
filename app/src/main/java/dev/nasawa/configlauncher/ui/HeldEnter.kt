package dev.nasawa.configlauncher.ui

import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent

/**
 * #190: a held Enter on a real keyboard sends a down, key repeats every ~50 ms, then an up. The first repeat opens a
 * long-press sheet, which is a new window, so the rest of that hold (more repeats, then the key up) arrives at the
 * sheet: a repeat starts a press on its focused button and the key up then clicks it, closing the sheet or acting.
 *
 * Enter, numpad Enter and centre key events that did not start with a fresh down in this window (repeat 0, no long-press
 * flag) are consumed here, including the key up. A fresh down passes through, and so does the repeat and key up that
 * follow it, so pressing Enter on a sheet button still works.
 */
internal class HeldEnterGuard {
    private val fresh = mutableSetOf<Int>()

    fun consume(e: KeyEvent): Boolean {
        val n = e.nativeKeyEvent
        if (n.keyCode != android.view.KeyEvent.KEYCODE_ENTER && n.keyCode != android.view.KeyEvent.KEYCODE_DPAD_CENTER &&
            n.keyCode != android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) return false
        return when (n.action) {
            android.view.KeyEvent.ACTION_DOWN -> when {
                n.repeatCount == 0 && !n.isLongPress -> { fresh += n.keyCode; false }
                else -> n.keyCode !in fresh
            }
            android.view.KeyEvent.ACTION_UP -> !fresh.remove(n.keyCode)
            else -> false
        }
    }
}

/** Apply to a long-press sheet's content: see [HeldEnterGuard]. */
internal fun Modifier.ignoreHeldEnter(): Modifier = composed {
    val guard = remember { HeldEnterGuard() }
    RecordWindowTouches()
    // Recheck 23 group 1: a release delivered to a sheet window is recorded, so it is not taken for a key still held.
    onPreviewKeyEvent { e -> KeysDown.record(e.nativeKeyEvent); guard.consume(e) }
}

/**
 * Recheck 24 group 3 (490, 451): a touch in a sheet or dialog window does not reach the activity's window callback, so
 * it was not counted as user input. Record finger-downs in this window as the last real input.
 */
@androidx.compose.runtime.Composable
internal fun RecordWindowTouches() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        var parent: Any? = view.parent
        var dialog: android.view.Window? = null
        while (parent != null && dialog == null) {
            if (parent is androidx.compose.ui.window.DialogWindowProvider) dialog = parent.window
            parent = (parent as? android.view.View)?.parent
        }
        val original = dialog?.callback
        val wrapper = if (dialog != null && original != null) object : android.view.Window.Callback by original {
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) UserInput.pulse("touch")
                return original.dispatchTouchEvent(event)
            }
            override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
                if (event.action == android.view.KeyEvent.ACTION_DOWN) UserInput.pulse("key")
                return original.dispatchKeyEvent(event)
            }
            override fun onProvideKeyboardShortcuts(data: MutableList<android.view.KeyboardShortcutGroup>?, menu: android.view.Menu?, deviceId: Int) {
                original.onProvideKeyboardShortcuts(data, menu, deviceId)
            }
            override fun onPointerCaptureChanged(hasCapture: Boolean) {
                original.onPointerCaptureChanged(hasCapture)
            }
        } else null
        if (wrapper != null) dialog!!.callback = wrapper
        onDispose { if (wrapper != null && dialog!!.callback === wrapper) dialog.callback = original }
    }
}
