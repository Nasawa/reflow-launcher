package dev.nasawa.configlauncher.ui

import kotlin.math.floor
import kotlin.math.min
import kotlin.math.max

/**
 * ux.md §1.5: window width class, capped/centred cell pitch, the icon ladder, and the dock rail.
 * Pure math so unit tests can pin 320 / 411 / 600 / 840 dp and landscape without a device.
 */
object HomeGeometry {
    /** Compact < 600, Medium 600–839, Expanded ≥ 840 (current window width, dp). */
    enum class WidthClass { Compact, Medium, Expanded }

    fun widthClass(widthDp: Float): WidthClass = when {
        widthDp < 600f -> WidthClass.Compact
        widthDp < 840f -> WidthClass.Medium
        else -> WidthClass.Expanded
    }

    /** Old §1.5 cap defaults. Since #466 they no longer cap the pitch (it fills the page); `cellCap` is deprecated. */
    const val CAP_WIDTH_DP = 144f
    const val MIN_CELL_DP = 64f
    const val MAX_W_OVER_H = 1.25f
    const val MAX_H_OVER_W = 1.5f

    /** Preferred icon; 48 dp is only the ladder fallback. */
    const val ICON_DP = 56
    const val ICON_FALLBACK_DP = 48

    /**
     * Cell content box = pitch − 4 dp cell padding − 8 dp tile padding (§1.5 icon ladder).
     * Matches PageGrid's 2.dp cell pad and Tile's 4.dp pad.
     */
    const val CONTENT_PAD_DP = 12f

    /** §12 / G3 touch-target floor for home tiles and dock/rail slots. */
    const val MIN_TOUCH_DP = 48f

    /**
     * Whether a home grid cell clips its content (#201, #221). Normal cells clip so density rounding
     * can't paint a step-4 icon into the neighbour (Pragma #201). Short cells (< [MIN_TOUCH_DP]) never
     * clip: clipped semantics re-inflate centred and climb into the title bar (Grace #201 T4). The
     * lifted tile isn't drawn in its cell (#228: the root DragOverlay draws it), so it needs no exception.
     */
    fun clipsCell(cellH: Float): Boolean = cellH >= MIN_TOUCH_DP

    /**
     * Title-bar vertical padding on a short page column (< 480 dp).
     * Style `padding.vertical` is absorbed into the 48 dp page-button budget so the bar
     * does not steal grid height under the §12 floor (phone landscape / #201 G3).
     * Key off the **measured page-column height**, not Configuration.screenHeightDp, so a
     * short multi-window layout on a tall screen still gets the fallback (Pragma #201).
     * Taller page columns keep the file's padding.
     */
    fun titleBarPaddingV(stylePaddingV: Int, pageColumnHeightDp: Float): Int =
        // Non-finite (Infinity from an unbounded BoxWithConstraints, NaN) must not keep the pad:
        // Infinity < 480 is false and would leave padding.vertical on a short multi-window pane.
        if (!pageColumnHeightDp.isFinite() || pageColumnHeightDp < HEIGHT_COMPACT_DP) 0
        else stylePaddingV.coerceAtLeast(0)

    /** §1.5 content-width floor for chrome rows on Medium/Expanded (banner, notice, title bar, bottom dock). */
    const val CONTENT_WIDTH_FLOOR_DP = 576f

    /** Rail when width÷height ≥ 1.4, or height is Compact (< 480 dp). */
    const val RAIL_ASPECT = 1.4f
    const val HEIGHT_COMPACT_DP = 480f
    const val RAIL_WIDTH_DP = 80f
    /**
     * Horizontal pad around a measured Apps/Done label when sizing the rail (§1.5): TextButton
     * content padding (12 dp × 2). The rail Column's own 4 dp inset is inside this width.
     */
    const val RAIL_HEAD_PAD_DP = 24f
    /**
     * Advisory chrome above/below the grid on t7-land for L4 pitch math only (title + dots, no
     * banner / top row / bottom dock). Runtime measures real height; this must never feed
     * [TitleBarLayout.fitWarning] / `warn_titlebar_fit` (Q-A12).
     */
    const val T7_LAND_CHROME_ESTIMATE_DP = 175f
    const val RAIL_SLOT_DP = 64f
    const val RAIL_SLOT_MIN_DP = 48f
    /** Icon inside a shrunk 48 dp rail slot (§12 touch-target floor). */
    const val RAIL_ICON_SHRUNK_DP = 40

