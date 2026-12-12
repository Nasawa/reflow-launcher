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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId

/**
 * #448: an Undo snackbar's place in the home Tab order and its timeout.
 *
 * While the snackbar is composed, [HomeTab.snackShown] puts its Undo and ✕ after the last dock item and before the
 * wrap to the first top-bar button. The timeout ([durationMs]) counts only frames in which neither button has focus,
 * so it pauses while focus is inside the snackbar. #490: TalkBack's accessibility focus on the message, Undo or ✕ pauses it too
 * ([accessibilityFocusInSnack]); it resumes on the next tick once that focus has left. It runs on the composition's frame clock (the test clock in tests).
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
    val view = LocalView.current
    if (tab != null) {
        SideEffect { tab.snackShown = true }
        DisposableEffect(tab, key) {
            onDispose {
                tab.snackShown = false
                // inside is already false here when the focused button was removed with the snackbar (its focus-lost
                // event comes first), so focus-was-on-it is remembered in held, which is only cleared once the
                // snackbar has stayed on screen after focus left it (see the frame check below).
                val held = inside || focus.held
                val undone = tab.snackUndone
                tab.snackUndone = false
                if (held && !undone) tab.snackHeldFocus = true
            }
        }
        // Focus left the snackbar and the snackbar is still on screen a frame later: focus really moved away, so a
        // later timeout or dismissal must not move focus. If the snackbar left in that frame, this is cancelled with it
        // and held stays set for onDispose.
        LaunchedEffect(focus.leftWhileShown) {
            if (focus.leftWhileShown) {
                withFrameNanos { }
                if (!inside) focus.held = false
                focus.leftWhileShown = false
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
            // #490: TalkBack's accessibility focus is not input focus (and Compose has no state for it), so it is asked each tick.
            if (!paused.value && !accessibilityFocusInSnack(view)) left -= TICK_MS
        }
        timeout.value()
    }
    return focus
}

/** Focus state of one Undo snackbar (#448). */
internal class UndoSnackFocus {
    internal val inside = mutableStateOf(false)
    /** Focus is on the snackbar, or left it and the snackbar has not yet stayed on screen for a frame. */
    internal var held = false
    /** Set when focus left the snackbar while it was composed; cleared when focus comes back. */
    internal var leftWhileShown by mutableStateOf(false)
    internal var tab: HomeTab? = null

    /** Goes on the Undo and ✕ buttons: the timeout pauses while either has focus. */
    fun button(tab: HomeTab?, undo: Boolean): Modifier = Modifier
        .testTag(UNDO_SNACK_TAG)
        .then(tab?.let { if (undo) it.snackUndoStop() else it.snackDismissStop() } ?: Modifier)
        .onFocusChanged {
            inside.value = it.isFocused
            if (it.isFocused) { held = true; leftWhileShown = false } else if (held) leftWhileShown = true
        }
}

/**
 * #490: the tag of the three nodes of an Undo snackbar that TalkBack can put accessibility focus on (the message, Undo and ✕).
 * With [undoSnackContainer] on the snackbar it is also the node's resource id, which is how [accessibilityFocusInSnack] recognises them.
 */
internal const val UNDO_SNACK_TAG = "undoSnack"

/** On the snackbar's container: its descendants' [UNDO_SNACK_TAG] is reported to accessibility as their view id resource name. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.undoSnackContainer(): Modifier = semantics { testTagsAsResourceId = true }

/**
 * #490: true when TalkBack (or another screen reader) has accessibility focus on the message, Undo or ✕ of an Undo snackbar.
 * Compose has no state for accessibility focus, so it is read from the accessibility node provider (what TalkBack drives).
 */
internal fun accessibilityFocusInSnack(view: android.view.View): Boolean {
    val am = view.context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
    if (am == null || !am.isEnabled) return false
    val focused = view.accessibilityNodeProvider?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
    return focused?.viewIdResourceName == UNDO_SNACK_TAG
}

/** Granularity of the pausable snackbar timeout (#448). */
private const val TICK_MS = 50L

/**
 * Test hook (#448): called with the requester that focus was sent to when the Undo snackbar left with focus on it,
 * marked `(not focused)` when its requestFocus did not succeed.
 * Robolectric own focus search also lands on Apps after the focused button is removed, so the focus assertion alone
 * cannot tell whether this step ran or where it went (Grace surviving mutants S8, S12, S14).
 */
internal var snackLeaveTargetSeen: ((String) -> Unit)? = null

/** #448: sends focus to [target] (Apps) when the Undo snackbar left with focus on it. */
internal fun HomeTab.snackLeaveTo(target: androidx.compose.ui.focus.FocusRequester) {
    val name = if (target === top) "top" else if (target === snackUndo) "undo" else "other"
    val ok = runCatching { target.requestFocus() }.getOrDefault(false)
    // Reported with the request's result, so a dropped or failing request is caught too (Grace, S14).
    snackLeaveTargetSeen?.invoke(if (ok) name else "$name (not focused)")
}
