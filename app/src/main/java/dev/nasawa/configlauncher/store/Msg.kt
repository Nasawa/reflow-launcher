package dev.nasawa.configlauncher.store

import android.content.Context
import androidx.annotation.StringRes

/**
 * A user-facing message as a string resource plus format args (docs/ux.md §10: no English in Kotlin).
 * The engine stays resource-free at runtime; the UI resolves it. Numbers follow the language of the resource that was
 * used (#431), so an English fallback keeps Latin digits under an Arabic device locale.
 */
data class Msg(@StringRes val id: Int, val args: List<Any> = emptyList()) {
    constructor(@StringRes id: Int, vararg args: Any) : this(id, args.toList())
    fun resolve(context: Context): String =
        if (args.isEmpty()) context.getString(id) else dev.nasawa.configlauncher.ui.ResourceLocale.string(context, id, *args.toTypedArray())

    /** #456: [resolve] as one LTR run when it is the English fallback in an RTL layout (a trailing period would jump to the start). */
    fun resolveBidi(context: Context, rtl: Boolean): String =
        dev.nasawa.configlauncher.ui.ResourceLocale.stringBidi(context, id, rtl, *args.toTypedArray())
}

/** A reason from an exception for a message argument (never null/blank). */
internal fun Throwable.reason(): String = message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName

/** Thrown by the writer when the canonical output would exceed the cap (§17 Q16). */
class TooLargeException(val limitMb: Int) : java.io.IOException("launcher.json would be over $limitMb MB")
