package dev.nasawa.configlauncher.ui

/**
 * #460: who opened a long-press sheet. A held Enter (or a widget view's non-touch long-click: TalkBack, Switch Access) runs
 * its long-press callback inside [fromKeyboard]; the sheet's opener reads [keyboard] during that same call and decides
 * whether the sheet needs the no-pointer actions (`Move to…`, and `Resize` opening the stepper sheet). It is set and
 * cleared on the main thread around one synchronous callback, so it can't outlive the press.
 */
internal object LongSource {
    var keyboard = false
        private set

    fun fromKeyboard(f: () -> Unit) {
        val was = keyboard
        keyboard = true
        try { f() } finally { keyboard = was }
    }
}
