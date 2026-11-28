package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.card.CardLayers.Scrim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardLayersTest {
    private fun pic(fit: String = "cover", width: Double? = null, align: String = "center", x: Double = 0.0, y: Double = 0.0,
                    overflow: Boolean = false, opacity: Double = 1.0, scrim: CardSpec.Scrim = CardSpec.Scrim.Auto,
                    src: String = "a.png", default: String? = null) =
        CardSpec.Layer.Picture(src, default, fit, width, align, x, y, opacity, overflow, scrim)

    private val content = CardSpec.Layer.Content

    @Test fun coverFillsTheCardAndCenters() {
        val p = CardLayers.place(pic(), 400.0, 200.0, 100.0, 100.0, rtl = false)
        assertEquals(400.0, p.draw.width, 1e-9); assertEquals(400.0, p.draw.height, 1e-9)
        assertEquals(0.0, p.draw.left, 1e-9); assertEquals(-100.0, p.draw.top, 1e-9)
        assertTrue(p.clipToCard)
    }

    @Test fun containFitsInside() {
        val p = CardLayers.place(pic(fit = "contain"), 400.0, 200.0, 100.0, 100.0, false)
        assertEquals(200.0, p.draw.width, 1e-9); assertEquals(200.0, p.draw.height, 1e-9); assertEquals(100.0, p.draw.left, 1e-9)
    }

    @Test fun fixedUsesWidthTimesCardWidthAndAnchors() {
        val p = CardLayers.place(pic(fit = "fixed", width = 0.4, align = "bottom", y = 0.15), 400.0, 200.0, 100.0, 50.0, false)
        assertEquals(160.0, p.draw.width, 1e-9); assertEquals(80.0, p.draw.height, 1e-9)
        assertEquals(120.0, p.draw.left, 1e-9)
        // bottom anchor: 200 − 80 = 120, then + 0.15 × 200 = 30 down, past the bottom edge.
        assertEquals(150.0, p.draw.top, 1e-9)
        assertTrue(p.draw.bottom > 200.0)
    }

    @Test fun fixedWidthIsClampedToTheSchemaRange() {
        assertEquals(40.0, CardLayers.place(pic(fit = "fixed", width = 0.01), 400.0, 200.0, 1.0, 1.0, false).draw.width, 1e-9)
        assertEquals(600.0, CardLayers.place(pic(fit = "fixed", width = 9.0), 400.0, 200.0, 1.0, 1.0, false).draw.width, 1e-9)
    }

    @Test fun offsetIsClampedToAQuarterOfTheCard() {
        val p = CardLayers.place(pic(fit = "fixed", width = 0.2, x = 5.0, y = -5.0, align = "topStart"), 400.0, 200.0, 1.0, 1.0, false)
        assertEquals(100.0, p.draw.left, 1e-9); assertEquals(-50.0, p.draw.top, 1e-9)
    }

    @Test fun startAndEndMirrorInRtlAndOffsetXFollows() {
        val ltr = CardLayers.place(pic(fit = "fixed", width = 0.2, align = "topStart", x = 0.1), 400.0, 200.0, 1.0, 1.0, false)
        val rtl = CardLayers.place(pic(fit = "fixed", width = 0.2, align = "topStart", x = 0.1), 400.0, 200.0, 1.0, 1.0, true)
        assertEquals(40.0, ltr.draw.left, 1e-9)
        assertEquals(400.0 - 80.0 - 40.0, rtl.draw.left, 1e-9)
    }

    @Test fun overflowClipIsTheCardGrownByAQuarterNeverMore() {
        val p = CardLayers.place(pic(overflow = true, fit = "fixed", width = 1.5), 400.0, 200.0, 1.0, 1.0, false)
        assertFalse(p.clipToCard)
        assertEquals(-100.0, p.clip.left, 1e-9); assertEquals(-50.0, p.clip.top, 1e-9)
        assertEquals(600.0, p.clip.width, 1e-9); assertEquals(300.0, p.clip.height, 1e-9)
        val visible = p.draw.intersect(p.clip)!!
        assertTrue(visible.left >= -100.0 && visible.right <= 500.0)
    }

    @Test fun withoutOverflowTheClipIsTheCard() {
        val p = CardLayers.place(pic(), 400.0, 200.0, 1.0, 1.0, false)
        assertEquals(CardLayers.Rect(0.0, 0.0, 400.0, 200.0), p.clip)
    }

    @Test fun opacityIsCappedAtPoint6AboveContentOnly() {
        assertEquals(0.6, CardLayers.opacity(pic(opacity = 0.9), aboveContent = true), 1e-9)
        assertEquals(0.9, CardLayers.opacity(pic(opacity = 0.9), aboveContent = false), 1e-9)
        assertEquals(0.5, CardLayers.opacity(pic(opacity = 0.5), aboveContent = true), 1e-9)
    }

    @Test fun autoScrimOnlyWhenDirectlyUnderContent() {
        val drawn = listOf(pic(), content)
        assertEquals(Scrim.Default, CardLayers.scrim(drawn, 0))
        // A picture under a picture, or above content, gets none.
        val two = listOf(pic(), pic(), content)
        assertEquals(Scrim.None, CardLayers.scrim(two, 0)); assertEquals(Scrim.Default, CardLayers.scrim(two, 1))
        assertEquals(Scrim.None, CardLayers.scrim(listOf(content, pic()), 1))
    }

    @Test fun explicitNoneAndCustomScrim() {
        assertEquals(Scrim.None, CardLayers.scrim(listOf(pic(scrim = CardSpec.Scrim.None), content), 0))
        val custom = CardSpec.Scrim.Custom(CardSpec.ColorSpec("#000000", "#000000"), 0.3)
        assertEquals(Scrim.Custom(custom.color, 0.3), CardLayers.scrim(listOf(pic(scrim = custom), content), 0))
    }

    @Test fun defaultScrimStrengths() {
        assertEquals(0.60, CardLayers.SCRIM_LIGHT, 0.0); assertEquals(0.45, CardLayers.SCRIM_DARK, 0.0)
    }

    @Test fun contentIsImplicitAtTheTopAndLayersAreCapped() {
        assertEquals(listOf(pic(), content), CardSpec.drawnLayers(listOf(pic())))
        assertEquals(listOf(content), CardSpec.drawnLayers(emptyList()))
        val five = List(5) { pic(src = "p$it.png") }
        val drawn = CardSpec.drawnLayers(five)
        assertEquals(5, drawn.size) // four pictures + the implicit content
        assertEquals(content, drawn.last())
    }

    // ---- file choice

    private val has = setOf("sticker-idle.webp", "sticker-busy.webp")::contains
    private fun env(state: String?) = CardFixtures.env(if (state == null) "{}" else """{"state":"$state"}""")

    @Test fun templateResolvesToTheFile() {
        val p = pic(src = "sticker-{data:state}.webp", default = "sticker-idle.webp")
        assertEquals("sticker-busy.webp", CardLayers.pick(p, env("busy"), has))
    }

    @Test fun missingFileFallsBackToDefault() {
        val p = pic(src = "sticker-{data:state}.webp", default = "sticker-idle.webp")
        assertEquals("sticker-idle.webp", CardLayers.pick(p, env("asleep"), has))
    }

    @Test fun missingPathGivesTheDefault() {
        val p = pic(src = "sticker-{data:state}.webp", default = "sticker-idle.webp")
        assertEquals("sticker-idle.webp", CardLayers.pick(p, env(null), has))
    }

    @Test fun invalidResolvedNameIsSkippedSilentlyWithoutDefault() {
        val p = pic(src = "sticker-{data:state}.webp")
        assertNull(CardLayers.pick(p, env("../../etc/passwd"), has))
        assertNull(CardLayers.pick(p, env("a/b"), has))
        assertNull(CardLayers.pick(p, env(null), has))
    }

    @Test fun legalNames() {
        assertTrue(CardLayers.legalName("a.png")); assertTrue(CardLayers.legalName("A_b-1.WEBP"))
        assertFalse(CardLayers.legalName(".hidden.png")); assertFalse(CardLayers.legalName("a/b.png"))
        assertFalse(CardLayers.legalName("a.gif")); assertFalse(CardLayers.legalName("a—.png")); assertFalse(CardLayers.legalName(null))
        // ICU IGNORE_CASE would fold these into ASCII letters; the spec is [A-Za-z0-9._-] only.
        assertFalse(CardLayers.legalName("\u017Fticker.png")) // long s
        assertFalse(CardLayers.legalName("sticker.pn\u212A")) // Kelvin sign in the extension
        assertFalse(CardLayers.legalName("sticker.\u017Fpng"))
        assertTrue(CardLayers.legalName("sticker.PNG"))
        assertTrue(CardLayers.legalName("sticker.WebP"))
    }

    @Test fun hasOverflowLooksAtDrawnLayers() {
        assertTrue(CardLayers.hasOverflow(listOf(pic(overflow = true))))
        assertFalse(CardLayers.hasOverflow(listOf(pic())))
    }
}