    data class Pitch(
        /** Centre-to-centre cell width (dp). */
        val pitchW: Float,
        /** Centre-to-centre cell height (dp). */
        val pitchH: Float,
        /** Placed grid block width = columns × pitchW. */
        val blockW: Float,
        /** Placed grid block height = rows × pitchH. */
        val blockH: Float,
        /** True when Medium/Expanded applied the 144 dp / aspect caps (block may be centred). */
        val capped: Boolean,
    )

    /**
     * Rail when the window is at least 1.4 : 1 (width ÷ height), or its height is Compact (< 480 dp).
     * Bottom otherwise — including the open fold (~1.2 : 1).
     */
    fun useRail(widthDp: Float, heightDp: Float): Boolean {
        if (widthDp <= 0f || heightDp <= 0f) return false
        return heightDp < HEIGHT_COMPACT_DP || widthDp / heightDp >= RAIL_ASPECT
    }

    /**
     * Rail width from a measured Apps/Done label (§1.5): `max(80, measured + horizontal pad)`.
     * Never clip, ellipsize or hide the label — grow the rail instead. Pass the wider of Apps and
     * Done (and backdrop pad when the scrim is on) at the current font scale and locale.
     */
    fun railWidthDp(headLabelWidthDp: Float): Float =
        maxOf(RAIL_WIDTH_DP, headLabelWidthDp + RAIL_HEAD_PAD_DP)

    /**
     * Chrome content width on Medium/Expanded (§1.5): wider of [blockW] and 576 dp, capped to [pageAreaW].
     * Compact callers pass the full width and get it back.
     */
    fun contentWidthDp(pageAreaW: Float, blockW: Float, widthClass: WidthClass): Float {
        if (widthClass == WidthClass.Compact) return pageAreaW
        return min(pageAreaW, max(blockW, CONTENT_WIDTH_FLOOR_DP))
    }

    /**
     * #482: the chrome width for the rows above and below the grid, from the **measured** page column ([pageAreaW], the
     * pager slot's width) and the grid's own pitch: `columns × pitchW`, floored at 576 dp and capped to the page column
     * ([contentWidthDp]). Null on Compact, where the chrome keeps the full width. Never feed it `screenWidthDp`.
     */
    fun chromeWidthDp(pageAreaW: Float, columns: Int, widthClass: WidthClass): Float? {
        if (widthClass == WidthClass.Compact) return null
        val blockW = columns.coerceAtLeast(1) * pitch(pageAreaW, 0f, columns, 1, widthClass).pitchW
        return contentWidthDp(pageAreaW, blockW, widthClass)
    }

    /**
     * Rail slot height (dp). Prefer 64; if count×64 doesn't fit, shrink toward 48; below that the rail scrolls
     * (caller uses [needsRailScroll]).
     */
    fun railSlotDp(itemCount: Int, availHeightDp: Float): Float {
        if (itemCount <= 0) return RAIL_SLOT_DP
        if (itemCount * RAIL_SLOT_DP <= availHeightDp) return RAIL_SLOT_DP
        if (itemCount * RAIL_SLOT_MIN_DP <= availHeightDp) {
            return (availHeightDp / itemCount).coerceAtLeast(RAIL_SLOT_MIN_DP)
        }
        return RAIL_SLOT_MIN_DP
    }

    fun needsRailScroll(itemCount: Int, availHeightDp: Float): Boolean =
        itemCount > 0 && itemCount * RAIL_SLOT_MIN_DP > availHeightDp

    fun railIconDp(slotDp: Float): Int =
        if (slotDp < RAIL_SLOT_DP - 0.01f) RAIL_ICON_SHRUNK_DP else ICON_DP

    /**
     * Side margins of a centred block inside a safe-area width, in px.
     * Equal within 1 px (§1.5 / #197 L3); any leftover pixel from odd widths goes to the end side.
     */
    fun sideMarginsPx(safeWidthPx: Int, blockWPx: Int): Pair<Int, Int> {
        val w = blockWPx.coerceAtMost(safeWidthPx.coerceAtLeast(0)).coerceAtLeast(0)
        val left = ((safeWidthPx - w) / 2).coerceAtLeast(0)
        val right = (safeWidthPx - w - left).coerceAtLeast(0)
        return left to right
    }

