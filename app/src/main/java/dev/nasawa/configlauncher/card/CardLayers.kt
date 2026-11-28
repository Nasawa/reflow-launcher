package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.config.Card
import kotlin.math.max

/**
 * #362 RW-2 (reflow-widgets.md §4.4): the geometry and decisions behind a card's `layers`. Pure, in px or dp, whichever
 * the caller passes. The surface is drawn first and shows while a picture loads or fails; the title row and stale ▲ are
 * drawn above every layer.
 */
object CardLayers {
    /** Overflow reaches 25% of the card's width or height past an edge, never more. */
    const val OVERFLOW = 0.25

    /** The default scrim: the card surface at 60% in the light theme, black at 45% in the dark theme. A full-card fill. */
    const val SCRIM_LIGHT = 0.60
    const val SCRIM_DARK = 0.45

    data class Rect(val left: Double, val top: Double, val width: Double, val height: Double) {
        val right get() = left + width
        val bottom get() = top + height
        fun intersect(o: Rect): Rect? {
            val l = max(left, o.left); val t = max(top, o.top)
            val r = minOf(right, o.right); val b = minOf(bottom, o.bottom)
            return if (r > l && b > t) Rect(l, t, r - l, b - t) else null
        }
    }

    // ASCII only: Android ICU treats IGNORE_CASE as Unicode-folding, which would accept ſ and the Kelvin sign.
    private val NAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*\\.([Pp][Nn][Gg]|[Jj][Pp][Ee][Gg]|[Jj][Pp][Gg]|[Ww][Ee][Bb][Pp])$")

    /** A file name in the card's pictures folder (§4.4: `[A-Za-z0-9._-]+`, an image extension, no `/`, no `..`, no leading `.`); anything else is invalid. */
    fun legalName(s: String?): Boolean = s != null && s.length <= Card.MAX_FILE && NAME.matches(s) && ".." !in s

    /**
     * Which file to draw: the resolved `src` when it is a legal name that [has] says can be shown, else `default` when
     * that can be shown, else null (the layer is skipped). [has] means the file is in the folder and can be shown: a
     * template `src` that resolved to a file with no last-good bitmap is treated like a missing file, so `default` is
     * tried. A fixed (no-token) `src` that is in the folder is still that file even when it can't be shown, so the
     * layer stays on `warn_image_bad` / `warn_image_kept`. [listed] answers "is this file in the folder".
     */
    fun pick(p: CardSpec.Layer.Picture, env: Bindings.Env, has: (String) -> Boolean, listed: (String) -> Boolean = has): String? =
        pick(p.src, p.default, env, has, listed)

    /** [pick] for a layer's raw `src` and `default` (the load warnings read them from the JSON). */
    fun pick(src: String, default: String?, env: Bindings.Env, has: (String) -> Boolean, listed: (String) -> Boolean = has): String? {
        val resolved = if ('{' in src) Bindings.expand(src, env).text else src
        if (legalName(resolved) && has(resolved)) return resolved
        if ('{' !in src && legalName(resolved) && listed(resolved)) return resolved
        if (default != null && legalName(default) && has(default)) return default
        return null
    }

    /**
     * The resolved `src` when every token produced a concrete value, or null when a token has no value yet
     * (a missing path, JSON null, or no data file yet). A null means there is no `warn_image_src` line.
     */
    fun concreteSrc(src: String, env: Bindings.Env): String? {
        if ('{' !in src) return src
        val parts = (Bindings.parse(src) as? Bindings.Result.Ok)?.parts ?: return null
        val sb = StringBuilder()
        for (p in parts) {
            when (p) {
                is Bindings.Lit -> sb.append(p.text)
                is Bindings.Tok -> {
                    val v = Bindings.expand(listOf(p), env)
                    if (v.empty) continue
                    if (v.text == Bindings.MISSING) return null
                    sb.append(v.text)
                }
                else -> return null
            }
        }
        return sb.toString()
    }

    /** The rectangle the picture is drawn in, and the rectangle it is clipped to. */
    data class Placement(val draw: Rect, val clip: Rect, val clipToCard: Boolean)

