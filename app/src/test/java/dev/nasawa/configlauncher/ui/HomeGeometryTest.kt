package dev.nasawa.configlauncher.ui

import dev.nasawa.configlauncher.hosted.HostedWidgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ux.md §1.5: cell cap, centring and icon ladder across Compact / Medium / Expanded and landscape. */
class HomeGeometryTest {

    @Test fun widthClassesAtBoundaries() {
        assertEquals(HomeGeometry.WidthClass.Compact, HomeGeometry.widthClass(320f))
        assertEquals(HomeGeometry.WidthClass.Compact, HomeGeometry.widthClass(411f))
        assertEquals(HomeGeometry.WidthClass.Compact, HomeGeometry.widthClass(599f))
        assertEquals(HomeGeometry.WidthClass.Medium, HomeGeometry.widthClass(600f))
        assertEquals(HomeGeometry.WidthClass.Medium, HomeGeometry.widthClass(839f))
        assertEquals(HomeGeometry.WidthClass.Expanded, HomeGeometry.widthClass(840f))
        assertEquals(HomeGeometry.WidthClass.Expanded, HomeGeometry.widthClass(1280f))
    }

    @Test fun compactPhoneFillsAndDoesNotCap() {
        // 320 and 411 dp phones: cells fill the width; 411/4 ≈ 103 < 144, so a cap would be a no-op anyway.
        for (w in listOf(320f, 411f)) {
            val p = HomeGeometry.pitch(w, 640f, 4, 5, HomeGeometry.WidthClass.Compact)
            assertFalse(p.capped)
            assertEquals(w / 4f, p.pitchW, 0.01f)
            assertEquals(640f / 5f, p.pitchH, 0.01f)
            assertEquals(w, p.blockW, 0.01f)
            assertEquals(640f, p.blockH, 0.01f)
            val (ox, oy) = HomeGeometry.blockOrigin(w, 640f, p)
            assertEquals(0f, ox, 0.01f)
            assertEquals(0f, oy, 0.01f)
        }
    }

    @Test fun medium600FillsThePage() {
        // #466 (Archimedes, 7577194624): 600 × 800 grid area, 4 × 5 → 150 × 160 dp cells; no 144 dp or aspect cap.
        val p = HomeGeometry.pitch(600f, 800f, 4, 5, HomeGeometry.WidthClass.Medium)
        assertTrue(p.capped)
        assertEquals(150f, p.pitchW, 0.01f)
        assertEquals(160f, p.pitchH, 0.01f)
        assertEquals(600f, p.blockW, 0.01f)
        assertEquals(800f, p.blockH, 0.01f)
        val (ox, oy) = HomeGeometry.blockOrigin(600f, 800f, p)
        assertEquals(0f, ox, 0.01f)
        assertEquals(0f, oy, 0.01f)
    }

    @Test fun expanded840FillsThePage() {
        // #466: 840 × 700, 4 × 5 → 210 × 140 dp cells, block = page.
        val p = HomeGeometry.pitch(840f, 700f, 4, 5, HomeGeometry.WidthClass.Expanded)
        assertTrue(p.capped)
        assertEquals(210f, p.pitchW, 0.01f)
        assertEquals(140f, p.pitchH, 0.01f)
        assertEquals(840f, p.blockW, 0.01f)
        val (ox, _) = HomeGeometry.blockOrigin(840f, 700f, p)
        assertEquals(0f, ox, 0.01f)
    }

    @Test fun landscapeShortRowsFillThePageWidth() {
        // #466: tablet landscape-ish 960 × 400 grid area, 4 × 5 → 240 × 80 dp cells (the old 1.25× cap gave 100 × 80).
        val p = HomeGeometry.pitch(960f, 400f, 4, 5, HomeGeometry.WidthClass.Expanded)
        assertTrue(p.capped)
        assertEquals(240f, p.pitchW, 0.01f)
        assertEquals(80f, p.pitchH, 0.01f)
        assertEquals(960f, p.blockW, 0.01f)
        assertEquals(400f, p.blockH, 0.01f)
        val (ox, oy) = HomeGeometry.blockOrigin(960f, 400f, p)
        assertEquals(0f, ox, 0.01f)
        assertEquals(0f, oy, 0.01f)
    }

    @Test fun iconLadderSteps() {
        // Content tall enough for 56 + 17 label.
        assertEquals(HomeGeometry.IconStep.Icon56Label, HomeGeometry.iconStep(80f, 80f, 17f))
        // 56 + label too tall, 48 + label fits (worked example ~73.6 content, 17 label).
        assertEquals(HomeGeometry.IconStep.Icon48Label, HomeGeometry.iconStep(80f, 72f, 17f))  // 56+17=73 misses; 48+17=65 fits
        // Only 48 with label hidden.
        assertEquals(HomeGeometry.IconStep.Icon48NoLabel, HomeGeometry.iconStep(80f, 50f, 17f))
        // Narrow cell: icon must fit the content width too.
        assertEquals(HomeGeometry.IconStep.Icon48Label, HomeGeometry.iconStep(50f, 80f, 17f))
        assertEquals(HomeGeometry.IconStep.Icon48NoLabel, HomeGeometry.iconStep(40f, 80f, 17f))
    }