    /**
     * [availW] × [availH] is the page area left for the grid (pager slot), in dp.
     * #466 (Archimedes, issue comment 7577194624): in every width class and for the active orientation, the pitch fills
     * the page: cell width = [availW] ÷ [columns], cell height = [availH] ÷ [rows]. The old Medium/Expanded 144 dp width
     * cap and 1.25 : 1 / 1.5 : 1 aspect caps no longer limit the pitch, so the block is the whole page area and
     * [blockOrigin] is 0. [Pitch.capped] keeps its earlier meaning for the Compact 8 dp grid pad only.
     * [density] is kept for source compatibility and is not used.
     */
    fun pitch(
        availW: Float,
        availH: Float,
        columns: Int,
        rows: Int,
        widthClass: WidthClass,
        density: Float = 1f,
    ): Pitch {
        val cols = columns.coerceAtLeast(1)
        val rws = rows.coerceAtLeast(1)
        // #466 (Archimedes, issue comment 7577194624): the cell pitch fills the page area for the active orientation.
        // Cell width = page width ÷ columns, cell height = page height ÷ rows, in every width class. The 1.25× / 1.5×
        // aspect caps and the 144 dp width cap no longer limit the pitch; a visual cap applies only to the drawn tile
        // inside its cell ([widgetHostSizeDp]) and never feeds pick, Resize, the size check or the stepper.
        val w = availW.coerceAtLeast(0f)
        val h = availH.coerceAtLeast(0f)
        return Pitch(w / cols, h / rws, w, h, capped = widthClass != WidthClass.Compact && w > 0f && h > 0f)
    }

    /** Horizontal / vertical inset of the centred block inside [availW] × [availH]. */
    fun blockOrigin(availW: Float, availH: Float, pitch: Pitch): Pair<Float, Float> =
        ((availW - pitch.blockW) / 2f).coerceAtLeast(0f) to ((availH - pitch.blockH) / 2f).coerceAtLeast(0f)

    /**
     * #466: the pager slot's height for cell metrics, in the same unit as the three arguments (dp).
     * [measuredH] is what `BoxWithConstraints` saw. [maxWindowH] − [currentWindowH] is how much shorter the window is
     * than the largest window the display allows (`WindowMetricsCalculator.computeMaximumWindowMetrics`). That
     * difference is the keyboard only sometimes: in split-screen or freeform the pane is legitimately shorter than the
     * display, and `resizeableActivity="true"`, so adding it back there would inflate the cells. [addBack] is therefore
     * true only when the window shrank because of the keyboard ([keyboardResizedWindow]); otherwise [measuredH] is
     * returned unchanged.
     */
    fun pagerAvailH(measuredH: Float, currentWindowH: Float, maxWindowH: Float, addBack: Boolean): Float =
        if (!addBack) measuredH else measuredH + (maxWindowH - currentWindowH).coerceAtLeast(0f)

    /**
     * #466: true when a shorter window can be put down to the keyboard: the window is fullscreen (not [multiWindow]:
     * split-screen and freeform panes are shorter than the display for their own reasons) and the window's soft-input
     * adjust mode is `SOFT_INPUT_ADJUST_RESIZE`. With `adjust=pan` or `adjust=nothing` the window does not shrink for
     * the keyboard, so a shorter window is not the keyboard's doing and nothing is added back. The keyboard inset is
     * deliberately not consulted: ruling item 1 is the case where the window shrinks while the IME inset reads 0.
     */
    fun keyboardResizedWindow(multiWindow: Boolean, softInputMode: Int): Boolean =
        !multiWindow && (softInputMode and SOFT_INPUT_MASK_ADJUST) == SOFT_INPUT_ADJUST_RESIZE

    /** `WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE` (0x10) and `SOFT_INPUT_MASK_ADJUST` (0xf0), kept here so this object stays Android-free. */
    const val SOFT_INPUT_ADJUST_RESIZE = 0x10
    const val SOFT_INPUT_MASK_ADJUST = 0xf0

    /**
     * Expected t7-land (960 × 600) row pitch once the rail and the top-row reclaim land (§1.5 / L4).
     * [chromeAboveBelowDp] defaults to [T7_LAND_CHROME_ESTIMATE_DP] — harness / advisory only.
     * Does not write `warn_titlebar_fit`; runtime layout measures the real page-column height.
     */
    fun t7LandPitchH(chromeAboveBelowDp: Float = T7_LAND_CHROME_ESTIMATE_DP): Float {
        // 960 × 600, rail 80 → page column 880 wide; height 600 − chrome for the grid.
        val availW = 960f - RAIL_WIDTH_DP
        val availH = (600f - chromeAboveBelowDp).coerceAtLeast(0f)
        return pitch(availW, availH, 4, 5, WidthClass.Expanded).pitchH
    }

    /** §17.8 / L13 reference cell (dp). Cards scale with k = clamp(cell/80, 0.85, 1.5). */
    const val CELL_REF_DP = 80f
    /** §17.8 / L13: on-screen card side must not exceed k=1.5 → span × 80 × 1.5. */
    const val WIDGET_K_MAX = 1.5f

