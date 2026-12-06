package dev.nasawa.configlauncher.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.util.Locale

/**
 * #431: digits in a formatted string follow the language of the resource that was actually used, not the
 * device locale. An English fallback keeps Latin digits; a real translation is formatted in its own locale.
 * When the English `+%1$d more` is shown in an RTL layout, the whole formatted phrase is wrapped in an LTR
 * isolate (LRI … PDI). [androidx.core.text.BidiFormatter.unicodeWrap] still uses LRE/PDF even with
 * isolate = true, so the marks are applied directly. A translated RTL string sets its own order and is left alone.
 */
internal object ResourceLocale {
    fun string(context: Context, @StringRes id: Int, vararg args: Any): String {
        val res = context.resources
        val resolved = res.getString(id)
        if (args.isEmpty()) return resolved
        return String.format(digitsLocale(resolved, englishResources(context).getString(id), locale(res)), resolved, *args)
    }

    fun quantity(context: Context, @PluralsRes id: Int, count: Int, vararg args: Any): String {
        val res = context.resources
        val resolved = res.getQuantityString(id, count)
        val english = englishResources(context).getQuantityString(id, count)
        val formatArgs = if (args.isEmpty()) arrayOf<Any>(count) else args
        return String.format(digitsLocale(resolved, english, locale(res)), resolved, *formatArgs)
    }

    /** [string] as one LTR run when it is the English fallback in an RTL layout (#446): `.widget needs your OK 1` otherwise. */
    fun stringBidi(context: Context, @StringRes id: Int, rtl: Boolean, vararg args: Any): String {
        val res = context.resources
        return wrapEnglishFallback(string(context, id, *args), res.getString(id), englishResources(context).getString(id), rtl)
    }

    /** [quantity] as one LTR run under the same rule as [stringBidi]. */
    fun quantityBidi(context: Context, @PluralsRes id: Int, count: Int, rtl: Boolean, vararg args: Any): String {
        val res = context.resources
        return wrapEnglishFallback(quantity(context, id, count, *args), res.getQuantityString(id, count), englishResources(context).getQuantityString(id, count), rtl)
    }

    fun wrapEnglishCardMore(context: Context, formatted: String, rtl: Boolean): String {
        val resolved = context.resources.getString(dev.nasawa.configlauncher.R.string.card_more)
        val english = englishResources(context).getString(dev.nasawa.configlauncher.R.string.card_more)
        return wrapEnglishFallback(formatted, resolved, english, rtl)
    }

    /** Isolate only the English fallback in an RTL paragraph; leave a translated string's order alone. */
    fun wrapEnglishFallback(formatted: String, resolvedTemplate: String, englishTemplate: String, rtl: Boolean): String {
        if (!rtl || resolvedTemplate != englishTemplate) return formatted
        // LRI (U+2066) … PDI (U+2069). BidiFormatter.unicodeWrap emits LRE/PDF even when isolate is true.
        return "\u2066$formatted\u2069"
    }

    fun digitsLocale(resolvedTemplate: String, englishTemplate: String, device: Locale): Locale =
        if (resolvedTemplate == englishTemplate) Locale.US else device

    fun englishResources(context: Context): Resources {
        val config = Configuration(context.resources.configuration)
        config.setLocale(Locale.US)
        return context.createConfigurationContext(config).resources
    }

    fun locale(res: Resources): Locale = res.configuration.locales[0] ?: Locale.getDefault()
}

/** [ResourceLocale.string] for the current composition's context (#438): digits follow the resolved resource's locale. */
@androidx.compose.runtime.Composable
internal fun localString(@StringRes id: Int, vararg args: Any): String =
    ResourceLocale.string(androidx.compose.ui.platform.LocalContext.current, id, *args)

/** [ResourceLocale.quantity] for the current composition's context; [count] is the format argument unless [args] are given. */
@androidx.compose.runtime.Composable
internal fun localQuantity(@PluralsRes id: Int, count: Int, vararg args: Any): String =
    ResourceLocale.quantity(androidx.compose.ui.platform.LocalContext.current, id, count, *args)

/**
 * #446: [localString] for a sentence or heading whose first or last character is a digit, a period or a bracket, which an
 * RTL paragraph reorders (`.widget needs your OK 1`). The English fallback is isolated as one LTR run; a translation is left alone.
 */
@androidx.compose.runtime.Composable
internal fun localStringBidi(@StringRes id: Int, vararg args: Any): String =
    ResourceLocale.stringBidi(androidx.compose.ui.platform.LocalContext.current, id,
        androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl, *args)

@androidx.compose.runtime.Composable
internal fun localQuantityBidi(@PluralsRes id: Int, count: Int, vararg args: Any): String =
    ResourceLocale.quantityBidi(androidx.compose.ui.platform.LocalContext.current, id, count,
        androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl, *args)
