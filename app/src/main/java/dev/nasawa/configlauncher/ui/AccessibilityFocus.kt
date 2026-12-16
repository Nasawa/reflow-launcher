package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull

/**
 * #428 / #518: TalkBack focus is requested with [AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS] on the Compose
 * semantics id of the node this modifier is attached to. Compose has no public API that gives a modifier node its
 * semantics id, so the node is found again, when focus is requested, through public API only:
 * - its host view, [androidx.compose.ui.node.requireView];
 * - its bounds in the window, [androidx.compose.ui.node.DelegatableNodeKt.requireLayoutCoordinates];
 * - the semantics tree of that view, through [RootForTest] (a public interface the Compose root view implements), whose
 *   [SemanticsNode.id] is the virtual view id the accessibility node provider uses.
 * The semantics node with the same bounds is the one this modifier sits on. When wrappers of the same size sit around it
 * (a card's traversal group outside, a plain layout inside), the one that is a TalkBack stop is taken: the node with a
 * label, text or actions of its own.
 */

/** The semantics node this modifier is attached to, while it is attached. */
internal class SemanticsIdHolder {
    /** -1 when the node is not attached (the callers test `id >= 0` for "still there"); otherwise attached. */
    /** Whether the node is attached (the callers test it for "still there"). Not a semantics id. */
    var attached: Boolean = false
    var view: View? = null
    internal var node: SemanticsIdNode? = null
}

internal fun Modifier.semanticsId(holder: SemanticsIdHolder): Modifier = this then SemanticsIdElement(holder)

private data class SemanticsIdElement(val holder: SemanticsIdHolder) : ModifierNodeElement<SemanticsIdNode>() {
    override fun create() = SemanticsIdNode(holder)
    override fun update(node: SemanticsIdNode) {
        if (node.holder !== holder) {
            if (node.holder.node === node) { node.holder.attached = false; node.holder.view = null; node.holder.node = null }
            node.holder = holder
            if (node.isAttached) node.capture()
        }
    }
    override fun InspectorInfo.inspectableProperties() { name = "semanticsId" }
}

/** Compose grows a clickable's touch bounds to 48 dp. */
private const val MIN_TOUCH_DP = 48f

internal class SemanticsIdNode(var holder: SemanticsIdHolder) : Modifier.Node() {
    override fun onAttach() { capture() }
    override fun onDetach() {
        // So a forgotten Approved-section row is not restored to a stale node (a silent no-op).
        if (holder.node === this) { holder.attached = false; holder.view = null; holder.node = null }
    }
    fun capture() {
        holder.attached = true
        holder.view = runCatching { requireView() }.getOrNull()
        holder.node = this
    }

    fun boundsInWindow(): Rect? = rectInWindow(touch = false)

    /** This node's touch bounds in the window: its layout bounds grown to the minimum touch target, as [SemanticsNode.touchBoundsInRoot]. */
    fun touchBoundsInWindow(): Rect? = rectInWindow(touch = true)

    private fun rectInWindow(touch: Boolean): Rect? {
        val c: LayoutCoordinates = runCatching { requireLayoutCoordinates() }.getOrNull()?.takeIf { it.isAttached } ?: return null
        val b = c.boundsInWindow()
        if (!touch) return b
        val min = androidx.compose.ui.unit.Dp(MIN_TOUCH_DP).toPx(c)
        val dx = ((min - b.width) / 2f).coerceAtLeast(0f)
        val dy = ((min - b.height) / 2f).coerceAtLeast(0f)
        return Rect(b.left - dx, b.top - dy, b.right + dx, b.bottom + dy)
    }
    private fun androidx.compose.ui.unit.Dp.toPx(c: LayoutCoordinates): Float = with(requireDensity()) { toPx() }
}

