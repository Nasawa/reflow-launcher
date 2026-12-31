package dev.nasawa.configlauncher.ui
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

/**
 * #362 RW-2 (ux.md §17.8 rule 4): what a child tells its flow container. [priority] 0–9 (low goes first), [weight] the
 * share of a row's width, [flex] a child (a `list` with `maxItems: "auto"`) that takes what is left, [path] the node's
 * path, used to report that it was dropped.
 */
internal data class CardChild(val path: String, val priority: Int, val weight: Int?, val flex: Boolean,
    /** Recheck 22 slice 7: leaf rows and items in this child, so a dropped container counts what it hides. */
    val leaves: Int = 1)

private class CardChildData(val child: CardChild) : ParentDataModifier {
    override fun Density.modifyParentData(parentData: Any?) = child
}

internal fun Modifier.cardChild(c: CardChild): Modifier = this.then(CardChildData(c))

/**
 * #535 item 5: hears how many nodes a card's layout left out for space (0 when all fit), so status.json can say so.
 * Called with the card's element id. Null (a test, a preview) reports nothing.
 */
internal val LocalDroppedRowsReport = compositionLocalOf<((String, Int) -> Unit)?> { null }

/** Paths of nodes the layout had no room for. Written from layout, read by the card's TalkBack text. */
/** Path -> 0 when the node is shown, else the leaf rows and items it hides (a leaf hides 1). */
internal val LocalDropped = compositionLocalOf<SnapshotStateMap<String, Int>?> { null }

/**
 * Recheck 22 slice 8 (row 461): the grid's cell pitch as it is now, and the cell height it would have with no temporary
 * banner (needs-OK, conflict or issue) above the pager. Null when no banner squeezes the grid. A card uses it to report
 * the rows it would leave out at its resting size.
 */
internal data class RestingCells(val cellW: Float, val cellH: Float, val restingCellH: Float)
internal val LocalRestingCells = compositionLocalOf<RestingCells?> { null }

/**
 * A flow container: `column` (top to bottom) or `row` (start to end, weights). It never overlaps and never scales text
 * below the floor: when the children don't fit it **drops the lowest-priority one** (ties: the last one) and tries
 * again, down to a single child, which is then ellipsized by its own text. Dropped children aren't placed.
 */