    @Test fun preferredIconIs56() {
        assertEquals(56, HomeGeometry.ICON_DP)
        assertEquals(56, TileLabel.ICON_DP)
        assertEquals(48, HomeGeometry.ICON_FALLBACK_DP)
    }

    @Test fun pitchFillsThePageAtNonIntegerDensity() {
        // #466: no px-floor aspect rounding any more; the pitch is the plain division at any density.
        val d = 3.5f
        val p = HomeGeometry.pitch(880f, 400f, 4, 5, HomeGeometry.WidthClass.Expanded, d)
        assertEquals(880f / 4f, p.pitchW, 0.01f)
        assertEquals(400f / 5f, p.pitchH, 0.01f)
    }

    /**
     * Grace #201 L13: cards-t10-land pitch is 144×120 (Medium/Expanded cap). Uncapped hosts would be
     * 2×2 = 288×240 and 4×1 = 576×120, past k ≤ 1.5 → span × 80 × 1.5 (240×240 / 480×120).
     */
    @Test fun widgetHostRespectsL13CapOnCardsT10Land() {
        val cellW = 144f
        val cellH = 120f
        // Uncapped would exceed; host must clamp each axis.
        assertEquals(288f, cellW * 2f, 0.01f)
        assertEquals(576f, cellW * 4f, 0.01f)
        val (w22, h22) = HomeGeometry.widgetHostSizeDp(2, 2, cellW, cellH)
        assertEquals(2f * HomeGeometry.CELL_REF_DP * HomeGeometry.WIDGET_K_MAX, w22, 0.01f) // 240
        assertEquals(2f * HomeGeometry.CELL_REF_DP * HomeGeometry.WIDGET_K_MAX, h22, 0.01f) // 240
        val (ox22, oy22) = HomeGeometry.widgetHostOffsetDp(2, 2, cellW, cellH)
        assertEquals((288f - 240f) / 2f, ox22, 0.01f)
        assertEquals(0f, oy22, 0.01f) // height already at cap

        val (w41, h41) = HomeGeometry.widgetHostSizeDp(4, 1, cellW, cellH)
        assertEquals(4f * HomeGeometry.CELL_REF_DP * HomeGeometry.WIDGET_K_MAX, w41, 0.01f) // 480
        assertEquals(120f, h41, 0.01f) // pitchH already ≤ 80 × 1.5
        val (ox41, oy41) = HomeGeometry.widgetHostOffsetDp(4, 1, cellW, cellH)
        assertEquals((576f - 480f) / 2f, ox41, 0.01f)
        assertEquals(0f, oy41, 0.01f)
    }

    /**
     * #466 follow-up (Archimedes): the drawn hosted-widget tile is never smaller than the provider's minimum in dp, and
     * never larger than the cells it spans: size = min(span × pitch, max(visual cap, provider min)). On the A51 landscape
     * page slot (752.8 × 254.9 dp, 4 × 6 → cells 188.2 × 42.48) a 2 × 2 tile of the 260 × 48 dp shortcuts provider was
     * drawn 240 dp wide (Grace #473 question 1); it is now 260 dp wide, centred in its 376.4 dp span.
     */
    @Test fun drawnTileIsAtLeastTheProviderMinimumAndNeverLargerThanItsCells() {
        val cellW = 752.8f / 4f
        val cellH = 254.9f / 6f
        val (w, h) = HomeGeometry.widgetHostSizeDp(2, 2, cellW, cellH, providerMinWDp = 260f, providerMinHDp = 48f)
        assertEquals("width = the provider's 260 dp minimum (above the 240 dp visual cap)", 260f, w, 0.01f)
        assertEquals("height = the 2-row span (shorter than the 240 dp visual cap)", 2f * cellH, h, 0.01f)
        val (ox, _) = HomeGeometry.widgetHostOffsetDp(2, 2, cellW, cellH, providerMinWDp = 260f, providerMinHDp = 48f)
        assertEquals("centred in the span", (2f * cellW - 260f) / 2f, ox, 0.01f)

        // A provider minimum above the span is held to the span.
        val (wBig, _) = HomeGeometry.widgetHostSizeDp(1, 1, cellW, cellH, providerMinWDp = 400f)
        assertEquals("never larger than the cells it spans", cellW, wBig, 0.01f)

        // A provider minimum below the visual cap leaves the visual cap.
        val (wSmall, _) = HomeGeometry.widgetHostSizeDp(2, 2, cellW, cellH, providerMinWDp = 110f)
        assertEquals("visual cap when it is above the provider minimum", 240f, wSmall, 0.01f)

        // No provider minimum (cards, provider not installed): unchanged visual cap. (A consent tile has no cap: see consentTileSizeDp.)
        val (wNone, hNone) = HomeGeometry.widgetHostSizeDp(2, 2, cellW, cellH)
        assertEquals(240f, wNone, 0.01f)
        assertEquals(2f * cellH, hNone, 0.01f)
    }

