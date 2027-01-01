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
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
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
                    if (activate && HeldActivationKeys.beganBefore(state.composedAtUptime, e.nativeKeyEvent)) return@onKeyEvent true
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
    /**
     * Uptime when this prompt was composed. An activation event whose downTime is earlier began before the prompt,
     * so its down, repeats and up are ignored.
     */
    internal val composedAtUptime: Long = android.os.SystemClock.uptimeMillis()
}

@Composable
fun rememberSafeInitialFocus(): SafeInitialFocusState = remember {
    // Recheck 22 slice 5: the state records the uptime at composition, before the prompt has focus.
    SafeInitialFocusState()
}

/**
 * Asks for focus on the safe button a frame at a time until it lands (the dialog window's content joins the tree a
 * frame or two late), and again when the input mode leaves touch, which removes the wrapper. It stops as soon as a
 * request succeeds, so it never pulls focus back after the user has moved it on.
 */
@Composable
internal fun SafeInitialFocusEffect(state: SafeInitialFocusState) {
    GuardPromptHeldKeys(state)
    val inputModes = LocalInputModeManager.current
    // Recheck 23 group 1 (Claw C): a prompt opened by a key must show its focus highlight right away. Its window can
    // start in touch mode, where the safe button's wrapper holds focus without a highlight. When the last input on home
    // was a key, put the prompt's window in keyboard mode so the button itself shows its focus state.
    // Recheck 24 group 3 (C): a touch-mode change when the prompt's window opens could overwrite lastKind, so use the
    // last real key or touch in any window.
    val openedByKey = androidx.compose.runtime.remember { UserInput.lastReal == "key" }
    androidx.compose.runtime.LaunchedEffect(openedByKey) {
        if (openedByKey) runCatching { inputModes.requestInputMode(InputMode.Keyboard) }
    }
    val touch = inputModes.inputMode == InputMode.Touch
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
 * Recheck 22 slice 5: an activation key (Enter, numpad Enter, D-pad centre, Space) whose press began before a prompt
 * was composed.
 *
 * A hold that started before a prompt opened reaches the prompt's window as a fresh down (repeatCount 0) on a device,
 * so filtering repeats is not enough. There is no global held-key set: a hold whose up lands in another window, or
 * across a background trip, used to stay recorded and then swallow the next prompt's first real press (Grace #562 B1).
 *
 * Instead each prompt records SystemClock.uptimeMillis() when it is composed, and ignores an activation event whose
 * KeyEvent.downTime is earlier. Platform behaviour (AOSP):
 * - KeyboardInputMapper sets downTime to the event time on the initial down, and reuses that downTime for repeats
 *   and for the matching up.
 * - AOSP InputDispatcher does not synthesize a new key-down into the window that gains focus. It cancels the key on
 *   the window that lost focus (ACTION_UP with FLAG_CANCELED, original downTime). Later repeats and the up go to the
 *   newly focused window with the original downTime.
 * - KeyEvent.getDownTime() is the time of the key down that started this press, in the uptime time base.
 * So a hold that continues into the prompt keeps a downTime earlier than the prompt's composition, even when that
 * event is delivered as a down with repeatCount 0. A press that starts after the prompt has a downTime at or after
 * composition, so it is not ignored. Nothing is remembered across windows, so a missed up cannot stick.
 */
/**
 * Recheck 23 group 1 (Claw 431): keys that are down right now, by key code, with the downTime of the press.
 * Recorded from every window callback the app wraps (the activity, and each prompt, sheet or drawer window), so a
 * surface that opens while a key is held knows it even before that hold's next event reaches the new window.
 * A canceled up (FLAG_CANCELED, sent to the window that loses focus when another window opens) does not release the
 * key: the hold continues into the new window. The activity clears the record when it stops, so a release that no
 * wrapped window saw cannot stick.
 */
internal object KeysDown {
    /** Grace #569 N1: a hold with no key-down or auto-repeat for this long is treated as released (its up was missed). */
    const val HOLD_TIMEOUT_MS = 600L
    /** Uptime clock (ms). Tests inject their own and never read the real clock. */
    @JvmField var clock: () -> Long = { android.os.SystemClock.uptimeMillis() }
    private class Press(val downTime: Long, var lastDownAt: Long)
    private val down = HashMap<Int, Press>()

    /** Grace #569 N1: modifiers and volume, mute and media keys never count as a pre-held key and never block other keys. */
    fun ignored(keyCode: Int): Boolean = android.view.KeyEvent.isModifierKey(keyCode) || keyCode in setOf(
        android.view.KeyEvent.KEYCODE_CAPS_LOCK, android.view.KeyEvent.KEYCODE_NUM_LOCK, android.view.KeyEvent.KEYCODE_SCROLL_LOCK,
        android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_MUTE,
        android.view.KeyEvent.KEYCODE_MUTE,
        android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        android.view.KeyEvent.KEYCODE_MEDIA_STOP, android.view.KeyEvent.KEYCODE_MEDIA_NEXT, android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        android.view.KeyEvent.KEYCODE_MEDIA_REWIND, android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, android.view.KeyEvent.KEYCODE_MEDIA_RECORD,
        android.view.KeyEvent.KEYCODE_MEDIA_CLOSE, android.view.KeyEvent.KEYCODE_MEDIA_EJECT, android.view.KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK,
    )

    fun record(e: android.view.KeyEvent) {
        when (e.action) {
            // Repeats count too: they show the hold is still going.
            android.view.KeyEvent.ACTION_DOWN -> {
                val p = down[e.keyCode]
                if (e.repeatCount == 0 || p == null) down[e.keyCode] = Press(e.downTime, clock()) else p.lastDownAt = clock()
            }
            // Grace #569 N1: a canceled up releases the key too.
            android.view.KeyEvent.ACTION_UP -> down.remove(e.keyCode)
        }
    }
    fun clear() = down.clear()
    private fun live(p: Press) = clock() - p.lastDownAt <= HOLD_TIMEOUT_MS
    /** Key codes whose press began before [composedAtUptime] and that are still down. */
    fun heldSince(composedAtUptime: Long): Set<Int> =
        down.filter { (k, p) -> !ignored(k) && p.downTime in 1 until composedAtUptime && live(p) }.keys.toSet()
    /** True when [keyCode] is still recorded as down, with a down or repeat within the timeout. */
    fun stillDown(keyCode: Int): Boolean = down[keyCode]?.let { live(it) } == true
}

/**
 * Recheck 23 group 1 (Claw 431): while any key that was already down when this surface opened is still held, the surface
 * ignores every key (Tab, arrows, Enter, ...) until that key is released. The held key's own events are ignored too.
 * A fresh down (repeat 0) of a pre-held key stamped at or after the surface opened means its release was missed, so that
 * hold is over and the press is a new one.
 *
 * Grace #569 N1: modifier, volume and media keys neither count as pre-held nor block. A canceled up releases the hold.
 * A hold whose key is no longer recorded as down, or that had no down or repeat for [KeysDown.HOLD_TIMEOUT_MS], is over,
 * unless this window itself got a repeat of it. Android stops repeating a held key as soon as another key goes down, so
 * then silence says nothing (a second Tab used to reach the risky button while Enter was still held). The release comes
 * to this window too, as long as it keeps focus: until then only the release ends the hold.
 *
 * If another key goes down before the first repeat, nothing tells this window about the hold until its release, the only one
 * without a press here. [unnoticedHoldEnded] then undoes what the keys in between did.
 */
internal class PreHeldKeyGate(private val composedAtUptime: Long, private val unnoticedHoldEnded: () -> Unit = {}) {
    private val held = KeysDown.heldSince(composedAtUptime).toMutableSet()
    /** The held keys this window got a repeat of. */
    private val seen = mutableSetOf<Int>()
    /** Keys that went down in this window. */
    private val own = mutableSetOf<Int>()

    /** From here on a release may go to another window, so the timeout counts again. */
    fun windowFocusLost() = seen.clear()

    /** The last event and its answer: one event can ask twice, before the on-screen keyboard and at the window. */
    private var last: Pair<android.view.KeyEvent, Boolean>? = null

    fun consume(e: android.view.KeyEvent): Boolean {
        last?.let { (event, answer) -> if (event === e) return answer }
        return answer(e).also { last = e to it }
    }

    private fun answer(e: android.view.KeyEvent): Boolean {
        if (KeysDown.ignored(e.keyCode)) return false
        held.retainAll { it in seen || KeysDown.stillDown(it) }
        val pre = e.downTime in 1 until composedAtUptime
        if (pre && e.action == android.view.KeyEvent.ACTION_DOWN) { held += e.keyCode; seen += e.keyCode }
        if (!pre && e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0 && !e.isLongPress) { released(e.keyCode); own += e.keyCode }
        val blocking = held.isNotEmpty()
        if (e.action == android.view.KeyEvent.ACTION_UP) {
            released(e.keyCode)
            if (!own.remove(e.keyCode) && !blocking && HeldActivationKeys.isActivation(e.keyCode)) { unnoticedHoldEnded(); return true }
        }
        return blocking || pre
    }

    private fun released(keyCode: Int) { held -= keyCode; seen -= keyCode }
}

internal object HeldActivationKeys {
    fun isActivation(keyCode: Int): Boolean =
        keyCode == android.view.KeyEvent.KEYCODE_ENTER || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER ||
            keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || keyCode == android.view.KeyEvent.KEYCODE_SPACE

    /** True when [event] is an activation key whose press began before [composedAtUptime]. */
    fun beganBefore(composedAtUptime: Long, event: android.view.KeyEvent): Boolean {
        return isActivation(event.keyCode) && event.downTime in 1 until composedAtUptime
    }
}

/**
 * Wraps a prompt's dialog window callback so the down, repeats and up of a key pressed before the prompt are consumed
 * before any view (including a button that Tab moved focus to) sees them.
 *
 * Kotlin's by delegation does not forward Java default methods, so onProvideKeyboardShortcuts and
 * onPointerCaptureChanged are forwarded explicitly (Grace #562 N2, the #522 class).
 */
internal fun trackHeldActivationKeys(window: android.view.Window, gate: PreHeldKeyGate): () -> Unit {
    val original = window.callback ?: return {}
    val wrapper = object : android.view.Window.Callback by original {
        override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
            val consumed = gate.consume(event)
            KeysDown.record(event)
            if (consumed) return true
            return original.dispatchKeyEvent(event)
        }
        override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) UserInput.pulse("touch")
            return original.dispatchTouchEvent(event)
        }
        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (!hasFocus) gate.windowFocusLost()
            original.onWindowFocusChanged(hasFocus)
        }
        override fun onProvideKeyboardShortcuts(data: MutableList<android.view.KeyboardShortcutGroup>?, menu: android.view.Menu?, deviceId: Int) {
            original.onProvideKeyboardShortcuts(data, menu, deviceId)
        }
        override fun onPointerCaptureChanged(hasCapture: Boolean) {
            original.onPointerCaptureChanged(hasCapture)
        }
    }
    window.callback = wrapper
    return {
        if (window.callback === wrapper) window.callback = original
    }
}

