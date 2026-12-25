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
                    // A press that began before this prompt had focus: ignore its down (a device delivers the hold to the
                    // new window as a fresh down, repeatCount 0), its repeats, and its up. The up ends that hold, so a
                    // later fresh press of the same key works.
                    if (activate && HeldActivationKeys.ignoreForPrompt(state.heldBeforePrompt, e.nativeKeyEvent)) return@onKeyEvent true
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
    /** Activation key codes whose press began before this prompt was composed. Their repeats and up are ignored. */
    internal var heldBeforePrompt: MutableSet<Int> = mutableSetOf()
}

@Composable
fun rememberSafeInitialFocus(): SafeInitialFocusState = remember {
    // Recheck 22 slice 5: keys already held when this prompt is composed began before it had focus.
    SafeInitialFocusState().also { it.heldBeforePrompt = HeldActivationKeys.snapshot() }
}

/**
 * Asks for focus on the safe button a frame at a time until it lands (the dialog window's content joins the tree a
 * frame or two late), and again when the input mode leaves touch, which removes the wrapper. It stops as soon as a
 * request succeeds, so it never pulls focus back after the user has moved it on.
 */
@Composable
internal fun SafeInitialFocusEffect(state: SafeInitialFocusState) {
    GuardPromptHeldKeys(state)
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

/**
 * Recheck 22 slice 5: activation keys (Enter, numpad Enter, D-pad centre, Space) that are held right now.
 *
 * A hold that started before a prompt opened reaches the prompt's window as a fresh down (repeatCount 0) on a device,
 * so filtering repeats is not enough. The press is recorded where the window receives it: the activity's
 * Window.Callback, and the prompt window's own callback, because a dialog window does not deliver keys to the
 * activity. Each prompt snapshots this set when it is composed and ignores the repeats and the up of those keys.
 */
internal object HeldActivationKeys {
    private val held = mutableSetOf<Int>()

    fun isActivation(keyCode: Int): Boolean =
        keyCode == android.view.KeyEvent.KEYCODE_ENTER || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER ||
            keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || keyCode == android.view.KeyEvent.KEYCODE_SPACE

    fun note(event: android.view.KeyEvent) {
        if (!isActivation(event.keyCode)) return
        when (event.action) {
            android.view.KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) held += event.keyCode
            android.view.KeyEvent.ACTION_UP -> held -= event.keyCode
        }
    }

    fun snapshot(): MutableSet<Int> = held.toMutableSet()

    /**
     * True when [event] belongs to a press that began before the prompt, which the caller must not act on.
     * The up removes the key, so the next press is fresh.
     */
    fun ignoreForPrompt(ignored: MutableSet<Int>, event: android.view.KeyEvent): Boolean {
        if (!isActivation(event.keyCode) || event.keyCode !in ignored) return false
        if (event.action == android.view.KeyEvent.ACTION_UP) ignored -= event.keyCode
        return true
    }
}

/**
 * Wraps [window]'s callback so activation key-downs and key-ups are recorded, and, when [ignored] is given, so the
 * repeats and up of a key held before this prompt are consumed before any view (including a button that Tab moved
 * focus to) sees them.
 */
internal fun trackHeldActivationKeys(window: android.view.Window, ignored: MutableSet<Int>?): () -> Unit {
    val original = window.callback ?: return {}
    val wrapper = object : android.view.Window.Callback by original {
        override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
            HeldActivationKeys.note(event)
            if (ignored != null && HeldActivationKeys.ignoreForPrompt(ignored, event)) return true
            return original.dispatchKeyEvent(event)
        }
    }
    window.callback = wrapper
    return {
        if (window.callback === wrapper) window.callback = original
    }
}

private fun android.content.Context.findActivityWindow(): android.view.Window? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) {
        if (c is android.app.Activity) return c.window
        c = c.baseContext
    }
    return null
}

/** Records activation keys on the activity window, so a hold that starts on home is known before a prompt opens. */
@Composable
internal fun TrackHeldActivationKeys() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        val window = view.context.findActivityWindow()
        val restore = if (window != null) trackHeldActivationKeys(window, null) else ({})
        onDispose { restore() }
    }
}

/**
 * Inside a prompt window: records keys that window receives, and consumes the repeats and up of keys held before the
 * prompt, before they reach a focused button. Dialog and sheet windows have their own callback, so the activity's
 * callback does not see these keys.
 */
@Composable
internal fun GuardPromptHeldKeys(state: SafeInitialFocusState) {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view, state) {
        var parent: Any? = view.parent
        var dialog: android.view.Window? = null
        while (parent != null && dialog == null) {
            if (parent is androidx.compose.ui.window.DialogWindowProvider) dialog = parent.window
            parent = (parent as? android.view.View)?.parent
        }
        val window = dialog ?: view.context.findActivityWindow()
        val restore = if (window != null) trackHeldActivationKeys(window, state.heldBeforePrompt) else ({})
        onDispose { restore() }
    }
}
