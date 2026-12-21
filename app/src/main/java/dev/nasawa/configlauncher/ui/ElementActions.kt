package dev.nasawa.configlauncher.ui

import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.nasawa.configlauncher.R
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.WidgetStack
import dev.nasawa.configlauncher.model.Edit
import dev.nasawa.configlauncher.model.ElementEdits
import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * #303 NW-6 ux.md §16.7.1: `Remove from home` + Undo for a grid element, with the device-local hold.
 *
 * Order matters: every [Hold] is taken **before** the Remove write (the engine settles bindings and consent inside
 * that write, and an unheld record is GC'd at once). A failed Remove gives the holds straight back. An Undo puts them
 * back only once its write keeps the restore ([keep]'s `onKept`, inside the write path before the write and its
 * settle). #314 review: applying in memory isn't enough. A merge onto a file where the agent already re-added the id
 * skips the restore, and restoring then would hand the old binding to the agent's element. An Undo that writes nothing
 * releases nothing: the window's end ([release]) does.
 */
class ElementUndo(
    private val config: () -> LauncherConfig,
    private val edit: suspend (Edit) -> Boolean,
    private val holds: List<Hold>,
    /**
     * Apply [Edit] and wait for its write: true only when the file kept it; `onKept` runs before that write, and
     * `onUnkept` when that write then failed (the next one decides again; [ConfigEngine.editKept]).
     */
    private val keep: suspend (Edit, () -> Unit, () -> Unit) -> Boolean = { e, onKept, _ -> edit(e).also { if (it) onKept() } },
) {
    /** Device-local state kept per element id ([dev.nasawa.configlauncher.hosted.WidgetBindings], consent). */
    interface Hold {
        fun hold(id: String): Boolean; fun restore(id: String); fun release(id: String)
        /** #502 review: which hold of [id] this is (0 = none). */
        fun holdToken(id: String): Long = 0L   // 0: this store has no tokens
        /** #502 review: [release] only if [id]'s current hold is the one with [token]; the default ignores the token. */
        fun release(id: String, token: Long) { if (token != -1L) release(id) }
        /** #314 GO follow-up: undo [restore] after its write failed (aside again, still held). */
        fun setAside(id: String)
    }

    /** [tokens]: each hold's token at this removal (#502 review); [memberTokens] holds per-member tokens for a widgetStack (#474 S2). */
    data class Removed(
        val id: String,
        val element: JsonObject,
        val index: Int,
        val tokens: List<Long> = emptyList(),
        val memberTokens: Map<String, List<Long>> = emptyMap(),
    )

    /** #474 S2 (WS-10): a single member removed from a widgetStack (if [deletedStack] is non-null, removing the last member deleted the stack). */
    data class RemovedMember(
        val stackId: String,
        val memberId: String,
        val member: JsonObject,
        val memberIndex: Int,
        val tokens: List<Long> = emptyList(),
        val deletedStack: Removed? = null,
    )

    sealed interface Undone {
        /** Back in its old cells (no message). */
        data object Same : Undone
        /** Back on [pageId] at another spot (`undo_element_moved`). */
        data class Moved(val pageId: String) : Undone
        data object Back : Undone
        data object NoRoom : Undone
    }

    sealed interface MemberUndone {
        data object Restored : MemberUndone
        data object Back : MemberUndone
        data object Unavailable : MemberUndone
    }

    private fun holdAll(id: String): List<Long> = holds.map { if (it.hold(id)) it.holdToken(id) else -1L }
    private fun restoreAll(id: String) = holds.forEach { it.restore(id) }
    private fun setAsideAll(id: String) = holds.forEach { it.setAside(id) }
    private fun releaseAll(id: String, tokens: List<Long>) =
        holds.forEachIndexed { i, h -> if (tokens.isEmpty()) h.release(id) else h.release(id, tokens[i]) }

    suspend fun remove(id: String): Removed? {
        val c = config()
        val i = ElementEdits.index(c, id).takeIf { it >= 0 } ?: return null
        val el = c.elements!![i]
        val tokens = holdAll(id)
        val memberTokens = WidgetStack.memberIds(el).associateWith(::holdAll)
        if (!edit(Edit.RemoveElement(id))) {
            restoreAll(id); memberTokens.keys.forEach(::restoreAll)
            return null
        }
        return Removed(id, el, i, tokens, memberTokens)
    }

    /** Undo at tap time against the file as it is now (#469 item 4): a reload does not close the snackbar, and this
     *  checks the reloaded model. An id already present is [Undone.Back] and writes nothing; otherwise the normal restore
     *  path (same cells, else a free rectangle, else no room) runs into that model and never rewrites other items. */
    suspend fun undo(r: Removed): Undone {
        val plan = ElementEdits.restorePlan(config(), r.element)
        if (!(plan is ElementEdits.Plan.Same || plan is ElementEdits.Plan.Moved)) return outcome(plan)
        val memberIds = r.memberTokens.keys.ifEmpty { WidgetStack.memberIds(r.element) }
        // #314 GO follow-up: a failed write after onKept sets the holds aside again, so a Retry that the merge skips
        // (the agent re-added the id meanwhile) never leaves the old binding with the agent's element.
        val kept = keep(
            Edit.RestoreElement(r.element, r.index),
            { restoreAll(r.id); memberIds.forEach(::restoreAll) },
            { setAsideAll(r.id); memberIds.forEach(::setAsideAll) },
        )
        // Skipped (here or by the merge at write time): say why from what the file holds now; the holds stay set aside.
        if (!kept) return outcome(ElementEdits.restorePlan(config(), r.element))
        return if (plan is ElementEdits.Plan.Moved) Undone.Moved(plan.pageId) else Undone.Same
    }

    fun release(r: Removed) {
        releaseAll(r.id, r.tokens)
        r.memberTokens.forEach { (mid, t) -> releaseAll(mid, t) }
    }

    /** #474 S2 (WS-10): remove [memberId] from widgetStack [stackId], holding its device-local binding/approval for Undo. */
    suspend fun removeMember(stackId: String, memberId: String): RemovedMember? {
        val c = config()
        val stackIndex = ElementEdits.index(c, stackId).takeIf { it >= 0 } ?: return null
        val stackEl = c.elements!![stackIndex]
        val members = (stackEl["members"] as? kotlinx.serialization.json.JsonArray) ?: return null
        val memberIndex = members.indexOfFirst { ((it as? JsonObject)?.get("id") as? JsonPrimitive)?.content == memberId }
        if (memberIndex < 0) return null
        val memberEl = members[memberIndex] as JsonObject
        val tokens = holdAll(memberId)
        val stackTokens = if (members.size == 1) holdAll(stackId) else emptyList()
        if (!edit(Edit.RemoveStackMember(stackId, memberId))) {
            restoreAll(memberId)
            if (stackTokens.isNotEmpty()) restoreAll(stackId)
            return null
        }
        val deletedStack = if (members.size == 1) Removed(stackId, stackEl, stackIndex, stackTokens, mapOf(memberId to tokens)) else null
        return RemovedMember(stackId, memberId, memberEl, memberIndex, tokens, deletedStack)
    }

    /** #474 S2 (WS-10): Undo [removeMember], putting the member back at its index with its binding and approval. */
    suspend fun undoMember(r: RemovedMember): MemberUndone {
        r.deletedStack?.let { ds ->
            return when (undo(ds)) {
                Undone.Same, is Undone.Moved -> MemberUndone.Restored
                Undone.Back -> MemberUndone.Back
                Undone.NoRoom -> MemberUndone.Unavailable
            }
        }
        return when (ElementEdits.restoreMemberPlan(config(), r.stackId, r.member)) {
            ElementEdits.MemberPlan.Back -> MemberUndone.Back
            ElementEdits.MemberPlan.StackGone, ElementEdits.MemberPlan.Full -> MemberUndone.Unavailable
            ElementEdits.MemberPlan.Ok -> {
                val kept = keep(
                    Edit.RestoreStackMember(r.stackId, r.member, r.memberIndex),
                    { restoreAll(r.memberId) },
                    { setAsideAll(r.memberId) },
                )
                if (kept) MemberUndone.Restored
                else when (ElementEdits.restoreMemberPlan(config(), r.stackId, r.member)) {
                    ElementEdits.MemberPlan.Back -> MemberUndone.Back
                    else -> MemberUndone.Unavailable
                }
            }
        }
    }

    fun releaseMember(r: RemovedMember) {
        r.deletedStack?.let { release(it); return }
        releaseAll(r.memberId, r.tokens)
    }

    companion object {
        /**
         * #314 GO follow-up: an Undo in flight waits for a write that can't happen yet: the save failed (B5, Retry) or
         * the file changed and B6 waits for `Use file` / `Keep mine`. The UI shows `undo_element_waiting` meanwhile.
         */
        fun waitsOn(s: dev.nasawa.configlauncher.store.LoadState) = s.conflict || s.issue is dev.nasawa.configlauncher.store.Issue.SaveFailed
    }

    private fun outcome(p: ElementEdits.Plan): Undone = if (p == ElementEdits.Plan.Back) Undone.Back else Undone.NoRoom
}

/** #303 names and limits for grid elements. */
object ElementInfo {
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** §17.2 name: the card's `title` or [fallback] (an appWidget's provider label), else the element id. */
    fun name(c: LauncherConfig, id: String, fallback: String? = null): String {
        val e = Elements.walk(c).firstOrNull { it.id == id }?.element ?: return fallback ?: id
        return e.str("title")?.takeIf { it.isNotBlank() }?.let(Labels::clean)
            ?: fallback?.takeIf { it.isNotBlank() }
            ?: (e["content"] as? JsonObject)?.str("label")?.takeIf { it.isNotBlank() }?.let(Labels::clean)
            ?: id
    }

    /** Size bounds for `Resize…` (before free cells): min and max `w`/`h`; a fixed axis has min == max == current. */
    data class Limits(val minW: Int, val maxW: Int, val minH: Int, val maxH: Int)

    /**
     * §16.4: an appWidget is bounded by its provider's min/max cells ([facts]; a provider that can't resize an axis
     * keeps it); a card by `minSpan` (else its smallest `layouts` key); both by the grid. Current sizes outside the
     * range stay reachable as the starting point.
     */
    fun limits(c: LauncherConfig, id: String, facts: dev.nasawa.configlauncher.hosted.HostedWidgets.Facts? = null): Limits? {
        val p = ElementEdits.element(c, id)?.let(Elements::placement) ?: return null
        val b = sizeBounds(c, id, facts) ?: return null
        val g = c.effectiveGrid
        val colsLeft = g.columns - p.x; val rowsLeft = g.rows - p.y
        // The steppers start at the current size, so it stays reachable even when it's outside the provider's range.
        val minW = minOf(b.minW, p.w); val minH = minOf(b.minH, p.h)
        val maxW = maxOf(b.maxW, p.w); val maxH = maxOf(b.maxH, p.h)
        return Limits(minW, maxW.coerceAtMost(maxOf(colsLeft, minW, p.w)), minH, maxH.coerceAtMost(maxOf(rowsLeft, minH, p.h)))
    }

    /**
     * #304: the same bounds before the element's position is taken into account (the grid size caps the max, not
     * the cells left of its anchor), for handles that can also grow toward the start or top.
     * dev1 fix: from the provider (`resizeMode`, min/max span) and the grid only, never the current size, so a widget
     * shrunk to 1 row keeps its vertical handles. Only an axis the provider can't resize is pinned to its size.
     */
    fun sizeBounds(c: LauncherConfig, id: String, facts: dev.nasawa.configlauncher.hosted.HostedWidgets.Facts? = null): Limits? {
        val e = ElementEdits.element(c, id) ?: return null
        val p = Elements.placement(e) ?: return null
        val g = c.effectiveGrid
        val colsLeft = g.columns; val rowsLeft = g.rows
        var minW = 1; var minH = 1; var maxW = colsLeft; var maxH = rowsLeft
        if (e.str("type") == "appWidget") {
            facts?.minW?.let { minW = it }; facts?.minH?.let { minH = it }
            facts?.maxW?.let { maxW = minOf(maxW, it) }; facts?.maxH?.let { maxH = minOf(maxH, it) }
            if (facts?.resizeW == false) { minW = p.w; maxW = p.w }
            if (facts?.resizeH == false) { minH = p.h; maxH = p.h }
        } else {
            val span = e["minSpan"] as? JsonObject
            fun int(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.content?.toIntOrNull()
            val keys = (e["layouts"] as? JsonObject)?.keys.orEmpty().mapNotNull { k ->
                k.split('x').takeIf { it.size == 2 }?.let { (a, b) -> a.toIntOrNull()?.let { w -> b.toIntOrNull()?.let { h -> w to h } } }
            }
            minW = int(span, "w") ?: keys.minOfOrNull { it.first } ?: 1
            minH = int(span, "h") ?: keys.minOfOrNull { it.second } ?: 1
        }
        minW = minW.coerceIn(1, maxOf(1, colsLeft)); minH = minH.coerceIn(1, maxOf(1, rowsLeft))
        maxW = maxW.coerceAtMost(colsLeft).coerceAtLeast(minW)
        maxH = maxH.coerceAtMost(rowsLeft).coerceAtLeast(minH)
        return Limits(minW, maxW, minH, maxH)
    }

    /** §16.7.2: a page offers a spot when some top-left cell fits the element's `w`×`h` there (itself ignored). */
    fun pagesWithRoom(c: LauncherConfig, id: String): Set<String> {
        val p = ElementEdits.element(c, id)?.let(Elements::placement) ?: return emptySet()
        return c.pages.filter { ElementEdits.firstFree(c, it.id, p.w, p.h, ignore = id) != null }.map { it.id }.toSet()
    }
}

/**
 * §16.7.2 `Move to…` for a grid element: same picker as items; row and column pick the top-left cell. A page with no
 * room is listed but disabled (`No room`); `Move` is disabled where the rectangle doesn't fit.
 */
@Composable
fun ElementMoveDialog(name: String, c: LauncherConfig, id: String, onMove: (String, Int, Int) -> Unit, onDismiss: () -> Unit) {
    val p = remember(id) { ElementEdits.element(c, id)?.let(Elements::placement) }
    val pageIds = c.pages.map { it.id }
    if (p == null || pageIds.isEmpty()) { LaunchedEffect(Unit) { onDismiss() }; return }
    val room = remember(c, id) { ElementInfo.pagesWithRoom(c, id) }
    val g = c.effectiveGrid
    var page by remember { mutableIntStateOf(pageIds.indexOf(p.page).coerceAtLeast(0)) }
    var x by remember { mutableIntStateOf(p.x) }
    var y by remember { mutableIntStateOf(p.y) }
    val pageId = pageIds[page]
    val hasRoom = pageId in room
    val ok = hasRoom && ElementEdits.fits(c, pageId, x, y, p.w, p.h, ignore = id) && !(pageId == p.page && x == p.x && y == p.y)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.move_to_title, name)) },
        text = {
            Column {
                val pageLabel = if (hasRoom) ResourceLocale.string(androidx.compose.ui.platform.LocalContext.current, R.string.move_to_page, page + 1, pageIds.size)
                    else ResourceLocale.string(androidx.compose.ui.platform.LocalContext.current, R.string.move_to_page, page + 1, pageIds.size) + ", " + stringResource(R.string.move_element_no_room)
                StepperRow(pageLabel, page, 0, pageIds.size - 1) { page = it }
                StepperRow(localString(R.string.move_to_row, y + 1), y, 0, g.rows - p.h, enabled = hasRoom) { y = it }
                StepperRow(localString(R.string.move_to_column, x + 1), x, 0, g.columns - p.w, enabled = hasRoom) { x = it }
            }
        },
        confirmButton = { TextButton({ onMove(pageId, x, y) }, enabled = ok) { Text(stringResource(R.string.move_to_confirm)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** §16.4 `Resize…`: Width and Height steppers (`Width, 2 of 4`), bounded by [limits] and free cells; `Done` writes once. */
@Composable
fun ElementResizeDialog(name: String, c: LauncherConfig, id: String, limits: ElementInfo.Limits, onDone: (Int, Int) -> Unit, onDismiss: () -> Unit) {
    val p = remember(id) { ElementEdits.element(c, id)?.let(Elements::placement) }
    if (p == null) { LaunchedEffect(Unit) { onDismiss() }; return }
    var w by remember { mutableIntStateOf(p.w) }
    var h by remember { mutableIntStateOf(p.h) }
    // Free cells: the largest size the element can grow to in place, for the other axis as it is now.
    val maxW = minOf(limits.maxW, ElementEdits.maxFree(c, id, horizontal = true, other = h)).coerceAtLeast(w)
    val maxH = minOf(limits.maxH, ElementEdits.maxFree(c, id, horizontal = false, other = w)).coerceAtLeast(h)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.resize_title, name)) },
        text = {
            Column {
                StepperRow(localString(R.string.resize_width, w, maxW), w, limits.minW, maxW) { w = it }
                StepperRow(localString(R.string.resize_height, h, maxH), h, limits.minH, maxH) { h = it }
                Text(localString(R.string.resize_range, limits.minW, limits.minH, limits.maxW, limits.maxH),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ onDone(w, h) }) { Text(stringResource(R.string.resize_done)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun StepperRow(label: String, value: Int, min: Int, max: Int, enabled: Boolean = true, set: (Int) -> Unit) {
    val less = stringResource(R.string.a11y_decrease, label); val more = stringResource(R.string.a11y_increase, label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton({ set((value - 1).coerceAtLeast(min)) }, Modifier.semantics { contentDescription = less }, enabled = enabled && value > min) { Text("−") }
        Text(label, Modifier.weight(1f))
        TextButton({ set((value + 1).coerceAtMost(max)) }, Modifier.semantics { contentDescription = more }, enabled = enabled && value < max) { Text("+") }
    }
}

/** #303: which §16.7.3 row an element's TalkBack actions follow. */
enum class ElementKind { APP_WIDGET, LIVE_CARD, CONSENT_TILE }

/** §16.7.3 TalkBack custom actions after the element's own first one (Review / Permissions), in order. */
enum class ElementAction { RESIZE, MOVE_TO, REMOVE }

object ElementActionList {
    fun of(kind: ElementKind): List<ElementAction> = when (kind) {
        ElementKind.APP_WIDGET, ElementKind.LIVE_CARD -> listOf(ElementAction.RESIZE, ElementAction.MOVE_TO, ElementAction.REMOVE)
        ElementKind.CONSENT_TILE -> listOf(ElementAction.MOVE_TO, ElementAction.REMOVE)
    }

    /** Cells moved by a drag of ([dxPx], [dyPx]): nearest whole cells; in RTL a drag to the right lowers `x`. */
    fun cellDelta(dxPx: Float, dyPx: Float, cellWPx: Float, cellHPx: Float, rtl: Boolean): Pair<Int, Int> {
        if (cellWPx <= 0f || cellHPx <= 0f) return 0 to 0
        val dx = kotlin.math.round(dxPx / cellWPx).toInt()
        return (if (rtl) -dx else dx) to kotlin.math.round(dyPx / cellHPx).toInt()
    }
}

/**
 * #303 §16.7.2 edit-mode drag of a span: long-press then drag; the outline follows in whole cells (white where the
 * rectangle is free, red where it isn't); release on a free spot → [onDrop] (one write); anywhere else → no write.
 * A long-press released without moving opens the sheet ([onLong]); a drag back to its own cell does nothing (dev1).
 * One buzz per new cell. No semantics: TalkBack uses `Move to…`.
 * [selected] draws the §16.4 white 24 % frame (the picked widget; handles are NW-8, #304).
 *
 * #344: with [drag], the drag feeds the same 600 ms edge hold as a lifted tile ([DragController.elementStart]), so
 * holding at the window edge turns the page (and adds one past the last). The target cell is the one under the finger
 * on the page shown at the time ([DragController.currentPageId]), so [canDrop] and [onDrop] get that page's id; when
 * it isn't this element's own page, that page draws the outline ([ElementDropPreview]).
 */
@Composable
fun ElementDragTarget(
    p: Elements.Placement, cellW: androidx.compose.ui.unit.Dp, cellH: androidx.compose.ui.unit.Dp,
    baseX: androidx.compose.ui.unit.Dp, baseY: androidx.compose.ui.unit.Dp, rtl: Boolean, selected: Boolean,
    canDrop: (String, Int, Int) -> Boolean, onDrop: (String, Int, Int) -> Unit, onLong: () -> Unit, onTap: () -> Unit = {},
    /** dev1 fix: one buzz per new cell ([Haptics.cellTick]); tests pass a counter. */
    onTick: (() -> Unit)? = null,
    /** #344: the element's id and the home screen's drag controller (edge page turns); null = this page only. */
    id: String? = null, drag: DragController? = null,
) {
    var dragOffset by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    val view = androidx.compose.ui.platform.LocalView.current
    val tick by rememberUpdatedState(onTick ?: { Haptics.cellTick(view) })
    // #281's drag-start buzz, as for app tiles (LONG_PRESS, default flags: the system setting decides).
    val slop = androidx.compose.ui.platform.LocalViewConfiguration.current.touchSlop
    val density = androidx.compose.ui.platform.LocalDensity.current
    val cwPx = with(density) { cellW.toPx() }; val chPx = with(density) { cellH.toPx() }
    val drop by rememberUpdatedState(onDrop); val long by rememberUpdatedState(onLong); val can by rememberUpdatedState(canDrop)
    val tap by rememberUpdatedState(onTap)
    val dragC by rememberUpdatedState(drag)
    /** The page a drop would land on now: the one shown ([drag]), else this element's own. */
    fun pageNow() = dragC?.currentPageId ?: p.page
    val target = dragOffset?.let { (dx, dy) -> ElementActionList.cellDelta(dx, dy, cwPx, chPx, rtl).let { (a, b) -> (p.x + a) to (p.y + b) } }
    val frame = Modifier.offset(baseX + cellW * p.x, baseY + cellH * p.y).size(cellW * p.w, cellH * p.h)
    var originInRoot by remember { mutableStateOf(Offset.Zero) }
    androidx.compose.foundation.layout.Box(frame
        .onGloballyPositioned { originInRoot = it.positionInRoot() }
        // #304: a tap selects (the frame and handles are drawn by ResizeFrame).
        .pointerInput(Unit) { detectTapGestures(onTap = { tap() }) }
        .pointerInput(p) {
            // dev1 fix (c): only a long-press that never really moved opens the sheet; a drag that comes back to
            // its own cell is a cancelled move (no menu, no write).
            var moved = false
            var cell = 0 to 0
            var startInRoot = Offset.Zero // the finger at pickup, root px (the page may scroll away under it: #344)
            fun finger() = dragOffset?.let { (x, y) -> startInRoot + Offset(x, y) } ?: startInRoot
            detectDragGesturesAfterLongPress(
                onDragStart = { at ->
                    dragOffset = 0f to 0f; moved = false; cell = 0 to 0
                    startInRoot = originInRoot + at
                    Haptics.beginGesture()
                    Haptics.longPress(view)
                    if (id != null) dragC?.elementStart(id, startInRoot)
                },
                onDrag = { ch, d ->
                    ch.consume()
                    val n = dragOffset?.let { (x, y) -> (x + d.x) to (y + d.y) } ?: return@detectDragGesturesAfterLongPress
                    dragOffset = n
                    if (kotlin.math.hypot(n.first, n.second) > slop) moved = true
                    val c = ElementActionList.cellDelta(n.first, n.second, cwPx, chPx, rtl)
                    if (c != cell) { cell = c; tick() }
                    dragC?.elementMove(finger())
                },
                onDragEnd = {
                    val t = dragOffset?.let { (dx, dy) -> ElementActionList.cellDelta(dx, dy, cwPx, chPx, rtl) }
                    val page = pageNow()
                    dragOffset = null
                    if (id != null) dragC?.elementEnd(id)
                    when {
                        t == null -> Haptics.beginGesture()
                        t == (0 to 0) && page == p.page -> if (!moved) long() else Haptics.beginGesture()
                        can(page, p.x + t.first, p.y + t.second) -> { drop(page, p.x + t.first, p.y + t.second); Haptics.beginGesture() }
                        else -> Haptics.beginGesture()
                    }
                },
                onDragCancel = { dragOffset = null; if (id != null) dragC?.elementEnd(id); Haptics.beginGesture() },
            )
        })
    // The outline: here while the drop would land on this page; on the page shown otherwise (#344).
    val page = pageNow()
    val preview = target?.let { (tx, ty) -> DragController.ElementPreview(id ?: "", page, tx, ty, p.w, p.h,
        ((tx to ty) == (p.x to p.y) && page == p.page) || canDrop(page, tx, ty)) }
    if (drag != null && id != null) androidx.compose.runtime.SideEffect { if (drag.elementDragging == id) drag.elementPreview = preview }
    if (preview != null && preview.pageId == p.page) ElementOutline(preview, cellW, cellH, baseX, baseY)
}

/** #303 / #344: the white (free) or red (taken) outline where a dragged element would land. */
@Composable
internal fun ElementOutline(t: DragController.ElementPreview, cellW: androidx.compose.ui.unit.Dp, cellH: androidx.compose.ui.unit.Dp,
                            baseX: androidx.compose.ui.unit.Dp, baseY: androidx.compose.ui.unit.Dp) {
    androidx.compose.foundation.layout.Box(Modifier.offset(baseX + cellW * t.x, baseY + cellH * t.y).size(cellW * t.w, cellH * t.h)
        .testTag(if (t.ok) ElementOutlineTags.FREE else ElementOutlineTags.TAKEN) // tests only: no label, TalkBack skips it
        .border(2.dp, if (t.ok) androidx.compose.ui.graphics.Color(0xCCFFFFFF) else androidx.compose.ui.graphics.Color(0xFFE53935),
            androidx.compose.foundation.shape.RoundedCornerShape(12.dp)))
}

/** Test tags on [ElementOutline]: white (the drop fits) or red (taken). */
internal object ElementOutlineTags { const val FREE = "elementOutline-free"; const val TAKEN = "elementOutline-taken" }

/** #344: on the page shown, the outline of an element dragged here from another page (edge page turn). */
@Composable
internal fun ElementDropPreview(drag: DragController, pageId: String, ownIds: Set<String>, cellW: androidx.compose.ui.unit.Dp,
                                cellH: androidx.compose.ui.unit.Dp, baseX: androidx.compose.ui.unit.Dp, baseY: androidx.compose.ui.unit.Dp) {
    val t = drag.elementPreview ?: return
    if (t.pageId == pageId && t.id !in ownIds && drag.elementDragging == t.id) ElementOutline(t, cellW, cellH, baseX, baseY)
}

/**
 * #303 §16.7.1: the `Removed "<name>" from home.` snackbar's Undo window. It lasts as long as the snackbar is on screen
 * (#489: no timer of its own; the snackbar's pausable timeout, ✕, a newer snackbar or home going away end it), and the
 * binding is released once, unless an Undo succeeded.
 */
class ElementSnack(val removed: ElementUndo.Removed, val name: String, val text: String) {
    @Volatile var restored = false; private set
    private var undoing = false
    private var windowOver = false
    private var released = false

    /** True once: release now if nothing keeps the binding (not restored, no Undo waiting for its write, not released before). */
    private fun claim(): Boolean = (!restored && !undoing && !released).also { if (it) released = true }

    /** The window ended (timeout, ✕, replaced, gone): true = release now. Not while an Undo waits for its write ([endUndo] does). */
    @Synchronized fun windowEnded(): Boolean { windowOver = true; return claim() }
    /** Undo was pressed: the snackbar is gone from now on, so the window is over whatever the Undo does ([endUndo] releases if it fails). */
    @Synchronized fun beginUndo() { undoing = true; windowOver = true }
    /** The Undo finished ([ok] = restored). True = the window already ended meanwhile, so release now. */
    @Synchronized fun endUndo(ok: Boolean): Boolean { undoing = false; if (ok) restored = true; return windowOver && claim() }

    companion object {
        const val BASE_MS = 10_000L
        /** 10 s, or the user's accessibility "Time to take action" when that's longer. */
        fun windowMs(ctx: android.content.Context): Long {
            val am = ctx.getSystemService(android.view.accessibility.AccessibilityManager::class.java) ?: return BASE_MS
            val flags = android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT or android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS
            return maxOf(BASE_MS, am.getRecommendedTimeoutMillis(BASE_MS.toInt(), flags).toLong())
        }
    }
}

/** A 4 s note with no action (`undo_element_moved`, `move_element_taken`, …); a new instance each time, so it restarts. */
class ElementNote(val text: String)

@Composable
internal fun MemberUndoSnackbar(key: Any, text: String, windowMs: Long, onUndo: () -> Unit, onDismiss: () -> Unit, tab: HomeTab? = null) {
    val focus = UndoSnackTimeout(tab, key, windowMs, onDismiss)
    val undo = stringResource(R.string.merge_undo)
    androidx.compose.material3.Snackbar(
        Modifier.padding(8.dp).undoSnackContainer(),
        action = { TextButton(onUndo, focus.button(tab, undo = true), colors = snackbarActionColors()) { Text(undo) } },
        dismissAction = { TextButton(onDismiss, focus.button(tab, undo = false), colors = snackbarActionColors()) { Text("✕") } },
    ) {
        Text(text, Modifier.testTag(UNDO_SNACK_TAG).semantics {
            liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite
            customActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction(undo) { onUndo(); true })
        })
    }
}

@Composable
internal fun ElementUndoSnackbar(u: ElementSnack, windowMs: Long, onUndo: () -> Unit, onDismiss: () -> Unit, tab: HomeTab? = null) {
    // #448: a Tab stop after the dock; the timeout pauses while focus is on Undo or ✕.
    val focus = UndoSnackTimeout(tab, u, windowMs, onDismiss)
    val undo = stringResource(R.string.merge_undo)
    androidx.compose.material3.Snackbar(
        // #490: not one merged node. A merged snackbar made the message the parent of Undo and ×, and TalkBack follows the swipe
        // links between siblings only, so it fell back to the layout's child order (× before Undo, in a swipe and in the
        // announcement). Like the icon snackbar (UndoSnackbar), the message, Undo and × are siblings, ordered by the group around them.
        Modifier.padding(8.dp).undoSnackContainer(),
        action = { TextButton(onUndo, focus.button(tab, undo = true), colors = snackbarActionColors()) { Text(undo) } },
        dismissAction = { TextButton(onDismiss, focus.button(tab, undo = false), colors = snackbarActionColors()) { Text("✕") } },
    ) {
        // §16.7.1: Undo is also a TalkBack custom action, and the message is the polite live region (it announces just the message).
        // #314 review nit 1: both are on the message's own node, so the text TalkBack and uiautomator see carries them.
        Text(u.text, Modifier.testTag(UNDO_SNACK_TAG).semantics {
            liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite
            customActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction(undo) { onUndo(); true })
        })
    }
}

/** #489 test hook: called with the element id each time an Undo window ends and its held binding is released (once per removal). */
@androidx.annotation.VisibleForTesting
internal var elementWindowReleaseSeen: ((String) -> Unit)? = null

/**
 * #449 test hook: when true, the next element Remove is treated as a failed write and changes nothing, so the item
 * stays on home. Always false outside tests.
 */
@androidx.annotation.VisibleForTesting
internal object ElementRemoveFailure {
    @androidx.annotation.VisibleForTesting
    var failNext = false
}
