package dev.nasawa.configlauncher.ui

import androidx.compose.runtime.withFrameNanos

/**
 * #439: where TalkBack focus (and keyboard focus) goes back to when a card's sheet or detail page closes. The window
 * that held it is gone and TalkBack would start again at the top of home, so (as #428/#432 did for a secret row) the
 * stop's semantics id is captured before opening and focus is requested over several frames, so a later
 * window-dismiss reset cannot win.
 *
 * [key] is the card's stop in the page chain (`l:<id>`, `t:<id>`); [neighbours] are the stops around it at the time it
 * opened, nearest first (the next stop, then the ones before it), for when the card is gone ([removed]).
 */
internal class FocusReturn(val key: String, val neighbours: List<String>, val removed: Boolean = false) {
    fun removing() = FocusReturn(key, neighbours, removed = true)
}

internal fun HomeTab.focusReturnFor(key: String) = FocusReturn(key, neighbours(key))

/**
 * Wait (for a removed card) until its node has left the tree, then ask for focus on the card, or on the first of its
 * neighbours that is still attached, or last on the top of the page, for [frames] frames. Accessibility focus is only
 * asked for while an accessibility service is on; input focus (Tab, D-pad) while a keyboard or a service is in use.
 */
internal suspend fun HomeTab.restoreFocus(fr: FocusReturn, accessibility: Boolean, inputFocus: Boolean, frames: Int = FOCUS_RESTORE_FRAMES) {
    if (fr.removed) { var n = 0; while (holder(fr.key).id >= 0 && n++ < GONE_WAIT_FRAMES) withFrameNanos { } }
    repeat(frames) {
        withFrameNanos { }
        val target = (if (fr.removed) fr.neighbours else listOf(fr.key) + fr.neighbours).firstOrNull { holder(it).id >= 0 }
        if (inputFocus) runCatching { (target?.let { entry(it) } ?: top).requestFocus() }
        val h = target?.let { holder(it) }
        val v = h?.view
        if (accessibility && h != null && v != null) requestAccessibilityFocus(v, h.id)
    }
}

internal const val FOCUS_RESTORE_FRAMES = 8
private const val GONE_WAIT_FRAMES = 90
