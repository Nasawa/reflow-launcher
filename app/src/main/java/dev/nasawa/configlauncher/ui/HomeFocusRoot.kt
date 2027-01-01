package dev.nasawa.configlauncher.ui

import android.content.Context
import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout

/**
 * The view around home's Compose content. It decides whether home takes the window's default focus, and it sees every key
 * the window gets.
 *
 * Outside touch mode Android wants something focused at all times. With nothing focused it asks the whole window
 * (`View.restoreDefaultFocus`), and Compose then picks by position: `Apps`, or the first grid item beside a rail. It asks:
 * - when the first key after a touch takes the window out of touch mode. If something takes that focus, the window counts
 *   the press as used up, and home gets only its repeats and its release. So a held Enter pressed `Apps`, and a first Tab
 *   was never seen, so its stop was not remembered for a rotation.
 * - when a new window starts outside touch mode. After a rotation that says nothing about what was used last: Android can
 *   refuse to note that an app entered or left touch mode, and then every new window starts in the same mode.
 * - when the focused view goes away, or a view becomes focusable.
 *
 * So home takes the default focus only once a key was used in this window ([HomeTab.keyboardUsed]). A key that finds
 * nothing focused is then delivered like any other, and [HomeTab.firstKey] is the one place that says where focus goes.
 * Focus that Reflow itself asks for does not come through here.
 */
internal class HomeFocusRoot(context: Context) : FrameLayout(context) {
    /** Set by the home screen while it is shown. Without it (first run) Android's default focus is left alone. */
    var tab: HomeTab? = null

    private fun takesDefaultFocus(): Boolean = tab?.keyboardUsed != false

    override fun onRequestFocusInDescendants(direction: Int, previouslyFocusedRect: Rect?): Boolean =
        takesDefaultFocus() && super.onRequestFocusInDescendants(direction, previouslyFocusedRect)

    override fun focusableViewAvailable(v: View) { if (takesDefaultFocus()) super.focusableViewAvailable(v) }

    /** A key the window got, before any view sees it. True when home used it to show focus. */
    fun onWindowKey(e: KeyEvent): Boolean {
        val t = tab ?: return false
        if (e.action == KeyEvent.ACTION_DOWN) {
            t.keyStarted()
            // Not Back, a volume key or a letter: those don't mean that someone is moving focus with a keyboard.
            if (HomeTab.isFocusMove(e.keyCode) || HeldActivationKeys.isActivation(e.keyCode)) t.noteKeyboardKey()
        }
        return t.firstKey(e, nothingFocused = rootView.findFocus() == null)
    }
}
