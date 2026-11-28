package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.card.CardSizing.Role
import dev.nasawa.configlauncher.card.CardSizing.Width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardSizingTest {
    @Test fun kClamps() {
        assertEquals(0.85, CardSizing.k(40.0), 1e-9)
        assertEquals(1.0, CardSizing.k(80.0), 1e-9)
        assertEquals(1.5, CardSizing.k(400.0), 1e-9)
    }

    @Test fun sizeClasses() {
        assertEquals(Width.Compact, CardSizing.width(2))
        assertEquals(Width.Regular, CardSizing.width(3))
        assertEquals(Width.Regular, CardSizing.width(4))
        assertEquals(Width.Wide, CardSizing.width(5))
    }

    @Test fun displayTierIs22_28_36_and44WhenTallAndWide() {
        assertEquals(22, CardSizing.baseSp(Role.Display, Width.Compact, tall = true))
        assertEquals(28, CardSizing.baseSp(Role.Display, Width.Regular, tall = false))
        assertEquals(36, CardSizing.baseSp(Role.Display, Width.Wide, tall = false))
        assertEquals(44, CardSizing.baseSp(Role.Display, Width.Wide, tall = true))
    }

    @Test fun displayFloorIs18() = assertEquals(18, CardSizing.floorSp(Role.Display))

    @Test fun textKIsCappedAt1_25() {
        // k 1.5 caps at 1.25: 28 × 1.25 = 35.
        assertEquals(35.0, CardSizing.sp(Role.Display, Width.Regular, false, k = 1.5, fontScale = 1.0), 1e-9)
    }

    @Test fun fontScaleTwoNeverGoesAboveTwiceBase() {
        // 36 × 1.0 × 2.0 = 72, capped at 2 × 36.
        assertEquals(72.0, CardSizing.sp(Role.Display, Width.Wide, false, 1.0, 2.0), 1e-9)
        // 44 × 1.25 × 2.0 = 110 > 88.
        assertEquals(88.0, CardSizing.sp(Role.Display, Width.Wide, true, 1.5, 2.0), 1e-9)
        // Compact display at 2.0 stays at 44 (2 × 22).
        assertEquals(44.0, CardSizing.sp(Role.Display, Width.Compact, true, 1.0, 2.0), 1e-9)
    }

    @Test fun neverBelowTheFloor() {
        // 22 × 0.85 = 18.7 ≥ 18; a small font scale would go lower, and the floor holds.
        assertEquals(18.0, CardSizing.sp(Role.Display, Width.Compact, false, 0.85, 0.85), 1e-9)
        assertEquals(11.0, CardSizing.sp(Role.Caption, Width.Compact, false, 0.85, 0.85), 1e-9)
    }

    @Test fun tokensRoundToTheDpAndStayConcentric() {
        val t = CardSizing.tokens(80.0)
        assertEquals(12, t.padCard); assertEquals(8, t.padTile); assertEquals(8, t.gap); assertEquals(16, t.radiusCard)
        assertEquals(10, t.radiusTile)
        val big = CardSizing.tokens(200.0)
        assertEquals(18, big.padCard); assertEquals(24, big.radiusCard); assertEquals(15, big.radiusTile)
        val small = CardSizing.tokens(60.0)
        assertEquals(14, small.radiusCard) // 16 × 0.85 = 13.6, within 12–24
    }

    @Test fun metricWideTallIs32Otherwise28() {
        assertEquals(32, CardSizing.baseSp(Role.Metric, Width.Wide, tall = true))
        assertEquals(28, CardSizing.baseSp(Role.Metric, Width.Wide, tall = false))
        assertEquals(22, CardSizing.baseSp(Role.Metric, Width.Regular, tall = true))
    }

    @Test fun tallStartsAtTwoRows() {
        assertFalse(CardSizing.tall(1))
        assertTrue(CardSizing.tall(2))
        assertTrue(CardSizing.tall(3))
    }
}
