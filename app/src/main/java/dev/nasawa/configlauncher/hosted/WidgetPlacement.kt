package dev.nasawa.configlauncher.hosted

import dev.nasawa.configlauncher.config.AppWidget
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.model.Edit
import dev.nasawa.configlauncher.model.Edits
import dev.nasawa.configlauncher.model.LauncherConfig
import dev.nasawa.configlauncher.model.Page
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * #302 NW-5 (native-widgets.md §5 NW-5, ux.md §16.1): a provider's default size in cells, and where the picker puts
 * it. Pure, so `apps.json` `widgets[].size` and the picker always agree on the same grid.
 */
object WidgetPlacement {
    /**
     * Provider sizes as Android reports them: dp, and `targetCell*` (API 31+, 0 = unset). [maxResizeWDp] and
     * [maxResizeHDp] are `maxResizeWidth/Height` in dp (0 = unset; API 31+).
     */
    data class Sizes(val minWDp: Float, val minHDp: Float, val targetW: Int = 0, val targetH: Int = 0,
                     val maxResizeWDp: Float = 0f, val maxResizeHDp: Float = 0f)

    /**
     * Default size: `targetCellWidth/Height` when set, else `minWidth/minHeight` rounded up to cells of this phone's
     * main grid ([cellW] × [cellH] dp). #444: then held to the provider's own bounds, so a freshly placed widget never
     * shows the size warning: at least `minWidth/minHeight` in cells, and at most the cells that fit in
     * `maxResizeWidth/maxResizeHeight` ([HostedWidgets.cellsFit]). A provider whose minimum is above its maximum (our
     * cells can't satisfy both) gets its minimum; [HostedWidgets.facts] does not raise the maximum to match.
     * Last, clamped to the grid ([columns] × [rows]) and at least 1×1.
     */
    fun defaultCells(s: Sizes, cellW: Float, cellH: Float, columns: Int, rows: Int): Pair<Int, Int> {
        fun axis(target: Int, minDp: Float, maxDp: Float, cell: Float, limit: Int): Int {
            val lo = HostedWidgets.cells(minDp, cell)
            var n = (if (target > 0) target else lo).coerceAtLeast(lo)
            if (maxDp > 0f) n = n.coerceAtMost(maxOf(HostedWidgets.cellsFit(maxDp, cell), lo))
            return n.coerceIn(1, maxOf(1, limit))
        }
        return axis(s.targetW, s.minWDp, s.maxResizeWDp, cellW, columns) to axis(s.targetH, s.minHDp, s.maxResizeHDp, cellH, rows)
    }

    /**
     * #454: [w]×[h] brought down to [f]'s maximum, but never below its minimum (the minimum wins in a conflict, #444). It only
     * lowers a size: raising to the minimum is [defaultCells]'s job, which also keeps the grid's own limit.
     */
    fun clampToRange(w: Int, h: Int, f: HostedWidgets.Facts): Pair<Int, Int> {
        fun axis(n: Int, min: Int?, max: Int?): Int = if (max == null) n else minOf(n, maxOf(max, min ?: 1))
        return axis(w, f.minW, f.maxW) to axis(h, f.minH, f.maxH)
    }

    /** True when the [w]×[h] rectangle at ([x], [y]) is inside the grid and touches no item or element cell. */
    fun fits(c: LauncherConfig, page: Page, x: Int, y: Int, w: Int, h: Int): Boolean {
        val g = c.effectiveGrid
        if (x < 0 || y < 0 || w < 1 || h < 1 || x + w > g.columns || y + h > g.rows) return false
        val used = page.items.mapNotNull { i -> i.x?.let { ix -> i.y?.let { iy -> ix to iy } } }.toSet() + Elements.reserved(c, page.id)
        for (cx in x until x + w) for (cy in y until y + h) if ((cx to cy) in used) return false
        return true
    }

    /** First free [w]×[h] rectangle on [page], row by row (top-left first); null when none. */
    fun freeRect(c: LauncherConfig, page: Page, w: Int, h: Int): Pair<Int, Int>? {
        val g = c.effectiveGrid
        for (y in 0..g.rows - h) for (x in 0..g.columns - w) if (fits(c, page, x, y, w, h)) return x to y
        return null
    }

    /**
     * ux.md §16.1: the current page ([pageId]) first, then the pages after it, then the ones before, then a new page
     * (at most [Edits.MAX_PAGES]). Null = home is full (`home_full`). The result is the one [Edit.AddElement] to write.
     */
    fun place(c: LauncherConfig, pageId: String?, pkg: String, cls: String, w: Int, h: Int, label: String? = null,
              random: () -> Int = { (0..Int.MAX_VALUE).random() }): Edit.AddElement? {
        val start = c.pages.indexOfFirst { it.id == pageId }.coerceAtLeast(0)
        val order = c.pages.drop(start) + c.pages.take(start)
        val id = Edits.newId(c, Edits.IdKind.WIDGET, label ?: pkg.substringAfterLast('.'), random)
        for (p in order) freeRect(c, p, w, h)?.let { (x, y) -> return Edit.AddElement(element(id, p.id, x, y, w, h, pkg, cls)) }
        if (c.pages.size >= Edits.MAX_PAGES) return null
        val g = c.effectiveGrid
        if (w > g.columns || h > g.rows) return null
        val taken = c.pages.map { it.id }.toSet()
        val newId = generateSequence(1) { it + 1 }.map { "page-$it" }.first { it !in taken }   // §14 R9: lowest unused N
        return Edit.AddElement(element(id, newId, 0, 0, w, h, pkg, cls), newPage = newId)
    }

    /** The element the picker writes: provider, page and cells, nothing else. */
    fun element(id: String, page: String, x: Int, y: Int, w: Int, h: Int, pkg: String, cls: String) = buildJsonObject {
        put("id", id); put("type", AppWidget.name); put("requires", AppWidget.MIN_REQUIRES)
        put("page", page); put("x", x); put("y", y); put("w", w); put("h", h)
        put("content", buildJsonObject { put("provider", buildJsonObject { put("package", pkg); put("class", cls) }) })
    }
}
