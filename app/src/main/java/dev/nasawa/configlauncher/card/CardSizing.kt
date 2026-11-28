package dev.nasawa.configlauncher.card

import kotlin.math.roundToInt

/**
 * #362 RW-2 (ux.md §17.8): cell-relative sizing for a card. Pure: no Android, no clock.
 *
 * `cell` is the smaller of the rendered cell width and height in dp; `k = clamp(cell / 80, 0.85, 1.5)`. Spacing tokens are
 * base × `k`, rounded to the dp. Text is base sp × `k` capped at 1.25, then the system font scale on top, never above 2×
 * base and never below the role's floor.
 */
object CardSizing {
    const val K_MIN = 0.85
    const val K_MAX = 1.5
    const val TEXT_K_CAP = 1.25

    fun k(cellDp: Double): Double = (cellDp / 80.0).coerceIn(K_MIN, K_MAX)

    enum class Width { Compact, Regular, Wide }

    /** Width class from the card's span: compact (w ≤ 2), regular (3–4), wide (≥ 5). */
    fun width(w: Int): Width = when {
        w <= 2 -> Width.Compact
        w <= 4 -> Width.Regular
        else -> Width.Wide
    }

    /** Height class: short (h = 1), tall (h ≥ 2). */
    fun tall(h: Int): Boolean = h >= 2

    enum class Role { Caption, Body, Title, Metric, Display }

    fun baseSp(role: Role, width: Width, tall: Boolean): Int = when (role) {
        Role.Caption -> when (width) { Width.Compact -> 11; else -> 12 }
        Role.Body -> when (width) { Width.Compact -> 13; else -> 14 }
        Role.Title -> when (width) { Width.Compact -> 14; else -> 16 }
        Role.Metric -> when (width) { Width.Compact -> 18; Width.Regular -> 22; Width.Wide -> if (tall) 32 else 28 }
        Role.Display -> when (width) { Width.Compact -> 22; Width.Regular -> 28; Width.Wide -> if (tall) 44 else 36 }
    }

    fun floorSp(role: Role): Int = when (role) {
        Role.Caption -> 11
        Role.Body -> 12
        Role.Title -> 13
        Role.Metric -> 16
        Role.Display -> 18
    }

    /**
     * The size the text is drawn at, in sp as the user sees it (the system [fontScale] already applied): base × min(k, 1.25)
     * × fontScale, never above 2× base, never below the floor. Divide by [fontScale] to hand it to Compose's `sp`.
     */
    fun sp(role: Role, width: Width, tall: Boolean, k: Double, fontScale: Double): Double {
        val base = baseSp(role, width, tall)
        val scaled = base * minOf(k, TEXT_K_CAP) * fontScale
        return scaled.coerceAtMost(2.0 * base).coerceAtLeast(floorSp(role).toDouble())
    }

    /** ux.md §17.8 tokens, in dp. */
    data class Tokens(val k: Double) {
        private fun dp(base: Double) = (base * k).roundToInt()
        val padCard = dp(12.0)
        val padTile = dp(8.0)
        val gap = dp(8.0)
        val gapS = dp(4.0)
        val gapL = dp(12.0)
        val radiusCard = dp(16.0).coerceIn(12, 24)
        /** Nested corners stay concentric: `radius.card − pad.card / 2`, at least 6. */
        val radiusTile = maxOf(6, radiusCard - padCard / 2)
        val icon = dp(16.0)
        val iconL = dp(24.0)
        val dot = dp(6.0)
    }

    fun tokens(cellDp: Double) = Tokens(k(cellDp))
}
