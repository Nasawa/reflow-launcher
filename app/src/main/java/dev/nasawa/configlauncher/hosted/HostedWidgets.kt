package dev.nasawa.configlauncher.hosted

import dev.nasawa.configlauncher.config.AppWidget
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * #300 NW-3: what each shown `appWidget` element looks like on this phone (native-widgets.md §2.3–§2.4, ux.md §16.2,
 * §16.5). Pure: provider facts and bindings come in, tiles, status.json states and phone-only warnings come out.
 * Never rewrites `w`/`h`: an out-of-range size draws anyway, with a cue and a warning.
 */
object HostedWidgets {
    /** status.json `appWidgets` states (§2.4). Resolved states only; never the `appWidgetId`. */
    enum class State(val key: String) {
        BOUND("bound"), NEEDS_SETUP("needsSetup"), NEEDS_CONFIG("needsConfig"),
        NOT_INSTALLED("notInstalled"), UNSUPPORTED("unsupported"), FAILED("failed"),
    }

    /** A provider as this phone sees it, with its size limits in cells of the current main grid (null = unknown/none). */
    data class Facts(val label: String?, val minW: Int? = null, val minH: Int? = null, val maxW: Int? = null, val maxH: Int? = null,
                     /** #303: the provider resizes this axis (`resizeMode`); a fixed axis keeps its size in `Resize…`. */
                     val resizeW: Boolean = true, val resizeH: Boolean = true)

    /** Size problem for the §16.5 cue: [below] true = under the provider's minimum, else over its maximum. */
    data class Range(val below: Boolean, val limitW: Int, val limitH: Int)

    data class Tile(
        val id: String, val index: Int, val placement: Elements.Placement, val label: String?, val pkg: String, val cls: String,
        val profile: String, val state: State, val appWidgetId: Int?, val range: Range?,
        /** #301: `Tap to allow`, or icon and label only while a silent bind is pending. */
        val hint: BindFlow.Hint? = null,
        /** #474 S2: enclosing widgetStack id, or null for a top-level appWidget. */
        val stackId: String? = null,
        /** #474 S2: JSON path (`elements[i]` or `elements[i].members[j]`) for status.json warnings. */
        val path: String = "elements[$index]",
    )

    /** Provider lookup: (package, class, profile) → facts, or null when not installed on this phone. */
    fun interface Providers { fun facts(pkg: String, cls: String, profile: String): Facts? }

    /** Every shown `appWidget` (top-level and stack members, file order); [pageId] null = all pages. [failed] = element ids whose host view failed. */
    fun tiles(c: LauncherConfig, bindings: Map<String, WidgetBindings.Binding>, providers: Providers,
              failed: Set<String> = emptySet(), pageId: String? = null, hints: (id: String, pkg: String, cls: String) -> BindFlow.Hint? = { _, _, _ -> null }): List<Tile> =
        Elements.walk(c).mapNotNull { w ->
            if (!w.shown || Elements.typeOf(w.element) != AppWidget) return@mapNotNull null
            if ((w.stack?.get("enabled") as? JsonPrimitive)?.content == "false") return@mapNotNull null
            val e = w.element
            if ((e["enabled"] as? JsonPrimitive)?.content == "false") return@mapNotNull null
            val p = w.placement ?: return@mapNotNull null
            if (pageId != null && p.page != pageId) return@mapNotNull null
            val id = w.id
            val content = e["content"] as JsonObject
            val prov = content["provider"] as JsonObject
            val pkg = (prov["package"] as JsonPrimitive).content
            val cls = (prov["class"] as JsonPrimitive).content
            val profile = (content["profile"] as? JsonPrimitive)?.content ?: "personal"
            val label = (content["label"] as? JsonPrimitive)?.content
            val facts = if (profile == "personal") providers.facts(pkg, cls, profile) else null
            val b = bindings[id]?.takeIf { WidgetBindings.norm(it.provider) == WidgetBindings.norm(WidgetBindings.Provider(pkg, cls)) && it.profile == profile }
            val hint = if (b == null && profile == "personal" && facts != null) hints(id, pkg, cls) else null
            val state = when {
                profile != "personal" -> State.UNSUPPORTED   // D3: work widgets come later
                facts == null -> State.NOT_INSTALLED
                b == null -> if (hint == BindFlow.Hint.FINISH) State.NEEDS_CONFIG else State.NEEDS_SETUP
                b.state == WidgetBindings.State.NEEDS_CONFIG -> State.NEEDS_CONFIG
                b.state == WidgetBindings.State.FAILED || id in failed -> State.FAILED
                else -> State.BOUND
            }
            Tile(id, w.index, p, label ?: facts?.label, pkg, cls, profile, state, b?.appWidgetId?.takeIf { state == State.BOUND },
                facts?.let { range(p.w, p.h, it) }, hint?.takeIf { it != BindFlow.Hint.FINISH }, stackId = w.stackId, path = w.path)
        }