@Composable
internal fun CardFlow(vertical: Boolean, gapPx: Int, modifier: Modifier = Modifier, dropped: SnapshotStateMap<String, Int>? = LocalDropped.current,
                      content: @Composable () -> Unit) {
    // Recheck 21 slice 4: the paths this container reported last time, so a path that left this container is pruned.
    val reported = remember { HashSet<String>() }
    // Grace #552 B1: a nested container whose children all resolve to nothing leaves composition; drop the paths it
    // reported, so they don't keep the note. When the whole card leaves (a page swipe), the card's dropped map leaves with it
    // or is no longer read, and leaving composition reports nothing, so the #547 note is kept.
    androidx.compose.runtime.DisposableEffect(dropped) {
        onDispose { if (dropped != null) reported.forEach(dropped::remove); reported.clear() }
    }
    Layout(content, modifier) { ms, c ->
        val rtl = layoutDirection == LayoutDirection.Rtl
        val info = ms.map { (it.parentData as? CardChild) ?: CardChild("", 5, null, false) }
        val visible = ms.indices.toMutableList()
        val maxW = c.maxWidth
        val maxH = if (c.hasBoundedHeight) c.maxHeight else Constraints.Infinity
        val loose = Constraints(0, maxW, 0, maxH)

        fun dropOne(): Boolean {
            if (visible.size <= 1) return false
            val victim = visible.minWith(compareBy<Int>({ info[it].priority }, { -it }))
            visible.remove(victim)
            return true
        }

        if (vertical) {
            // Each child is measured once: a Measurable measured twice in one pass can't be placed safely.
            val measured = HashMap<Int, androidx.compose.ui.layout.Placeable>()
            fun heightOf(i: Int): Int =
                if (info[i].flex) ms[i].minIntrinsicHeight(maxW) else measured.getOrPut(i) { ms[i].measure(loose) }.height
            while (maxH != Constraints.Infinity) {
                val used = visible.sumOf { heightOf(it) } + gapPx * (visible.size - 1).coerceAtLeast(0)
                if (used <= maxH || !dropOne()) break
            }
            var gaps = gapPx * (visible.size - 1).coerceAtLeast(0)
            var fixed = visible.filter { !info[it].flex }.sumOf { heightOf(it) } + gaps
            // A flex child (the list) has no minimum, so it is dropped when nothing is left for it.
            while (maxH != Constraints.Infinity && visible.size > 1 && visible.any { info[it].flex } && maxH - fixed <= 0) {
                visible.remove(visible.first { info[it].flex })
                gaps = gapPx * (visible.size - 1).coerceAtLeast(0)
                fixed = visible.sumOf { heightOf(it) } + gaps
            }
            val flexes = visible.filter { info[it].flex }
            val spare = if (maxH == Constraints.Infinity) 0 else (maxH - fixed).coerceAtLeast(0)
            val placeables = visible.map { i ->
                if (info[i].flex) ms[i].measure(Constraints(0, maxW, 0, (spare / flexes.size).coerceAtLeast(0)))
                else measured.getOrPut(i) { ms[i].measure(loose) }
            }
            val width = placeables.maxOfOrNull { it.width } ?: 0
            val height = placeables.sumOf { it.height } + gaps
            report(ms, info, visible, dropped, reported)
            layout(width.coerceIn(c.minWidth, maxW), height.coerceIn(c.minHeight, if (maxH == Constraints.Infinity) height else maxH)) {
                var y = 0
                placeables.forEach { p -> p.placeRelative(0, y); y += p.height + gapPx }
            }
        } else {
            val weighted = { i: Int -> info[i].weight }
            val minW = HashMap<Int, Int>()
            fun minWidthOf(i: Int) = minW.getOrPut(i) { ms[i].minIntrinsicWidth(maxH.coerceAtMost(100_000)) }
            fun fits(): Boolean {
                val gaps = gapPx * (visible.size - 1).coerceAtLeast(0)
                val fixed = visible.filter { weighted(it) == null }.sumOf { minWidthOf(it).coerceAtMost(ms[it].maxIntrinsicWidth(maxH.coerceAtMost(100_000))) } + gaps
                val total = visible.sumOf { weighted(it) ?: 0 }
                if (fixed > maxW) return false
                if (total == 0) return true
                val room = (maxW - fixed).toFloat()
                // #417: a weighted child may shrink below its intrinsic width (it ellipsizes) so a sibling still gets a share.
                // Drop only when a share would be nothing; a single remaining child may use the whole room, however small.
                val n = visible.count { weighted(it) != null }
                val floor = if (n <= 1) 0f else 1f
                return visible.all { i -> weighted(i)?.let { w -> room * w / total >= floor } ?: true }
            }
            while (maxW != Constraints.Infinity && !fits() && dropOne()) { /* keep dropping */ }
            val gaps = gapPx * (visible.size - 1).coerceAtLeast(0)
            val fixedP = HashMap<Int, androidx.compose.ui.layout.Placeable>()
            // An unweighted child wraps its content (fillMaxWidth inside it then fills just that).
            visible.filter { weighted(it) == null }.forEach {
                val w = ms[it].maxIntrinsicWidth(maxH.coerceAtMost(100_000)).coerceAtMost(maxW)
                fixedP[it] = ms[it].measure(Constraints(0, w, 0, maxH))
            }
            val fixedW = fixedP.values.sumOf { it.width } + gaps
            val total = visible.sumOf { weighted(it) ?: 0 }
            val room = (maxW - fixedW).coerceAtLeast(0)
            var given = 0
            val weightedList = visible.filter { weighted(it) != null }
            val placeables = visible.map { i ->
                fixedP[i] ?: run {
                    val w = weighted(i)!!
                    val share = if (weightedList.last() == i) room - given else (room.toLong() * w / total).toInt()
                    given += share
                    ms[i].measure(Constraints(share, share, 0, maxH))
                }
            }
            val height = placeables.maxOfOrNull { it.height } ?: 0
            val width = (placeables.sumOf { it.width } + gaps)
            report(ms, info, visible, dropped, reported)
            layout(width.coerceIn(c.minWidth, maxW), height.coerceIn(c.minHeight, if (maxH == Constraints.Infinity) height else maxH)) {
                var x = 0
                placeables.forEach { p -> p.placeRelative(x, 0); x += p.width + gapPx }
            }
        }
    }
}

private fun report(ms: List<Measurable>, info: List<CardChild>, visible: List<Int>, dropped: SnapshotStateMap<String, Int>?, reported: MutableSet<String>) {
    dropped ?: return
    val now = HashSet<String>()
    for (i in ms.indices) {
        val path = info[i].path.ifEmpty { continue }
        now += path
        // Recheck 22 slice 8 (Grace #566 row 460): a dropped path stays in the map even when it hides 0 leaves (an empty
        // list or container), so "dropped" is decided by the path being present, not by its count.
        if (i !in visible) { val drop = info[i].leaves; if (dropped[path] != drop) dropped[path] = drop }
        else dropped.remove(path)
    }
    // Recheck 21 slice 4: a path this container reported before but no longer holds (removed content) is cleared, so it
    // doesn't keep the dropped-rows note. Only this container's own paths, so nested or sibling containers keep theirs.
    for (path in reported) if (path !in now) {
        dropped.remove(path)
        // A list records its hidden rows under `<path>.rows`; that entry goes when the list itself goes.
        dropped.keys.filter { it.startsWith("$path.") }.forEach(dropped::remove)
    }
    reported.clear()
    reported += now
}

/** Recheck 22 slice 8 (row 461): shared between the home screen and its page grids (see [RestingCells]). */
internal class RestingCellsHolder {
    var bannerSlotPx by androidx.compose.runtime.mutableIntStateOf(0)
    var cells by androidx.compose.runtime.mutableStateOf<RestingCells?>(null)
}
internal val LocalRestingCellsHolder = compositionLocalOf<RestingCellsHolder?> { null }
