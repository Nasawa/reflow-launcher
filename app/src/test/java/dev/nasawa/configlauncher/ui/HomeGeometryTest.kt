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

    @Test fun medium600CapsAt144AndCentres() {
        // t7-port-ish: 600 × 800 grid area, 4 × 5 → pitchW = 144, block 576, 12 dp side margins.
        val p = HomeGeometry.pitch(600f, 800f, 4, 5, HomeGeometry.WidthClass.Medium)
        assertTrue(p.capped)
        assertEquals(144f, p.pitchW, 0.01f)
        assertEquals(576f, p.blockW, 0.01f)
        assertTrue("pitchH ≤ H0", p.pitchH <= 800f / 5f + 0.01f)
        assertTrue("W/H ≤ 1.25", p.pitchW / p.pitchH <= 1.25f + 0.01f)
        assertTrue("H/W ≤ 1.5", p.pitchH / p.pitchW <= 1.5f + 0.01f)
        val (ox, oy) = HomeGeometry.blockOrigin(600f, 800f, p)
        assertEquals((600f - 576f) / 2f, ox, 0.01f)
        assertEquals((800f - p.blockH) / 2f, oy, 0.01f)
        assertEquals(ox, 600f - p.blockW - ox, 0.01f) // equal side margins
    }

    @Test fun expanded840CapsAndCentres() {
        val p = HomeGeometry.pitch(840f, 700f, 4, 5, HomeGeometry.WidthClass.Expanded)
        assertTrue(p.capped)
        assertTrue(p.pitchW <= 144f + 0.01f)
        assertEquals(4 * p.pitchW, p.blockW, 0.01f)
        val (ox, _) = HomeGeometry.blockOrigin(840f, 700f, p)
        assertEquals((840f - p.blockW) / 2f, ox, 0.01f)
    }

    @Test fun landscapeShortRowsStillRespectAspectCap() {
        // Tablet landscape-ish avail: 960 × 400 for the grid (after chrome), 4 × 5.
        // H0 = 80; pitchW = min(240, 144, max(64, 1.25×80)) = min(240, 144, 100) = 100; pitchH = min(80, 150) = 80.
        val p = HomeGeometry.pitch(960f, 400f, 4, 5, HomeGeometry.WidthClass.Expanded)
        assertTrue(p.capped)
        assertEquals(100f, p.pitchW, 0.01f)
        assertEquals(80f, p.pitchH, 0.01f)
        assertEquals(400f, p.blockW, 0.01f)
        assertEquals(400f, p.blockH, 0.01f)
        assertTrue(p.pitchW <= 144f)
        assertTrue(p.pitchW / p.pitchH <= 1.25f + 0.01f)
        val (ox, oy) = HomeGeometry.blockOrigin(960f, 400f, p)
        assertEquals((960f - 400f) / 2f, ox, 0.01f)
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

    @Test fun aspectFloorAtNonIntegerDensity() {
        // #197 L3: W derived from H in px with floor; +1 px slack allowed on the check.
        val d = 3.5f
        val p = HomeGeometry.pitch(880f, 400f, 4, 5, HomeGeometry.WidthClass.Expanded, d)
        val wPx = p.pitchW * d
        val hPx = p.pitchH * d
        assertTrue(wPx <= 1.25f * hPx + 1f)
        assertTrue(hPx <= 1.5f * wPx + 1f)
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
     * #466: a shortcuts-style 250 × 56 dp provider is 3 × 1 in the un-shrunk A51-ish landscape page,
     * and 5 × 2 in the same page after an IME shrink of the window. Adding the lost height back
     * keeps the 3 × 1 minimum.
     */
    @Test fun pagerAvailHKeepsAShortcutsProviderAt3x1WhenTheWindowShrinks() {
        fun minCells(availW: Float, availH: Float): Pair<Int, Int> {
            val p = HomeGeometry.pitch(availW, availH, 4, 5, HomeGeometry.WidthClass.Expanded, 2.625f)
            return HostedWidgets.cells(250f, p.pitchW) to HostedWidgets.cells(56f, p.pitchH)
        }
        val pageW = 834.3f
        val pageH = 387.4f
        assertEquals(3 to 1, minCells(pageW, pageH))
        val shrunkH = 217f
        assertEquals("the IME-shrunk slot is the 5 × 2 source", 5 to 2, minCells(pageW, shrunkH))
        val restored = HomeGeometry.pagerAvailH(shrunkH, 411f - (pageH - shrunkH), 411f, addBack = true)
        assertEquals(pageH, restored, 0.01f)
        assertEquals(3 to 1, minCells(pageW, restored))
    }

    /**
     * #466 (Grace round 2): `computeMaximumWindowMetrics` is the whole display. In split-screen or freeform the pane is
     * legitimately shorter (an 890 dp display with a ~445 dp pane), so the add-back applies only when the keyboard
     * shrank the window: fullscreen, keyboard visible, soft-input adjust=resize.
     */
    @Test fun pagerAvailHDoesNotAddBackAMultiWindowOrNonKeyboardShortPane() {
        val resize = HomeGeometry.SOFT_INPUT_ADJUST_RESIZE
        val pan = 0x20
        val nothing = 0x30
        val unspecified = 0
        // Split-screen / freeform: shorter pane, even with the keyboard up and adjust=resize.
        assertFalse(HomeGeometry.keyboardResizedWindow(multiWindow = true, imeVisible = true, softInputMode = resize))
        // Fullscreen, keyboard closed: a shorter window is not the keyboard.
        assertFalse(HomeGeometry.keyboardResizedWindow(multiWindow = false, imeVisible = false, softInputMode = resize))
        // adjust=pan / nothing / unspecified: the window does not shrink for the keyboard.
        assertFalse(HomeGeometry.keyboardResizedWindow(multiWindow = false, imeVisible = true, softInputMode = pan))
        assertFalse(HomeGeometry.keyboardResizedWindow(multiWindow = false, imeVisible = true, softInputMode = nothing))
        assertFalse(HomeGeometry.keyboardResizedWindow(multiWindow = false, imeVisible = true, softInputMode = unspecified))
        // The one case that adds back.
        assertTrue(HomeGeometry.keyboardResizedWindow(multiWindow = false, imeVisible = true, softInputMode = resize))
        // State bits (e.g. stateAlwaysHidden) do not change the adjust part once masked by the caller.
        assertTrue(HomeGeometry.keyboardResizedWindow(multiWindow = false, imeVisible = true, softInputMode = resize or 0x03))

        // An 890 dp display, a ~445 dp pane: measured slot 420, current window 445, max 890.
        val split = HomeGeometry.keyboardResizedWindow(multiWindow = true, imeVisible = false, softInputMode = resize)
        assertEquals(420f, HomeGeometry.pagerAvailH(420f, 445f, 890f, addBack = split), 0.01f)
        val splitIme = HomeGeometry.keyboardResizedWindow(multiWindow = true, imeVisible = true, softInputMode = resize)
        assertEquals(420f, HomeGeometry.pagerAvailH(420f, 445f, 890f, addBack = splitIme), 0.01f)
        // Fullscreen keyboard resize still adds the lost height back.
        val ime = HomeGeometry.keyboardResizedWindow(multiWindow = false, imeVisible = true, softInputMode = resize)
        assertEquals(362f, HomeGeometry.pagerAvailH(202f, 251f, 411f, addBack = ime), 0.01f)
    }
}
