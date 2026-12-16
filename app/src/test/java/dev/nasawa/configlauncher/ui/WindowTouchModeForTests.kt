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
