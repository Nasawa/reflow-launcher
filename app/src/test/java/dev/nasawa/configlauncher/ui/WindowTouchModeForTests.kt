package dev.nasawa.configlauncher.ui

/**
 * Test-only: puts the window in or out of touch mode the way the framework does on a device ([android.view.ViewRootImpl]'s
 * ensureTouchMode, which tells OnTouchModeChangeListeners first and then moves or drops keyboard focus). A finger going down
 * enters touch mode before its touch is delivered; a hardware key leaves it before the key is delivered. Compose test input
 * (performTouchInput, performKeyInput) skips ViewRootImpl, so tests call this where a device would. Must run on the UI thread.
 */
internal fun windowTouchMode(decor: android.view.View, on: Boolean) {
    val root: Any = android.view.View::class.java.getDeclaredMethod("getViewRootImpl").apply { isAccessible = true }.invoke(decor)!!
    root.javaClass.getDeclaredMethod("ensureTouchMode", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(root, on)
}

/**
 * Hands [event] to the window of [decor] the way a device does: through the window's input stages, not straight to a view or
 * to the window callback. On the way, a key that takes the window out of touch mode asks for the window's default focus and
 * is used up if something takes it, and Tab with nothing focused asks for it too. Must run on the UI thread.
 */
internal fun windowKey(decor: android.view.View, event: android.view.KeyEvent) {
    val root: Any = android.view.View::class.java.getDeclaredMethod("getViewRootImpl").apply { isAccessible = true }.invoke(decor)!!
    root.javaClass.getDeclaredMethod("enqueueInputEvent", android.view.InputEvent::class.java, Class.forName("android.view.InputEventReceiver"),
        Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(root, event, null, 0, true)
}

/** One press of [keyCode] through [windowKey]: down, [repeats] key repeats, up. Must run on the UI thread. */
internal fun windowPress(activity: android.app.Activity, keyCode: Int, repeats: Int = 0, meta: Int = 0) {
    val t = android.os.SystemClock.uptimeMillis()
    for (r in 0..repeats) windowKey(activity.window.decorView, android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, keyCode, r, meta))
    windowKey(activity.window.decorView, android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_UP, keyCode, 0, meta))
}

/**
 * For tests that read accessibility focus: gives home keyboard focus first. Robolectric's windows count as invisible, and the
 * layout pass that follows home's first view focus then drops accessibility focus (ViewRootImpl.performTraversals), which a
 * window on a screen does not do.
 */
internal fun focusHomeForA11yTests(activity: android.app.Activity) {
    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync { windowPress(activity, android.view.KeyEvent.KEYCODE_TAB) }
    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
}