    /** #498: a consent tile fills its whole span at any pitch; a card or widget host is held to span x 80 x 1.5. */
    @Test fun aConsentTileFillsItsSpanWhereACardHostIsCapped() {
        val cellW = 188f // a landscape 2x1 on the A51: two wide cells
        val cellH = 48f
        assertEquals(2f * cellW to cellH, HomeGeometry.consentTileSizeDp(2, 1, cellW, cellH))
        assertEquals(3f * cellW to cellH, HomeGeometry.consentTileSizeDp(3, 1, cellW, cellH))
        assertEquals("the card cap is still 240 for two cells", 240f, HomeGeometry.widgetHostSizeDp(2, 1, cellW, cellH).first, 0.01f)
        assertEquals("a phone-sized span is the span either way", 2f * 90f to 2f * 90f, HomeGeometry.consentTileSizeDp(2, 2, 90f, 90f))
        assertEquals("a zero or negative span counts as one cell", cellW to cellH, HomeGeometry.consentTileSizeDp(0, 0, cellW, cellH))
    }

    /**
     * Grace #476 A6: each axis uses its own provider minimum. The numbers differ per axis and the minimums sit between
     * the visual cap (240) and the span on one axis, so a height that read the width minimum (or the reverse) differs.
     */
    @Test fun eachAxisUsesItsOwnProviderMinimum() {
        val cellW = 200f // 2 cells: 400 dp span, cap 240
        val cellH = 150f // 2 cells: 300 dp span, cap 240
        val (w, h) = HomeGeometry.widgetHostSizeDp(2, 2, cellW, cellH, providerMinWDp = 300f, providerMinHDp = 270f)
        assertEquals("width: its own minimum 300 (not the height's 270)", 300f, w, 0.01f)
        assertEquals("height: its own minimum 270 (not the width's 300)", 270f, h, 0.01f)
        val (w2, h2) = HomeGeometry.widgetHostSizeDp(2, 2, cellW, cellH, providerMinWDp = 100f, providerMinHDp = 270f)
        assertEquals("a small width minimum leaves the visual cap on the width", 240f, w2, 0.01f)
        assertEquals("height still 270", 270f, h2, 0.01f)
        val (w3, h3) = HomeGeometry.widgetHostSizeDp(2, 2, cellW, cellH, providerMinWDp = 330f, providerMinHDp = 100f)
        assertEquals("width 330", 330f, w3, 0.01f)
        assertEquals("a small height minimum leaves the visual cap on the height", 240f, h3, 0.01f)
    }

    @Test fun widgetHostUncappedWhenPitchUnderKMax() {
        // Compact phone pitch 80×80: span × pitch stays under the cap.
        val (w, h) = HomeGeometry.widgetHostSizeDp(2, 2, 80f, 80f)
        assertEquals(160f, w, 0.01f)
        assertEquals(160f, h, 0.01f)
        val (ox, oy) = HomeGeometry.widgetHostOffsetDp(2, 2, 80f, 80f)
        assertEquals(0f, ox, 0.01f)
        assertEquals(0f, oy, 0.01f)
    }

    /** #466: only an IME-resized window (current shorter than max) is added back; insets-only IME is 0. */
    @Test fun pagerAvailHAddsBackAnImeResizedWindowOnly() {
        assertEquals(362f, HomeGeometry.pagerAvailH(362f, 411f, 411f, addBack = true), 0.01f)
        assertEquals(362f, HomeGeometry.pagerAvailH(202f, 251f, 411f, addBack = true), 0.01f)
        assertEquals(362f, HomeGeometry.pagerAvailH(362f, 411f, 400f, addBack = true), 0.01f)
    }

