package dev.nasawa.configlauncher.ui

import dev.nasawa.configlauncher.BuildConfig

/**
 * #511 recheck 19: a debug-only trace of keyboard focus on the home screen, logcat tag `ReflowFocus`: each focus change (old,
 * new, and the input that came since the last one: key, touch or none), each restore scheduled, run or skipped (with the
 * reason), parks, and relayout and rebuild events, each with a timestamp from [clock].
 *
 * Built in only when [BuildConfig.FOCUS_TRACE] is true (debug and r8debug). In release it is a compile-time false, so every
 * [log] call site is an `if (false)` and R8 drops it with its strings; scripts/check_focus_trace.py checks the release APK
 * has no `ReflowFocus` string and the r8debug APK does.
 */
internal object FocusTrace {
    /** The clock for timestamps (ms). Injected: tests set their own and never read the real clock. */
    @JvmField var clock: () -> Long = { android.os.SystemClock.uptimeMillis() }
    /** For tests: each trace line also goes here. */
    @JvmField var sink: ((String) -> Unit)? = null

    inline fun log(what: () -> String) { if (BuildConfig.FOCUS_TRACE) emit(what()) }

    fun emit(line: String) {
        val l = "t=" + clock() + " " + line
        android.util.Log.d("ReflowFocus", l)
        sink?.invoke(l)
    }

    /** A short, readable name for a view: its text (a widget's control) or its class, and its id. */
    fun name(v: android.view.View?): String {
        if (v == null) return "null"
        val text = (v as? android.widget.TextView)?.text?.toString()?.take(24)
        return (if (text != null) "'" + text + "'" else v.javaClass.simpleName) + "#" + Integer.toHexString(v.id)
    }
}