    fun range(w: Int, h: Int, f: Facts): Range? {
        val minW = f.minW ?: 1; val minH = f.minH ?: 1
        if (w < minW || h < minH) return Range(true, minW, minH)
        val maxW = f.maxW; val maxH = f.maxH
        if ((maxW != null && w > maxW) || (maxH != null && h > maxH)) return Range(false, maxOf(maxW ?: w, 1), maxOf(maxH ?: h, 1))
        return null
    }

    /** status.json `appWidgets`: element id → state key. */
    fun states(tiles: List<Tile>): Map<String, String> = tiles.associate { it.id to it.state.key }

    /** ux.md §16.5 phone-only warnings (validate.py can't know providers). */
    fun warnings(tiles: List<Tile>): List<String> = tiles.mapNotNull { t ->
        val r = t.range ?: return@mapNotNull null
        val size = "${t.placement.w}×${t.placement.h}"
        if (r.below) "${t.path}: size $size is below the provider's minimum ${r.limitW}×${r.limitH}. Shown at $size anyway."
        else "${t.path}: size $size is above the provider's maximum ${r.limitW}×${r.limitH}. Shown at $size anyway."
    }

    /** Cells a provider dimension (dp) needs on a grid whose cell is [cellDp] wide or tall. */
    fun cells(dp: Float, cellDp: Float): Int = if (cellDp <= 0f) 1 else maxOf(1, kotlin.math.ceil((dp - 0.5f) / cellDp).toInt())

    /** What Android reports for a provider's size, in dp (0 = unset), and its `targetCell*` (0 = unset; API 31+). */
    data class ProviderSize(val resizeW: Boolean, val resizeH: Boolean, val minWDp: Float, val minHDp: Float,
                            val minResizeWDp: Float = 0f, val minResizeHDp: Float = 0f,
                            val maxResizeWDp: Float = 0f, val maxResizeHDp: Float = 0f, val targetW: Int = 0, val targetH: Int = 0)

    /**
     * [s] in cells of [cw] × [ch] dp. The provider's max is the cells that fit in `maxResize*` ([cellsFit]), never
     * raised to the default or the min (#444, Archimedes): those limits are hard. A default above the max is clamped
     * at pick ([WidgetPlacement.defaultCells]); a later cell-size change does not rewrite the placement, and
     * [WidgetRuntime] does not re-warn from the new cells alone.
     */
    fun facts(label: String?, s: ProviderSize, cw: Float, ch: Float): Facts {
        val minW = cells(if (s.resizeW && s.minResizeWDp > 0f) s.minResizeWDp else s.minWDp, cw)
        val minH = cells(if (s.resizeH && s.minResizeHDp > 0f) s.minResizeHDp else s.minHDp, ch)
        val maxW = if (s.maxResizeWDp > 0f) cellsFit(s.maxResizeWDp, cw) else null
        val maxH = if (s.maxResizeHDp > 0f) cellsFit(s.maxResizeHDp, ch) else null
        return Facts(label, minW, minH, maxW, maxH, s.resizeW, s.resizeH)
    }

    /** Cells that fit in a maximum dimension (dp). */
    fun cellsFit(dp: Float, cellDp: Float): Int = if (cellDp <= 0f) 1 else maxOf(1, kotlin.math.floor((dp + 0.5f) / cellDp).toInt())
}

/** #300: what [dev.nasawa.configlauncher.store.ConfigEngine] adds to status.json for hosted widgets. */
interface AppWidgetStatus {
    fun states(c: LauncherConfig): Map<String, String>
    fun warnings(c: LauncherConfig): List<String>
}
