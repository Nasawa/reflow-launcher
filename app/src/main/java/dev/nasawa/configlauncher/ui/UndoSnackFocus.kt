package dev.nasawa.configlauncher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged

/**
 * #448: an Undo snackbar's place in the home Tab order and its timeout.
 *
 * While the snackbar is composed, [HomeTab.snackShown] puts its Undo and ✕ after the last dock item and before the
 * wrap to the first top-bar button. The timeout ([durationMs]) counts only frames in which neither button has focus,
 * so it pauses while focus is inside the snackbar. It runs on the composition's frame clock (the test clock in tests).
 *
 * When the snackbar leaves: if Undo was pressed, the restore-focus rule of the Undo applies; otherwise, if focus was
 * on the snackbar, focus goes to the stop that followed it (the first top-bar button, `Apps`).
 */
@Composable
internal fun UndoSnackTimeout(tab: HomeTab?, key: Any, durationMs: Long, onTimeout: () -> Unit): UndoSnackFocus {
    val focus = remember(key) { UndoSnackFocus() }
    var inside by focus.inside
    SideEffect { focus.tab = tab }
    val paused = rememberUpdatedState(inside)
    val timeout = rememberUpdatedState(onTimeout)
    if (tab != null) {
        SideEffect { tab.snackShown = true }
        DisposableEffect(tab, key) {
            onDispose {
                tab.snackShown = false
                val held = inside
                val undone = tab.snackUndone
                tab.snackUndone = false
                if (held && !undone) tab.snackHeldFocus = true
            }
        }
        // Focus that was on the snackbar moves on to the stop after it, once the snackbar has left the Tab order.
        LaunchedEffect(tab.snackShown) {
            if (!tab.snackShown && tab.snackHeldFocus) {
                tab.snackHeldFocus = false
                withFrameNanos { }
                runCatching { tab.top.requestFocus() }
            }
        }
    }
    // Counted with `delay`, as the old `delay(durationMs)` timer was: a frame loop would keep requesting frames, and a
    // test's `waitForIdle` (auto-advance) would run it straight to the timeout. Same coroutine clock, so the test clock
    // still drives it.
    LaunchedEffect(key) {
        var left = durationMs
        while (left > 0) {
            kotlinx.coroutines.delay(TICK_MS)
            if (!paused.value) left -= TICK_MS
        }
        timeout.value()
    }
    return focus
}

/** Focus state of one Undo snackbar (#448). */
internal class UndoSnackFocus {
    internal val inside = mutableStateOf(false)
    internal var tab: HomeTab? = null

    /** Goes on the Undo and ✕ buttons: the timeout pauses while either has focus. */
    fun button(tab: HomeTab?, undo: Boolean): Modifier = Modifier
        .then(tab?.let { if (undo) it.snackUndoStop() else it.snackDismissStop() } ?: Modifier)
        .onFocusChanged { inside.value = it.isFocused }
}

/** Granularity of the pausable snackbar timeout (#448). */
private const val TICK_MS = 50L
