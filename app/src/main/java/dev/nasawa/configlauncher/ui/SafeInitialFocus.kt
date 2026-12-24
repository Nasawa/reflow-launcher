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
 *
 * Recheck 21 slice 2: on a device the first key-down after touch takes the window out of touch mode before that key's
 * up arrives. If the wrapper left composition in between, the button would get an up it never saw a down for, and the
 * first press would only show focus. So the wrapper stays composed while an activation key it saw pressed is still
 * held ([SafeInitialFocusState.pressed]); its up then fires the action once, and the wrapper leaves after that.
 */
@Composable
internal fun Modifier.safeInitialFocus(state: SafeInitialFocusState, onActivate: () -> Unit): Modifier {
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    return this
        .focusRequester(state.requester)
        .onFocusChanged { state.landed = it.isFocused || it.hasFocus }
        .then(
            if (!touch && state.pressed == null) Modifier else Modifier
                .onFocusChanged {
                    state.wrapperFocused = it.isFocused || it.hasFocus
                    // Grace #550 N3: the wrapper itself lost focus (Tab while an activation key is held moves it on to the
                    // button): forget the press, so the wrapper leaves and the button keeps focus instead of nothing having it.
                    if (!it.isFocused) state.pressed = null
                }
                .onKeyEvent { e ->
                    val activate = e.key == Key.Enter || e.key == Key.NumPadEnter || e.key == Key.DirectionCenter || e.key == Key.Spacebar
                    if (activate && (state.wrapperFocused || state.pressed == e.key)) {
                        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) state.pressed = e.key
                        if (e.type == KeyEventType.KeyUp && state.pressed == e.key) {
                            state.pressed = null
                            onActivate()
                        }
                        true
                    } else false
                }
                // canFocus = false once the press is over: the wrapper then drops focus, and the effect asks again, so
                // focus lands on the button itself.
                .focusable(enabled = touch || state.pressed != null)
        )
}

/** Test hook (G9): called once per initial-focus `requestFocus()` call, when a test sets it. */
internal var safeInitialFocusRequested: (() -> Unit)? = null

class SafeInitialFocusState {
    val requester = FocusRequester()
    var wrapperFocused by mutableStateOf(false)
    /** The activation key pressed while the wrapper held focus and not released yet (observed, so the wrapper stays composed). */
    var pressed: Key? by mutableStateOf(null)
    /** True once the safe button (or its wrapper) has taken focus. */
    var landed by mutableStateOf(false)
}

@Composable
fun rememberSafeInitialFocus(): SafeInitialFocusState = remember { SafeInitialFocusState() }

/**
 * Asks for focus on the safe button a frame at a time until it lands (the dialog window's content joins the tree a
 * frame or two late), and again when the input mode leaves touch, which removes the wrapper. It stops as soon as a
 * request succeeds, so it never pulls focus back after the user has moved it on.
 */
@Composable
internal fun SafeInitialFocusEffect(state: SafeInitialFocusState) {
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    // Also re-run once a press held across leaving touch mode is released: the wrapper then leaves composition.
    val held = state.pressed != null
    LaunchedEffect(touch, held) {
        if (held) return@LaunchedEffect
        // Leaving touch mode removes the wrapper, which may drop focus: ask again even if focus had landed before.
        state.landed = false
        repeat(60) {
            withFrameNanos { }
            safeInitialFocusRequested?.invoke()
            // G9 (Grace #549): `landed` can be missed, because focus often lands before this effect starts and the effect
            // then resets `landed`, and no focus change follows. A request that succeeds means focus is on the safe button.
            val ok = runCatching { state.requester.requestFocus() }.getOrDefault(false)
            if (ok || state.landed) return@LaunchedEffect
        }
    }
}