    /**
     * Host size for a widget spanning [spanW]×[spanH] cells (§17.8 / test-plan L13).
     * Each axis is min(span × cellPitch, span × 80 × 1.5) so a larger Medium/Expanded pitch
     * (rail freeing height) cannot stretch cards past the k ≤ 1.5 cap.
     */
    fun widgetHostSizeDp(
        spanW: Int,
        spanH: Int,
        cellW: Float,
        cellH: Float,
        providerMinWDp: Float = 0f,
        providerMinHDp: Float = 0f,
    ): Pair<Float, Float> {
        val sw = spanW.coerceAtLeast(1)
        val sh = spanH.coerceAtLeast(1)
        val maxW = sw * CELL_REF_DP * WIDGET_K_MAX
        val maxH = sh * CELL_REF_DP * WIDGET_K_MAX
        // #466 follow-up (Archimedes): a hosted widget's drawn tile is never smaller than the provider's minimum in dp,
        // and never larger than the cells it spans: size = min(span × pitch, max(visual cap, provider min)). Visual only.
        fun axis(span: Float, cap: Float, providerMin: Float) = min(span, max(min(span, cap), providerMin.coerceAtLeast(0f)))
        return axis(cellW * sw, maxW, providerMinWDp) to axis(cellH * sh, maxH, providerMinHDp)
    }

    /**
     * #498: the size of a consent tile spanning [spanW]×[spanH] cells: the whole span × pitch, no cap. The §17.8 / L13 cap
     * (k ≤ 1.5, [widgetHostSizeDp]) keeps a card's or widget's scaled content from ballooning; a consent tile has none, only a
     * dashed frame, so capping it left a landscape 2×1 a 240 dp tile in the middle of its wider span.
     */
    fun consentTileSizeDp(spanW: Int, spanH: Int, cellW: Float, cellH: Float): Pair<Float, Float> =
        cellW * spanW.coerceAtLeast(1) to cellH * spanH.coerceAtLeast(1)

    /** Offset to centre a capped widget host inside its span × pitch area. */
    fun widgetHostOffsetDp(
        spanW: Int,
        spanH: Int,
        cellW: Float,
        cellH: Float,
        providerMinWDp: Float = 0f,
        providerMinHDp: Float = 0f,
    ): Pair<Float, Float> {
        val sw = spanW.coerceAtLeast(1)
        val sh = spanH.coerceAtLeast(1)
        val (hw, hh) = widgetHostSizeDp(sw, sh, cellW, cellH, providerMinWDp, providerMinHDp)
        return ((cellW * sw - hw) / 2f).coerceAtLeast(0f) to ((cellH * sh - hh) / 2f).coerceAtLeast(0f)
    }

    enum class IconStep(val iconDp: Int, val showLabel: Boolean) {
        Icon56Label(ICON_DP, true),
        Icon48Label(ICON_FALLBACK_DP, true),
        Icon48NoLabel(ICON_FALLBACK_DP, false),
    }

    /**
     * First ladder step that fits the cell's content box (§1.5).
     * Both axes: icon ≤ content width, and icon [+ label line] ≤ content height.
     */
    fun iconStep(contentWidthDp: Float, contentHeightDp: Float, labelLineDp: Float): IconStep {
        fun fits(icon: Int, label: Boolean): Boolean {
            if (icon > contentWidthDp) return false
            val need = icon + if (label) labelLineDp else 0f
            return need <= contentHeightDp
        }
        return when {
            fits(ICON_DP, true) -> IconStep.Icon56Label
            fits(ICON_FALLBACK_DP, true) -> IconStep.Icon48Label
            else -> IconStep.Icon48NoLabel
        }
    }

    /** §1.5 row-pitch floor: below this pitch labels stay hidden and the icon clamps to the cell (#235). */
    const val LABEL_FLOOR_DP = 60f
    /** §1.5: gap kept between clamped icons on adjacent rows. */
    const val ICON_GAP_DP = 4f

    /**
     * Icon size for a grid cell of height [cellH] (#235, ux.md §1.5 Row-pitch floors): the ladder's icon at
     * pitch ≥ [LABEL_FLOOR_DP]; below it `min(48 dp, pitchH − 4 dp)`, so tiles never touch and no row is dropped.
     */
    fun gridIconDp(step: IconStep, cellH: Float): Int =
        if (cellH >= LABEL_FLOOR_DP) step.iconDp
        else minOf(ICON_FALLBACK_DP, floor((cellH - ICON_GAP_DP).toDouble()).toInt()).coerceAtLeast(0)

    /** Labels are drawn only at or above [LABEL_FLOOR_DP] pitch (and when the ladder step draws them). */
    fun gridShowsLabel(step: IconStep, cellH: Float): Boolean = step.showLabel && cellH >= LABEL_FLOOR_DP
}
