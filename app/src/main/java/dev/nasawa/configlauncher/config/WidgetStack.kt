package dev.nasawa.configlauncher.config

import kotlinx.serialization.json.*

/**
 * #474 S1: the `widgetStack` element (feature level [Elements.FL_WIDGET_STACK] = 8),
 * docs/design/widget-stacks.md §2. Schema, codec and validation only; shared walk is S2 and UI is S3+.
 *
 * - Grid-placed (`page`, `x`, `y`, `w`, `h`; never anchored), optional `requires` (>= 8) and `enabled`,
 *   required `members` (1–8 `appWidget` or `card` objects without placement keys).
 * - Strict like every known type: unknown keys are errors, `x-` keys allowed at the top level only.
 * - Stack + members + other elements count toward [Limits.MAX_ELEMENTS] (32).
 * `scripts/validate.py` mirrors this.
 */
object WidgetStack : Elements.ElementType {
    override val name = "widgetStack"
    override val level = Elements.FL_WIDGET_STACK

    val KEYS = listOf("id", "type", "requires", "enabled", "page", "x", "y", "w", "h", "members")
    val MEMBER_PLACEMENT_KEYS: Set<String> = (Elements.PLACEMENT + "anchor").toSet()
    const val MIN_REQUIRES = Elements.FL_WIDGET_STACK

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.intOf(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
    private fun JsonObject.requiresLong() = (this["requires"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

    override fun validate(o: JsonObject, path: String, c: Validator.Checks) {
        c.keys(o, path, KEYS.toSet(), setOf("page"))
        o.requiresLong()?.let {
            if (it < MIN_REQUIRES) c.err("$path.requires", "a widgetStack needs feature level $MIN_REQUIRES or higher")
        }
        c.bool(o, "enabled", path)
        val members = o["members"] as? JsonArray
        if (members == null || members.isEmpty()) {
            c.err("$path.members", "a widget stack needs at least one member.")
            return
        }
        if (members.size > Limits.MAX_STACK_MEMBERS) {
            c.err("$path.members", "at most ${Limits.MAX_STACK_MEMBERS} members in a stack.")
        }
        c.countElements(members.size)
        members.forEachIndexed { j, m -> validateMember(m, "$path.members[$j]", c) }
    }

    private fun validateMember(e: JsonElement, path: String, c: Validator.Checks) {
        val o = c.obj(e, path) ?: return
        for (k in listOf("id", "type")) if (k !in o) c.err(path, "missing required \"$k\"")
        if ("id" in o) c.id(o, path)
        val type = c.str(o, "type", path, re = Elements.TYPE)
        c.int(o, "requires", path, 1)
        val req = o.requiresLong()
        if (MEMBER_PLACEMENT_KEYS.any { it in o }) {
            c.err(path, "a stack member has no placement; the stack sets the size.")
        }
        if (req != null && req > c.featureLevel) return
        if (type == null) return
        when (type) {
            name -> { c.err(path, "stacks can't be nested."); return }
            AppWidget.name, Card.name -> {}
            else -> { c.err(path, "a stack holds appWidget and card members only."); return }
        }
        if (Elements.skip(o, c.featureLevel) != null) return
        when (type) {
            AppWidget.name -> AppWidget.validateMember(o, path, c)
            Card.name -> Card.validateMember(o, path, c)
        }
    }

    override fun warnings(o: JsonObject, path: String, featureLevel: Int): List<String> {
        val members = o["members"] as? JsonArray ?: return emptyList()
        val stackW = o.intOf("w")
        val stackH = o.intOf("h")
        val out = mutableListOf<String>()
        members.forEachIndexed { j, m ->
            val mo = m as? JsonObject ?: return@forEachIndexed
            val mp = "$path.members[$j]"
            when (val s = Elements.skip(mo, featureLevel)) {
                is Elements.Skip.TooNew -> out += "$mp needs feature level ${s.requires}, but this Reflow Launcher supports up to $featureLevel, so it was skipped. It stays in the file. Update the app to show it."
                is Elements.Skip.UnknownType -> out += "$mp: type \"${s.type}\" isn't supported by this Reflow Launcher, so it was skipped. It stays in the file."
                is Elements.Skip.UnknownCapability -> out += "$mp: capability kind \"${s.kind}\" isn't supported by this Reflow Launcher, so the widget was skipped. It stays in the file. Update the app, or check the kind for a typo."
                null -> when (Elements.typeOf(mo, featureLevel)) {
                    Card -> out += Card.loadWarnings(mo, mp, files = null, wOverride = stackW, hOverride = stackH)
                    AppWidget -> out += AppWidget.warnings(mo, mp, featureLevel)
                    else -> {}
                }
            }
        }
        return out
    }

    fun memberIds(o: JsonObject): List<String> =
        (o["members"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("id") }

    /**
     * #474 S2 (widget-stacks.md §3): per shown widgetStack id, its member ids in file order and its active member id.
     * [activeFor] returns the device-local selected member id (S3 plugs in the selection store; defaults to first shown member).
     */
    fun status(
        c: dev.nasawa.configlauncher.model.LauncherConfig,
        activeFor: (stackId: String, members: List<String>) -> String? = { _, m -> m.firstOrNull() },
        featureLevel: Int = Elements.FEATURE_LEVEL,
    ): Map<String, Pair<List<String>, String?>> {
        val out = LinkedHashMap<String, Pair<List<String>, String?>>()
        val walkedByStack = Elements.walk(c, featureLevel).filter { it.stackId != null && it.shown }.groupBy { it.stackId!! }
        for (e in Elements.shown(c, featureLevel)) {
            if (Elements.typeOf(e, featureLevel) != WidgetStack) continue
            val id = e.str("id") ?: continue
            val members = memberIds(e)
            val shownMembers = walkedByStack[id].orEmpty().map { it.id }
            val candidates = shownMembers.ifEmpty { members }
            val active = activeFor(id, candidates)?.takeIf { it in candidates } ?: candidates.firstOrNull()
            out[id] = members to active
        }
        return out
    }

    // ---- canonical order: id, type, requires, enabled, page, x, y, w, h, members, then x- keys

    override fun canonical(o: JsonObject): JsonObject = canonical(o, Elements.FEATURE_LEVEL)

    override fun canonical(o: JsonObject, featureLevel: Int): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        for (k in KEYS) o[k]?.let { v ->
            out[k] = if (k == "members" && v is JsonArray) {
                JsonArray(v.map { m -> if (m is JsonObject) Elements.canonical(m, featureLevel) else m })
            } else v
        }
        o.filterKeys { it.startsWith("x-") }.toSortedMap().forEach { (k, v) -> out[k] = v }
        return JsonObject(out)
    }
}