    private fun anchor(align: String, rtl: Boolean): Pair<Double, Double> {
        var ax = when {
            align.endsWith("Start") || align == "start" -> 0.0
            align.endsWith("End") || align == "end" -> 1.0
            else -> 0.5
        }
        val ay = when {
            align.startsWith("top") -> 0.0
            align.startsWith("bottom") -> 1.0
            else -> 0.5
        }
        if (rtl) ax = 1.0 - ax
        return ax to ay
    }

    /**
     * Where a picture of [imgW]×[imgH] (only the ratio matters) goes in a card of [cardW]×[cardH].
     * `cover` fills the card, `contain` fits inside it, `fixed` is `width` × the card's width (0.1–1.5), height from the
     * ratio. `align` picks the anchor, `offset` moves it by a fraction of the card (`x` towards the end in RTL).
     * Without `overflow` the clip is the card's rounded shape; with it, the card grown by 25% on every side.
     */
    fun place(p: CardSpec.Layer.Picture, cardW: Double, cardH: Double, imgW: Double, imgH: Double, rtl: Boolean): Placement {
        val ratio = if (imgW > 0 && imgH > 0) imgW / imgH else 1.0
        val (w, h) = when (p.fit) {
            "contain" -> if (cardW / cardH > ratio) (cardH * ratio) to cardH else cardW to (cardW / ratio)
            "fixed" -> {
                val fw = cardW * (p.width ?: 1.0).coerceIn(Card.MIN_WIDTH, Card.MAX_WIDTH)
                fw to (fw / ratio)
            }
            else -> if (cardW / cardH > ratio) cardW to (cardW / ratio) else (cardH * ratio) to cardH
        }
        val (ax, ay) = anchor(p.align, rtl)
        val ox = p.offsetX.coerceIn(-Card.MAX_OFFSET, Card.MAX_OFFSET) * cardW * (if (rtl) -1 else 1)
        val oy = p.offsetY.coerceIn(-Card.MAX_OFFSET, Card.MAX_OFFSET) * cardH
        val draw = Rect((cardW - w) * ax + ox, (cardH - h) * ay + oy, w, h)
        val clip = if (p.overflow) Rect(-cardW * OVERFLOW, -cardH * OVERFLOW, cardW * (1 + 2 * OVERFLOW), cardH * (1 + 2 * OVERFLOW))
        else Rect(0.0, 0.0, cardW, cardH)
        return Placement(draw, clip, clipToCard = !p.overflow)
    }

    /** Opacity: `0.6` at most for a picture above the content layer. */
    fun opacity(p: CardSpec.Layer.Picture, aboveContent: Boolean): Double {
        val o = p.opacity.coerceIn(0.0, 1.0)
        return if (aboveContent) minOf(o, Card.ABOVE_OPACITY) else o
    }

    /** How a picture's scrim is drawn. */
    sealed interface Scrim {
        data object None : Scrim
        /** Surface colour at 60% (light) or black at 45% (dark). */
        data object Default : Scrim
        data class Custom(val color: CardSpec.ColorSpec, val opacity: Double) : Scrim
    }

    /**
     * `auto` adds the default scrim only when the picture sits directly under `content` (the next drawn layer is
     * content); a picture under another picture, or above content, gets none. `none` is explicit. A custom scrim is
     * drawn as asked.
     */
    fun scrim(drawn: List<CardSpec.Layer>, index: Int): Scrim {
        val p = drawn[index] as? CardSpec.Layer.Picture ?: return Scrim.None
        return when (val s = p.scrim) {
            CardSpec.Scrim.None -> Scrim.None
            is CardSpec.Scrim.Custom -> Scrim.Custom(s.color, s.opacity.coerceIn(0.0, 1.0))
            CardSpec.Scrim.Auto -> if (drawn.getOrNull(index + 1) is CardSpec.Layer.Content) Scrim.Default else Scrim.None
        }
    }

    /** Whether any drawn picture has overflow set (the pager draws the underlay only then). */
    fun hasOverflow(layers: List<CardSpec.Layer>) = CardSpec.drawnLayers(layers).any { it is CardSpec.Layer.Picture && it.overflow }
}
