package dev.nasawa.configlauncher.ui

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo

/**
 * #428: TalkBack focus is requested with [AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS] on the Compose
 * semantics id of the secret row. Those ids and the owning [View] are not part of Compose's public modifier API
 * (`LayoutNode` and `requireLayoutNode` are Kotlin-internal), so this node reads them by reflection. Release builds
 * keep the method names in `proguard-rules.pro`.
 */

/** Semantics id of the node this modifier is attached to. */
internal class SemanticsIdHolder {
    var id: Int = -1
    var view: View? = null
}

internal fun Modifier.semanticsId(holder: SemanticsIdHolder): Modifier = this then SemanticsIdElement(holder)

private data class SemanticsIdElement(val holder: SemanticsIdHolder) : ModifierNodeElement<SemanticsIdNode>() {
    override fun create() = SemanticsIdNode(holder)
    override fun update(node: SemanticsIdNode) { node.holder = holder }
    override fun InspectorInfo.inspectableProperties() { name = "semanticsId" }
}

private class SemanticsIdNode(var holder: SemanticsIdHolder) : Modifier.Node() {
    override fun onAttach() { capture() }
    override fun onDetach() {
        // So a forgotten Approved-section row is not restored to a stale id (a silent no-op).
        holder.id = -1
        holder.view = null
    }
    private fun capture() {
        val layout = runCatching {
            val m = Class.forName("androidx.compose.ui.node.DelegatableNodeKt")
                .getMethod("requireLayoutNode", Class.forName("androidx.compose.ui.node.DelegatableNode"))
            m.invoke(null, this)
        }.getOrNull() ?: return
        val id = runCatching { layout.javaClass.getMethod("getSemanticsId").invoke(layout) as Int }.getOrNull() ?: return
        holder.id = id
        val owner = runCatching { layout.javaClass.getMethod("getOwner\$ui").invoke(layout) }.getOrNull()
        holder.view = owner as? View
    }
}

/** Request TalkBack accessibility focus on a Compose semantics node. */
internal fun requestAccessibilityFocus(view: View, semanticsId: Int): Boolean {
    if (semanticsId < 0) return false
    val provider = view.accessibilityNodeProvider ?: return false
    return provider.performAction(semanticsId, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
}

