package dev.nasawa.configlauncher.config

import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * #79 generic element plumbing (docs/design/title-bar.md §3, §6): root `elements[]`, `pages[].overrides`, and the
 * forward-compatibility rules that keep schemaVersion 1.
 *
 * - Every element has `id` (item ID pattern, unique file-wide), `type` and optional `requires` (feature level).
 * - An element whose `requires` is above [FEATURE_LEVEL], or whose `type` isn't in [types], is **skipped with a warning**:
 *   not validated further, not shown, kept verbatim on every write.
 * - A known type validates strictly (unknown keys are errors) through its [ElementType].
 *
 * Feature level 1 was the container release (no element type). Level 2 adds the title bar ([TitleBar]). Level 3 is
 * retired, never used (native-widgets.md §2.1: a level is fixed when its feature merges). Level 4 adds the dashboard
 * `card` ([Card], #137). Level 5 adds the hosted `appWidget` ([AppWidget], #298). Level 6 ([FL_CARDS_READOUT], #360)
 * adds the M1 readout keys on `card`. [FL_FETCH] (7, #366 RW-7 schema step) is the level for `net.fetch`, `secrets`,
 * `data.sources`, `auth` and `headers` on `card`. [FEATURE_LEVEL] is [FL_FETCH] from the level-7 bump (#370), after the fetch
 * runtime (RW-8 / #368), the scheduler (RW-9 / #369) and consent with the secret store (RW-10 / #370). A card with `requires`
 * above the advertised level is skipped with the usual "needs a newer version" warning and never shown. Tests pass a lower
 * or higher level to [skip], [warnings] or [ConfigCodec.decode] to exercise the rules. `windowOverrides` takes the next free number when it lands.
 */
object Elements {
    /** M1 readout keys on `card` (#360 RW-1). The next free integer when this merged. */
    const val FL_CARDS_READOUT = 6
    /** M2 keys on `card`: `net.fetch`, `data.sources`, `auth`, `headers` (reflow-widgets.md §3 C9, #366). Greater than [FL_CARDS_READOUT]. */
    const val FL_FETCH = 7
    /** #474 S1: `widgetStack` element (docs/design/widget-stacks.md §2). */
    const val FL_WIDGET_STACK = 8
    /** Advertised level of this release: widgetStack schema (#474 S1). */
    const val FEATURE_LEVEL = FL_WIDGET_STACK
    val TYPE = Regex("^[a-zA-Z][a-zA-Z0-9]{0,31}$")
    /** Grid-placement base block (docs/research/widgets.md §5.1). An element has these or `anchor`, never both. */
    val PLACEMENT = listOf("page", "x", "y", "w", "h")

    data class Placement(val page: String, val x: Int, val y: Int, val w: Int, val h: Int) {
        fun cells(): Set<Pair<Int, Int>> = (y until y + h).flatMap { cy -> (x until x + w).map { it to cy } }.toSet()
    }

    /** The element's grid placement, or null for an anchored (or malformed, already rejected) one. */
    fun placement(o: JsonObject): Placement? {
        fun i(k: String) = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
        return Placement(o.str("page") ?: return null, i("x") ?: return null, i("y") ?: return null, i("w") ?: return null, i("h") ?: return null)
    }

    /**
     * Stage 1 cell reservation: cells on [pageId] taken by grid-placed elements, **shown or skipped** (unknown type,
     * `requires` too high, `enabled: false`), so no edit, drop or merge puts an app there.
     */
    fun reserved(c: LauncherConfig, pageId: String): Set<Pair<Int, Int>> =
        c.elements.orEmpty().mapNotNull(::placement).filter { it.page == pageId }.flatMap { it.cells() }.toSet()

    /** Pages that hold a grid-placed element: never "empty", so leaving edit mode doesn't drop them. */
    fun pagesWithElements(c: LauncherConfig): Set<String> = c.elements.orEmpty().mapNotNull { placement(it)?.page }.toSet()

    /** One element type. [validate] runs only for elements this launcher can show (strict: unknown keys are errors). */
    interface ElementType {
        val name: String
        /** Feature level that introduced the type. */
        val level: Int
        fun validate(o: JsonObject, path: String, c: Validator.Checks)
        /** At most one shown element of this type per file. */
        val single: Boolean get() = false
        /** `pages[].overrides[<id>]` for an element of this type (enabled is already checked). */
        fun validateOverride(o: JsonObject, path: String, c: Validator.Checks) {}
        /** Load warnings for a shown, valid element (e.g. low contrast). */
        fun warnings(o: JsonObject, path: String): List<String> = emptyList()
        /** Feature-level-aware load warnings (used by container types such as [WidgetStack]). */
        fun warnings(o: JsonObject, path: String, featureLevel: Int): List<String> = warnings(o, path)
        /** #118: load warnings for `pages[].overrides[<id>]` ([ov]) of the shown element [base], at [path]. */
        fun overrideWarnings(base: JsonObject, ov: JsonObject, path: String): List<String> = emptyList()
        /** #137: a capability kind this launcher doesn't know: the element is skipped (cells kept) with a warning. */
        fun unknownCapability(o: JsonObject): String? = null
        /** Canonical key order for writing; default verbatim. */
        fun canonical(o: JsonObject): JsonObject = o
        /** Feature-level-aware canonical key order (keeps skipped members verbatim). */
        fun canonical(o: JsonObject, featureLevel: Int): JsonObject = canonical(o)
    }

    /** Known types by name. */
    val types: Map<String, ElementType> = listOf<ElementType>(TitleBar, Card, AppWidget, WidgetStack).associateBy { it.name }

    sealed interface Skip {
        data class UnknownType(val type: String) : Skip
        data class TooNew(val requires: Long) : Skip
        /** #137: a `capabilities[].kind` this launcher doesn't know (dynamic-widgets.md §4 "Enforcement"). */
        data class UnknownCapability(val kind: String) : Skip
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.requires() = (this["requires"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

    /** Why [o] is skipped, or null when this launcher shows it. `requires` is checked first (it says "update the app"). */
    fun skip(o: JsonObject, featureLevel: Int = FEATURE_LEVEL): Skip? {
        o.requires()?.let { if (it > featureLevel) return Skip.TooNew(it) }
        val type = o.str("type") ?: return null
        val t = types[type] ?: return Skip.UnknownType(type)
        if (t.level > featureLevel) return Skip.UnknownType(type)
        return t.unknownCapability(o)?.let { Skip.UnknownCapability(it) }
    }

    /** The known type for [o], if it is shown. */
    fun typeOf(o: JsonObject, featureLevel: Int = FEATURE_LEVEL): ElementType? =
        if (skip(o, featureLevel) == null) o.str("type")?.let { types[it] } else null

    /** Elements this launcher shows, in file order. */
    fun shown(c: LauncherConfig, featureLevel: Int = FEATURE_LEVEL): List<JsonObject> =
        c.elements.orEmpty().filter { skip(it, featureLevel) == null }

    /**
     * #474 S2 (docs/design/widget-stacks.md §3): one entry from [walk], representing either a top-level element
     * ([stackId] == null) or a member inside a `widgetStack` ([stackId] == the stack's id, [placement] == the stack's placement).
     * [shown] is true iff neither the enclosing stack nor this entry is skipped at the requested feature level.
     */
    data class Entry(
        val id: String,
        val element: JsonObject,
        val path: String,
        val placement: Placement?,
        val stackId: String?,
        val shown: Boolean,
        val index: Int,
        val stack: JsonObject? = null,
    )

    /**
     * #474 S2 shared element + member walk (docs/design/widget-stacks.md §3).
     * Yields every top-level element with an id, and every member inside a `widgetStack` (shown or skipped)
     * with the stack's placement and container id, so device-local bindings, approvals, status.json and ID checks
     * never orphan stack members.
     */
    fun walk(c: LauncherConfig, featureLevel: Int = FEATURE_LEVEL): List<Entry> {
        val out = ArrayList<Entry>()
        c.elements.orEmpty().forEachIndexed { i, e ->
            val id = e.str("id")
            val p = placement(e)
            val containerShown = skip(e, featureLevel) == null
            if (id != null) {
                out += Entry(id, e, "elements[$i]", p, stackId = null, shown = containerShown, index = i)
            }
            if (e.str("type") == WidgetStack.name) {
                (e["members"] as? JsonArray).orEmpty().forEachIndexed { j, m ->
                    val mo = m as? JsonObject ?: return@forEachIndexed
                    val mid = mo.str("id") ?: return@forEachIndexed
                    val memberShown = containerShown && skip(mo, featureLevel) == null
                    out += Entry(mid, mo, "elements[$i].members[$j]", p, stackId = id, shown = memberShown, index = i, stack = e)
                }
            }
        }
        return out
    }

    /** Every element and stack-member id in [c], shown or skipped. */
    fun allIds(c: LauncherConfig): Set<String> = walk(c).mapTo(LinkedHashSet()) { it.id }

    fun canonical(o: JsonObject, featureLevel: Int = FEATURE_LEVEL): JsonObject =
        typeOf(o, featureLevel)?.canonical(o, featureLevel) ?: o

    /**
     * #125: warnings only the phone can check (theme-colour contrast with the current theme). [theme] maps a theme
     * token to `#RRGGBB`. Not mirrored by validate.py, which says so instead.
     */
    fun phoneWarnings(c: LauncherConfig, dark: Boolean, theme: (String) -> String?): List<String> =
        c.elements.orEmpty().flatMapIndexed { i, e ->
            if (skip(e) == null && typeOf(e) == TitleBar) TitleBar.phoneWarnings(e, "elements[$i]", dark, theme) else emptyList()
        } + overridesOf(c).flatMap { (path, e, ov) ->
            if (typeOf(e) == TitleBar) TitleBar.overrideStyle(e, ov)?.let { TitleBar.phoneStyleWarnings(it, path, dark, theme) }.orEmpty() else emptyList()
        }

    /** #118: (path, shown element, override object) for every override that names a shown element, in file order. */
    private fun overridesOf(c: LauncherConfig): List<Triple<String, JsonObject, JsonObject>> {
        val byId = shown(c).associateBy { it.str("id") }
        return c.pages.flatMapIndexed { j, p ->
            p.overrides.orEmpty().mapNotNull { (k, v) ->
                val e = byId[k] ?: return@mapNotNull null
                (v as? JsonObject)?.let { Triple("pages[$j].overrides.$k", e, it) }
            }
        }
    }

    /**
     * Load warnings (ux.md §15.1): skipped elements and overrides naming no element. They never reject the file;
     * they go to status.json `warnings` and the error detail view's Warnings section.
     */
    fun warnings(c: LauncherConfig, featureLevel: Int = FEATURE_LEVEL): List<String> {
        val out = mutableListOf<String>()
        c.elements.orEmpty().forEachIndexed { i, e ->
            when (val s = skip(e, featureLevel)) {
                is Skip.TooNew -> out += "elements[$i] needs feature level ${s.requires}, but this Reflow Launcher supports up to $featureLevel, so it was skipped. It stays in the file. Update the app to show it."
                is Skip.UnknownType -> out += "elements[$i]: type \"${s.type}\" isn't supported by this Reflow Launcher, so it was skipped. It stays in the file."
                is Skip.UnknownCapability -> out += "elements[$i]: capability kind \"${s.kind}\" isn't supported by this Reflow Launcher, so the widget was skipped. It stays in the file. Update the app, or check the kind for a typo."
                null -> typeOf(e, featureLevel)?.let { out += it.warnings(e, "elements[$i]", featureLevel) }
            }
        }
        val ids = c.elements.orEmpty().mapNotNull { it.str("id") }.toSet()
        val byId = shown(c, featureLevel).associateBy { it.str("id") }
        val memberIds = shown(c, featureLevel)
            .filter { typeOf(it, featureLevel) == WidgetStack }
            .flatMap { WidgetStack.memberIds(it) }
            .toSet()
        c.pages.forEachIndexed { j, p ->
            p.overrides?.forEach { (k, v) ->
                if (k in memberIds) out += "pages[$j].overrides: \"$k\" is a stack member, so its override was ignored."
                else if (k !in ids) out += "pages[$j].overrides: \"$k\" doesn't match any element, so it was ignored."
                else {
                    // #118: an override that changes colours gets the same contrast check as the element itself.
                    val e = byId[k] ?: return@forEach
                    (v as? JsonObject)?.let { ov -> typeOf(e, featureLevel)?.let { out += it.overrideWarnings(e, ov, "pages[$j].overrides.$k") } }
                }
            }
        }
        return out
    }
}
