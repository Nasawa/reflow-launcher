package dev.nasawa.configlauncher.ui

import android.view.View

/**
 * #509 / #510: the exact Compose focus target that has keyboard focus, so a banner touch can give focus back to that same
 * control (a card's Reload data or Open button, say) and not only to a stop that has a [androidx.compose.ui.focus.FocusRequester].
 * The focus owner, its listeners and the focus target nodes are Kotlin-internal to Compose, so they are read by reflection,
 * as [semanticsId] already reads layout nodes. Every call fails soft (null / false) if a Compose version changes them.
 */
internal object ComposeFocusAccess {
    private fun owner(view: View?): Any? =
        if (view == null || view.javaClass.name != "androidx.compose.ui.platform.AndroidComposeView") null
        else runCatching { view.javaClass.getMethod("getFocusOwner").invoke(view) }.getOrNull()

    fun isComposeView(view: View?) = owner(view) != null

    /** The focus target node that has focus in [composeView], or null when nothing in it has focus. */
    fun activeNode(composeView: View?): Any? {
        val o = owner(composeView) ?: return null
        return runCatching { o.javaClass.getMethod("getActiveFocusTargetNode").invoke(o) }.getOrNull()
    }

    /** Follow every Compose focus change in [composeView]: (previous target, new target), either may be null. */
    fun listen(composeView: View, onChange: (Any?, Any?) -> Unit): Boolean {
        val o = owner(composeView) ?: return false
        return runCatching {
            val list = o.javaClass.getMethod("getListeners").invoke(o)!!
            val type = Class.forName("androidx.compose.ui.focus.FocusListener")
            val proxy = java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { p, m, args ->
                when (m.name) {
                    "onFocusChanged" -> { onChange(args?.getOrNull(0), args?.getOrNull(1)); null }
                    "hashCode" -> System.identityHashCode(p)
                    "equals" -> p === args?.getOrNull(0)
                    "toString" -> "ComposeFocusAccess.listener"
                    else -> null
                }
            }
            list.javaClass.getMethod("add", Any::class.java).invoke(list, proxy)
            true
        }.getOrDefault(false)
    }

    fun isAttached(node: Any?): Boolean =
        node != null && runCatching { node.javaClass.getMethod("isAttached").invoke(node) as Boolean }.getOrDefault(false)

    /** Ask for focus on [node] itself. */
    fun requestFocus(node: Any?): Boolean =
        node != null && runCatching { node.javaClass.getMethod("requestFocus").invoke(node) as Boolean }.getOrDefault(false)

    private val requireLayoutNode: java.lang.reflect.Method? by lazy {
        runCatching {
            Class.forName("androidx.compose.ui.node.DelegatableNodeKt")
                .getMethod("requireLayoutNode", Class.forName("androidx.compose.ui.node.DelegatableNode"))
        }.getOrNull()
    }

    private fun layoutOf(node: Any?): Any? = node?.let { n -> runCatching { requireLayoutNode?.invoke(null, n) }.getOrNull() }

    private fun semanticsId(layout: Any?): Int =
        layout?.let { runCatching { it.javaClass.getMethod("getSemanticsId").invoke(it) as Int }.getOrNull() } ?: -1

    private fun parent(layout: Any?): Any? = layout?.let { runCatching { it.javaClass.getMethod("getParent\$ui").invoke(it) }.getOrNull() }

    /** The semantics ids of [node]'s layout node and its ancestors, nearest first. */
    fun ancestorSemanticsIds(node: Any?): List<Int> {
        val out = mutableListOf<Int>()
        var l = layoutOf(node)
        var guard = 0
        while (l != null && guard++ < 200) { out += semanticsId(l); l = parent(l) }
        return out
    }

    /** True when [node] is in the subtree of the layout node whose semantics id is [id]. */
    fun isUnder(node: Any?, id: Int): Boolean = id >= 0 && id in ancestorSemanticsIds(node)
}