/** The semantics id of the node [holder] is attached to, or -1. */
internal fun semanticsIdOf(holder: SemanticsIdHolder): Int {
    val node = holder.node ?: return -1
    if (!holder.attached || !node.isAttached) return -1
    val view = holder.view ?: return -1
    val owner = (view as? RootForTest)?.semanticsOwner ?: return -1
    val want = node.boundsInWindow() ?: return -1
    if (want.isEmpty) return -1
    // The unmerged tree lists every semantics node, including ones a merging parent hides from TalkBack's merged tree.
    return findByBounds(owner.unmergedRootSemanticsNode, want, node.touchBoundsInWindow())?.id ?: -1
}

private fun SemanticsNode.sameBounds(want: Rect): Boolean = same(boundsInWindow, want)

private fun SemanticsNode.sameTouchBounds(want: Rect, rootNode: SemanticsNode): Boolean {
    // Touch bounds are in the root's coordinates; the root's own bounds give its offset in the window.
    val rootBounds = rootNode.boundsInWindow
    val t = touchBoundsInRoot
    return same(Rect(t.left + rootBounds.left, t.top + rootBounds.top, t.right + rootBounds.left, t.bottom + rootBounds.top), want)
}

private fun SemanticsNode.exactBounds(want: Rect, touch: Rect?, rootNode: SemanticsNode): Boolean {
    fun eq(b: Rect, w: Rect) = b.left == w.left && b.top == w.top && b.right == w.right && b.bottom == w.bottom
    if (eq(boundsInWindow, want)) return true
    if (touch == null) return false
    val o = rootNode.boundsInWindow
    val t = touchBoundsInRoot
    return eq(Rect(t.left + o.left, t.top + o.top, t.right + o.left, t.bottom + o.top), touch)
}

private fun same(b: Rect, want: Rect): Boolean {
    return kotlin.math.abs(b.left - want.left) <= 1f && kotlin.math.abs(b.top - want.top) <= 1f &&
        kotlin.math.abs(b.right - want.right) <= 1f && kotlin.math.abs(b.bottom - want.bottom) <= 1f
}

/** A node TalkBack can stop on and speak: it has a label, text, a role's actions or is itself focusable. */
private fun SemanticsNode.isStop(): Boolean {
    val c = config
    return c.getOrNull(SemanticsProperties.ContentDescription) != null || c.getOrNull(SemanticsProperties.Text) != null ||
        c.getOrNull(SemanticsProperties.EditableText) != null || c.getOrNull(SemanticsActions.OnClick) != null ||
        c.getOrNull(SemanticsActions.OnLongClick) != null || c.getOrNull(SemanticsActions.CustomActions) != null ||
        c.getOrNull(SemanticsProperties.Focused) != null || c.isMergingSemanticsOfDescendants
}

private fun findByBounds(root: SemanticsNode, want: Rect, touch: Rect?): SemanticsNode? {
    val matches = ArrayList<SemanticsNode>()
    fun walk(n: SemanticsNode, hit: (SemanticsNode) -> Boolean) {
        if (hit(n)) matches += n
        n.children.forEach { walk(it, hit) }
    }
    walk(root) { it.sameBounds(want) }
    // A stop smaller than the minimum touch target (a top-bar button): its touch bounds are what the modifier's layout is.
    if (matches.isEmpty() && touch != null) walk(root) { it.sameTouchBounds(touch, root) }
    if (matches.size <= 1) return matches.firstOrNull()
    // Grace #521 nit 2: among several nodes with (nearly) the same bounds, an exact match wins over one within the 1 px
    // tolerance; among equals, the first TalkBack stop in tree order, else the first node in tree order.
    val pool = matches.filter { it.exactBounds(want, touch, root) }.ifEmpty { matches }
    return pool.firstOrNull { it.isStop() } ?: pool.first()
}

/** Request TalkBack accessibility focus on the Compose semantics node [holder] is attached to. */
internal fun requestAccessibilityFocus(holder: SemanticsIdHolder): Boolean {
    val view = holder.view ?: return false
    val semanticsId = semanticsIdOf(holder)
    if (semanticsId < 0) return false
    val provider = view.accessibilityNodeProvider ?: return false
    return provider.performAction(semanticsId, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
}
