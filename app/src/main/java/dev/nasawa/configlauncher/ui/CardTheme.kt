package dev.nasawa.configlauncher.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.nasawa.configlauncher.card.CardChrome
import dev.nasawa.configlauncher.card.CardContrast
import dev.nasawa.configlauncher.card.CardLayers
import dev.nasawa.configlauncher.card.CardSizing
import dev.nasawa.configlauncher.card.CardSpec
import dev.nasawa.configlauncher.config.TitleBar

/** Size-dependent values every primitive reads: `k`, size classes, tokens and the font scale (ux.md §17.8). */
@Immutable
class CardMetrics(val k: Double, val width: CardSizing.Width, val tall: Boolean, val fontScale: Float, val spanW: Int, val spanH: Int) {
    val tokens = CardSizing.Tokens(k)
    /** The ring replaces the bar only on a 1×1 card. */
    val ring: Boolean get() = spanW == 1 && spanH == 1
    /** Text size in dp (= sp at a font scale of 1) for [role]: base × min(k, 1.25) × font scale, within the floor and 2× base. */
    fun sp(role: CardSizing.Role): Double = CardSizing.sp(role, width, tall, k, fontScale.toDouble())
}

/** Colours for one card: the surface it sits on decides the text colours (ux.md §17.8 rule 5). */
@Immutable
class CardLook(
    val dark: Boolean,
    val scheme: ColorScheme,
    val surface: CardChrome.Surface,
    /** Primary text. */
    val text: Color,
    /** Secondary text (70%). */
    val textSecondary: Color,
    /** Inset tile fill (6% of the text colour). */
    val tileFill: Color,
    /** Unlit bar, tick and segment track. */
    val track: Color,
    /** The surface colour as drawn (with its opacity), or transparent for `none`. */
    val surfaceColor: Color,
    /** The card's own surface colour, used by the default light scrim. */
    val surfaceBase: Color,
    /** On the wallpaper (`surface: "none"`): text gets the label shadow. */
    val onWallpaper: Boolean,
) {
    fun tone(t: String): Color = when (t) {
        "ok" -> if (dark || onWallpaper) Color(0xFF4CD964) else Color(0xFF1E8E3E)
        "warn" -> if (dark || onWallpaper) Color(0xFFFFC400) else Color(0xFFB06000)
        "error" -> if (dark || onWallpaper) Color(0xFFFF6363) else Color(0xFFD93025)
        "muted" -> textSecondary.copy(alpha = 0.7f)
        else -> scheme.primary.let { if (dark || onWallpaper) lighten(it) else it }
    }

    /** Resolve a `color` (token or `#RRGGBB`, light/dark variant) for this theme; [fallback] when absent. */
    fun color(c: CardSpec.ColorSpec?, fallback: Color): Color {
        c ?: return fallback
        return resolve(c.pick(dark), scheme) ?: fallback
    }

    private fun lighten(c: Color) = Color(
        red = c.red + (1f - c.red) * 0.35f, green = c.green + (1f - c.green) * 0.35f, blue = c.blue + (1f - c.blue) * 0.35f, alpha = 1f)

    companion object {
        fun resolve(token: String, scheme: ColorScheme): Color? = when {
            token.startsWith("#") && token.length == 7 -> token.substring(1).toLongOrNull(16)?.let { Color(0xFF000000 or it) }
            token == "dark" -> Color(0xFF1B1B1F)
            token == "light" || token == "onWallpaper" -> Color.White
            else -> TitleBarLayout.themeColor(scheme, token)
        }

        fun of(surface: CardChrome.Surface, dark: Boolean, scheme: ColorScheme): CardLook {
            val base: Color = when (surface) {
                CardChrome.Surface.Auto -> if (dark) resolve(CardContrast.AUTO_DARK, scheme)!! else scheme.surface
                is CardChrome.Surface.Custom -> resolve(surface.color.pick(dark), scheme) ?: scheme.surface
                CardChrome.Surface.None -> Color.Transparent
            }
            val opacity = when (surface) {
                CardChrome.Surface.Auto -> CardContrast.AUTO_OPACITY / 100f
                is CardChrome.Surface.Custom -> surface.opacity / 100f
                CardChrome.Surface.None -> 0f
            }
            val onWall = surface == CardChrome.Surface.None
            // Text is white on a dark surface or the wallpaper (with the label shadow), near-black on a light one.
            val light = !onWall && base.luminance() > 0.5f
            val text = if (light) Color(0xFF1B1B1F) else Color.White
            return CardLook(dark, scheme, surface, text, text.copy(alpha = 0.7f), text.copy(alpha = 0.06f), text.copy(alpha = 0.2f),
                base.copy(alpha = opacity), base, onWall)
        }
    }
}

internal val LocalCardMetrics = compositionLocalOf { CardMetrics(1.0, CardSizing.Width.Regular, true, 1f, 4, 3) }
internal val LocalCardLook = compositionLocalOf<CardLook> { error("no CardLook") }