    /**
     * #466: with the pitch filling the page, a shortcuts-style 250 × 56 dp provider is 2 × 1 in the un-shrunk
     * A51-ish landscape page, and 2 × 2 in the same page after an IME shrink of the window. Adding the lost height
     * back keeps the 2 × 1 minimum.
     */
    @Test fun pagerAvailHKeepsAShortcutsProviderAt2x1WhenTheWindowShrinks() {
        fun minCells(availW: Float, availH: Float): Pair<Int, Int> {
            val p = HomeGeometry.pitch(availW, availH, 4, 5, HomeGeometry.WidthClass.Expanded, 2.625f)
            return HostedWidgets.cells(250f, p.pitchW) to HostedWidgets.cells(56f, p.pitchH)
        }
        val pageW = 834.3f
        val pageH = 387.4f
        assertEquals(2 to 1, minCells(pageW, pageH))
        val shrunkH = 217f
        assertEquals("the IME-shrunk slot makes the provider 2 rows tall", 2 to 2, minCells(pageW, shrunkH))
        val restored = HomeGeometry.pagerAvailH(shrunkH, 411f - (pageH - shrunkH), 411f, addBack = true)
        assertEquals(pageH, restored, 0.01f)
        assertEquals(2 to 1, minCells(pageW, restored))
    }

    /**
     * #466 (Grace rounds 2–3): `computeMaximumWindowMetrics` is the whole display. In split-screen or freeform the pane
     * is legitimately shorter (an 890 dp display with a ~445 dp pane), so the add-back applies only when the window is
     * fullscreen and its soft-input mode is adjust=resize. The keyboard inset is not a condition: the window can shrink
     * while the IME inset reads 0.
     */
    @Test fun pagerAvailHDoesNotAddBackAMultiWindowOrNonKeyboardShortPane() {
        val resize = HomeGeometry.SOFT_INPUT_ADJUST_RESIZE
        val pan = 0x20
        val nothing = 0x30
        val unspecified = 0
        // Split-screen / freeform: shorter pane, even with adjust=resize.
        assertFalse(HomeGeometry.keyboardResizedWindow(multiWindow = true, softInputMode = resize))
        // adjust=pan / nothing / unspecified: the window does not shrink for the keyboard.
        assertFalse(HomeGeometry.keyboardResizedWindow(multiWindow = false, softInputMode = pan))
        assertFalse(HomeGeometry.keyboardResizedWindow(multiWindow = false, softInputMode = nothing))
        assertFalse(HomeGeometry.keyboardResizedWindow(multiWindow = false, softInputMode = unspecified))
        // Fullscreen adjust=resize adds back, whether or not the IME inset is reported.
        assertTrue(HomeGeometry.keyboardResizedWindow(multiWindow = false, softInputMode = resize))
        // State bits (e.g. stateAlwaysHidden) do not change the adjust part.
        assertTrue(HomeGeometry.keyboardResizedWindow(multiWindow = false, softInputMode = resize or 0x03))

        // An 890 dp display, a ~445 dp pane: measured slot 420, current window 445, max 890.
        val split = HomeGeometry.keyboardResizedWindow(multiWindow = true, softInputMode = resize)
        assertEquals(420f, HomeGeometry.pagerAvailH(420f, 445f, 890f, addBack = split), 0.01f)
        // Fullscreen adjust=resize adds the lost height back.
        val full = HomeGeometry.keyboardResizedWindow(multiWindow = false, softInputMode = resize)
        assertEquals(362f, HomeGeometry.pagerAvailH(202f, 251f, 411f, addBack = full), 0.01f)
    }

    /** #466 (Archimedes, issue comment 7577194624), Grace check (1): landscape cell width = page width ÷ columns. */
    @Test fun landscapeCellWidthIsPageWidthDividedByColumns() {
        // A51 landscape page slot, 4 × 6 grid, title bar off, rail dock.
        val pageW = 752.8f
        val pageH = 254.9f
        val p = HomeGeometry.pitch(pageW, pageH, 4, 6, HomeGeometry.WidthClass.Expanded, 2.625f)
        assertEquals(pageW / 4f, p.pitchW, 0.01f)
        assertEquals(pageH / 6f, p.pitchH, 0.01f)
        assertEquals(pageW, p.blockW, 0.01f)
        assertEquals(pageH, p.blockH, 0.01f)
        val (ox, oy) = HomeGeometry.blockOrigin(pageW, pageH, p)
        assertEquals(0f, ox, 0.01f)
        assertEquals(0f, oy, 0.01f)
        // Other landscape page areas fill too, in Medium and in Expanded.
        val cases = listOf(
            floatArrayOf(914f, 360f, 4f, 5f) to HomeGeometry.WidthClass.Expanded,
            floatArrayOf(720f, 244f, 4f, 5f) to HomeGeometry.WidthClass.Medium,
            floatArrayOf(960f, 400f, 6f, 4f) to HomeGeometry.WidthClass.Expanded,
        )
        for ((a, wc) in cases) {
            val q = HomeGeometry.pitch(a[0], a[1], a[2].toInt(), a[3].toInt(), wc, 2.625f)
            assertEquals("w=${a[0]} cols=${a[2]}", a[0] / a[2], q.pitchW, 0.01f)
            assertEquals("h=${a[1]} rows=${a[3]}", a[1] / a[3], q.pitchH, 0.01f)
        }
    }
}
