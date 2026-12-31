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
    // Recheck 23 group 1: a release delivered to a sheet window is recorded, so it is not taken for a key still held.
    onPreviewKeyEvent { e -> KeysDown.record(e.nativeKeyEvent); guard.consume(e) }
}