/**
 * Inside a prompt window: consumes the down, repeats and up of keys pressed before the prompt, before they reach a
 * focused button. Only a dialog or sheet window is wrapped. If none is found, nothing is wrapped, so the activity
 * callback is never replaced; the prompt's onPreviewKeyEvent still applies the same rule.
 */
@Composable
internal fun GuardPromptHeldKeys(state: SafeInitialFocusState) = GuardWindowHeldKeys(
    remember(state) { PreHeldKeyGate(state.composedAtUptime) { runCatching { state.requester.requestFocus() } } }, // back to the safe button
)

@Composable
private fun GuardWindowHeldKeys(gate: PreHeldKeyGate) {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view, gate) {
        var parent: Any? = view.parent
        var dialog: android.view.Window? = null
        while (parent != null && dialog == null) {
            if (parent is androidx.compose.ui.window.DialogWindowProvider) dialog = parent.window
            parent = (parent as? android.view.View)?.parent
        }
        val restore = if (dialog != null) trackHeldActivationKeys(dialog, gate) else ({})
        onDispose { restore() }
    }
}

/** Recheck 23 group 1: a preview-key gate for a surface, sharing nothing with the window wrapper but the same rule. */
@androidx.compose.runtime.Composable
internal fun rememberPreHeldKeyGate(state: SafeInitialFocusState): PreHeldKeyGate =
    androidx.compose.runtime.remember(state) { PreHeldKeyGate(state.composedAtUptime) }

/**
 * Recheck 23 group 1: the app drawer ignores every key while a key held before it opened is still down (Tab during a
 * held Enter must not move focus, and the hold must not reach the search field, where Enter launches the first app).
 * Also records keys released in the drawer window.
 *
 * Recheck 24 I: the search field has focus, so the on-screen keyboard gets its keys before the window does. It answered a
 * held Enter with the field's action and typed a held Space into it. The gate therefore asks before the on-screen keyboard.
 */
@androidx.compose.runtime.Composable
internal fun Modifier.guardPreHeldKeys(): Modifier {
    val gate = remember { PreHeldKeyGate(android.os.SystemClock.uptimeMillis()) }
    GuardWindowHeldKeys(gate)
    return this.onPreInterceptKeyBeforeSoftKeyboard { e -> gate.consume(e.nativeKeyEvent).also { KeysDown.record(e.nativeKeyEvent) } }
}
