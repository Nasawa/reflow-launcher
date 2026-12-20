package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.TitleBar
import dev.nasawa.configlauncher.model.LauncherConfig
import kotlin.math.floor
import kotlin.math.pow

/**
 * #362 RW-2 (ux.md §17.8 rule 5, reflow-widgets.md §4.4): phone-only contrast warnings for a card's custom colours.
 * Pure; the phone passes the theme colours ([theme]) and the current [dark] flag, like the title bar's #125 check.
 *
 * A custom `color` is measured against what is behind it: the **scrim colour over the surface** when a picture layer's
 * scrim is drawn, else the card surface (also for `scrim: "none"`). It is never measured against the picture. Text
 * (`text`, `metric`, `list`, `button`) must reach 4.5:1; dots and bars (`icon`, `progress`) 3:1. A colour below its
 * ratio **renders anyway** with the warning. `surface: "none"` puts text on the wallpaper and isn't measured.
 * The ratio is the worst over a white and a black wallpaper under a translucent surface
 * (Auto, or opacity under 100%); the warning then names that wallpaper. Opaque surfaces keep the earlier wording.
 */
object CardContrast {
    const val TEXT = 4.5
    const val GRAPHIC = 3.0

    /** `#121218` at 90% in the dark theme (the §17.8 floor is 85%); in the light theme the theme's `surface` at 90%. */
    const val AUTO_OPACITY = 90
    const val AUTO_DARK = "#121218"
    private const val AUTO_LIGHT_FALLBACK = "#FFFBFE"

    private val HEX = Regex("^#[0-9A-Fa-f]{6}$")

    private fun resolve(token: String, theme: (String) -> String?): String? = when {
        HEX.matches(token) -> token
        else -> TitleBar.STATIC[token] ?: theme(token)?.takeIf { HEX.matches(it) }
    }

    private fun rgb(h: String) = listOf(1, 3, 5).map { h.substring(it, it + 2).toInt(16).toDouble() }

    private fun lum(c: List<Double>): Double {
        val l = c.map { v -> (v / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) } }
        return 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2]
    }

    private fun ratio(a: List<Double>, b: List<Double>): Double {
        val x = lum(a); val y = lum(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    private fun over(top: List<Double>, alpha: Double, under: List<Double>) = top.zip(under) { t, u -> t * alpha + u * (1 - alpha) }

    /** The backdrops a colour sits on: (colour as RGB, opacity 0–1) layers from the surface up. */
    private data class Back(val surfaceHex: String, val surfaceOpacity: Double, val scrims: List<Pair<String, Double>>)

    private fun backdrops(spec: CardSpec.Spec, dark: Boolean, theme: (String) -> String?): List<Back>? {
        val (hex, opacity) = when (val s = spec.surface) {
            CardSpec.Surface.None -> return null
            CardSpec.Surface.Auto -> (if (dark) AUTO_DARK else (theme("surface")?.takeIf { HEX.matches(it) } ?: AUTO_LIGHT_FALLBACK)) to AUTO_OPACITY
            is CardSpec.Surface.Custom -> (resolve(s.color.pick(dark), theme) ?: return null) to s.opacity
        }
        val surface = hex to opacity / 100.0
        val drawn = CardSpec.drawnLayers(spec.layers)
        val scrims = drawn.indices.mapNotNull { i ->
            when (val sc = CardLayers.scrim(drawn, i)) {
                CardLayers.Scrim.None -> null
                CardLayers.Scrim.Default -> if (dark) "#000000" to CardLayers.SCRIM_DARK else hex to CardLayers.SCRIM_LIGHT
                is CardLayers.Scrim.Custom -> (resolve(sc.color.pick(dark), theme) ?: return@mapNotNull null) to sc.opacity
            }
        }
        // With scrims, every drawn scrim is a place the colour may sit; without, only the surface.
        return if (scrims.isEmpty()) listOf(Back(surface.first, surface.second, emptyList()))
        else scrims.map { Back(surface.first, surface.second, listOf(it)) }
    }

    /** [ratio] and, on a translucent surface, which wallpaper produced it (`light` or `dark`). */
    private data class Worst(val ratio: Double, val wallpaper: String?)

    private fun worst(text: String, b: Back): Worst {
        val t = rgb(text)
        val translucent = b.surfaceOpacity < 1.0
        val walls = if (translucent) listOf("#FFFFFF" to "light", "#000000" to "dark") else listOf("#FFFFFF" to null)
        var best = Worst(Double.MAX_VALUE, null)
        for ((wall, name) in walls) {
            var bg = over(rgb(b.surfaceHex), b.surfaceOpacity, rgb(wall))
            for ((sc, o) in b.scrims) bg = over(rgb(sc), o, bg)
            val r = ratio(t, bg)
            if (r < best.ratio) best = Worst(r, name)
        }
        return best
    }

    private fun walk(nodes: List<CardSpec.Node>): List<CardSpec.Node> =
        nodes.flatMap { if (it is CardSpec.Container) walk(it.children) else listOf(it) }

    /** The warnings for one card element at [path] (`elements[3]`). */
    fun warnings(spec: CardSpec.Spec, path: String, dark: Boolean, theme: (String) -> String?): List<String> {
        val backs = backdrops(spec, dark, theme) ?: return emptyList()
        val out = mutableListOf<String>()
        for (layout in spec.layouts) for (n in walk(layout.nodes)) {
            val c = n.color ?: continue
            val need = if (n is CardSpec.Icon || n is CardSpec.Progress) GRAPHIC else TEXT
            val hex = resolve(c.pick(dark), theme) ?: continue
            val w = backs.map { worst(hex, it) }.minBy { it.ratio }
            if (w.ratio >= need) continue
            val tenths = floor(w.ratio * 10).toLong()
            val key = if (c.light != c.dark) "color.${if (dark) "dark" else "light"}" else "color"
            // Pragma #377 / §17.14: opaque surfaces keep the earlier wording; a translucent surface (Auto, or opacity under 100%) names the wallpaper that failed.
            val rec = if (need == TEXT) "4.5" else "3"
            val themeWord = if (dark) "dark" else "light"
            val ratio = "${tenths / 10}.${tenths % 10}:1"
            out += if (w.wallpaper != null) {
                "$path.${n.path}.$key: contrast $ratio on the card surface over a ${w.wallpaper} wallpaper ($rec:1 recommended), " +
                    "checked on this phone in $themeWord theme, so it's shown anyway. " +
                    "Use a colour that meets $rec:1, or make the surface more opaque."
            } else {
                "$path.${n.path}.$key: contrast $ratio on the card surface or scrim ($rec:1 recommended), " +
                    "checked on this phone in $themeWord theme, so it's shown anyway. " +
                    "Use a colour that meets $rec:1, or change the surface or a picture layer's scrim."
            }
        }
        return out
    }

    /** Every shown card in [c] (top-level and stack members). */
    fun warnings(c: LauncherConfig, dark: Boolean, theme: (String) -> String?): List<String> =
        Elements.walk(c).flatMap { w ->
            if (w.shown && (w.element["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "card")
                CardSpec.parse(w.element)?.let { warnings(it, w.path, dark, theme) }.orEmpty() else emptyList()
        }
}
