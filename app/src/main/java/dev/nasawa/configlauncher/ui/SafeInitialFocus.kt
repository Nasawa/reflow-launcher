package dev.nasawa.configlauncher.ui

import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager

/**
 * Recheck 21 slice 1: initial focus on the safe button of a TOFU prompt (`Don't trust`, `Cancel`), also when the
 * window opens in touch mode.
 *
 * A Material button's focus target is `Focusability.SystemDefined`, which Compose refuses to focus while the input
 * mode is touch, so a plain `FocusRequester.requestFocus()` on the button returns false on a phone (Robolectric starts
 * its windows outside touch mode, which is why the JVM tests passed). This modifier goes on the safe button, before
 * the button's own modifiers. While the input mode is touch it adds a `focusable()` target (always focusable) in front
 * of the button; the requester finds that one first, so it takes focus and the button's merged semantics report it.
 * The wrapper draws no indication, so a touch user sees no keyboard-style focus highlight. Because the wrapper, not
 * the button, holds focus, it turns Enter, numpad Enter, D-pad centre and Space into the button's own [onActivate].
 *
 * Once a key press switches the input mode to keyboard, the wrapper leaves composition and focus would be lost, so
 * [SafeInitialFocusEffect] asks again and focus lands on the button itself, which then shows its usual focus state.
 */
@Composable
internal fun Modifier.safeInitialFocus(state: SafeInitialFocusState, onActivate: () -> Unit): Modifier {
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    return this
        .focusRequester(state.requester)
        .onFocusChanged { state.landed = it.isFocused || it.hasFocus }
        .then(
            if (!touch) Modifier else Modifier
                .onFocusChanged { state.wrapperFocused = it.isFocused || it.hasFocus }
                .onKeyEvent { e ->
                    val activate = e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.DirectionCenter || e.key == Key.Spacebar
                    if (state.wrapperFocused && activate) {
                        if (e.type == KeyEventType.KeyUp) onActivate()
                        true
                    } else false
                }
                .focusable()
        )
}

class SafeInitialFocusState {
    val requester = FocusRequester()
    var wrapperFocused by mutableStateOf(false)
    /** True once the safe button (or its wrapper) has taken focus. */
    var landed by mutableStateOf(false)
}

@Composable
fun rememberSafeInitialFocus(): SafeInitialFocusState = remember { SafeInitialFocusState() }

/**
 * Asks for focus on the safe button a frame at a time until it lands (the dialog window's content joins the tree a
 * frame or two late), and again when the input mode leaves touch, which removes the wrapper.
 */
@Composable
internal fun SafeInitialFocusEffect(state: SafeInitialFocusState) {
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    LaunchedEffect(touch) {
        // Leaving touch mode removes the wrapper, which may drop focus: ask again even if focus had landed before.
        state.landed = false
        repeat(60) {
            withFrameNanos { }
            runCatching { state.requester.requestFocus() }
            if (state.landed) return@LaunchedEffect
        }
    }
}
