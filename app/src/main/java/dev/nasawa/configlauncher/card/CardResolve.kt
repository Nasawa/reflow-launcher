package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.config.Bindings
import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.config.Thresholds
import dev.nasawa.configlauncher.widgetdata.WidgetData
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * #362 RW-2: a card's nodes resolved against its data (`{data:…}` tokens, thresholds, empty-is-not-drawn) into plain values
 * the renderer draws. Pure: the clock, locale and data come in through [Bindings.Env]; the spoken phrases through [Words].
 */
object CardResolve {
    /** Tones a status dot, a threshold or a bar can take (the schema's [Card.TONES]) plus `none` for no dot. */
    const val NONE = "none"

    /** TalkBack phrasing, injected so this layer has no Android resources (English defaults here are for tests only). */
    interface Words {
        /** The button's spoken label only; Role.Button speaks the role. Never include the word "button". */
        fun button(label: String): String
        /** Existing `Reload data` (reload_action_a11y), used for a ui.reload button instead of the drawn label. */
        fun reload(): String
        /** `Open %1$s` with the canonical host, or `Open link` when the host can't be shown. */
        fun openLink(host: String?): String
        fun list(label: String?, count: Int): String
        fun percent(label: String?, percent: Int): String
        fun more(n: Int): String
        fun hidden(label: String): String
        fun nothing(): String
    }

    object EnglishWords : Words {
        override fun button(label: String) = label
        override fun reload() = "Reload data"
        override fun openLink(host: String?) = if (host.isNullOrBlank()) "Open link" else "Open $host"
        override fun list(label: String?, count: Int) = listOfNotNull(label, "list", if (count == 1) "1 item" else "$count items").joinToString(", ")
        override fun percent(label: String?, percent: Int) = listOfNotNull(label, "$percent percent").joinToString(", ")
        override fun more(n: Int) = if (n == 1) "1 more item" else "$n more items"
        override fun hidden(label: String) = "$label, not shown"
        override fun nothing() = "Nothing to show"
    }

    sealed interface R {
        val priority: Int
        val weight: Int?
        val tap: CardSpec.Tap?
        val color: CardSpec.ColorSpec?
        val path: String
        /** What TalkBack reads for this node; null = decorative. */
        val spoken: String?
    }

    data class Group(
        val kind: String, val children: List<R>,
        override val priority: Int, override val weight: Int?, override val tap: CardSpec.Tap?, override val color: CardSpec.ColorSpec?, override val path: String,
    ) : R { override val spoken: String? get() = null }

    data class Text(
        val text: String, val role: CardSizing.Role, val align: String, val mono: Boolean, val status: String, val maxLines: Int,
        override val priority: Int, override val weight: Int?, override val tap: CardSpec.Tap?, override val color: CardSpec.ColorSpec?, override val path: String,
    ) : R { override val spoken: String get() = text }

    data class Metric(
        val label: String?, val value: String, val unit: String?, val tone: String,
        override val priority: Int, override val weight: Int?, override val tap: CardSpec.Tap?, override val color: CardSpec.ColorSpec?, override val path: String,
    ) : R { override val spoken: String get() = listOfNotNull(label, value + (unit?.let { " $it" } ?: "")).joinToString(", ") }

    /** A list row: leading dot (status), primary text, trailing caption. */
    data class Row(val text: String, val caption: String?, val status: String) {
        val spoken: String get() = listOfNotNull(text, caption).joinToString(", ")
    }

    data class ListR(
        val label: String?, val rows: List<Row>, val maxItems: Int?, val emptyText: String, val spokenList: String,
        override val priority: Int, override val weight: Int?, override val tap: CardSpec.Tap?, override val color: CardSpec.ColorSpec?, override val path: String,
    ) : R { override val spoken: String get() = if (rows.isEmpty()) "$spokenList. $emptyText" else spokenList + ". " + rows.joinToString(". ") { it.spoken } }

    data class IconR(
        val name: String?, val pkg: String?, val label: String?,
        override val priority: Int, override val weight: Int?, override val tap: CardSpec.Tap?, override val color: CardSpec.ColorSpec?, override val path: String,
        override val spoken: String? = label,
    ) : R

    /** [percent] null = a missing value (an empty track). [tones]: one tone per segment or tick when `by: position`, else null and [tone] colours the fill. */
    data class Progress(
        val label: String?, val percent: Double?, val segments: Int?, val ticks: Boolean, val count: Int?, val tone: String,
        val positionTones: Boolean, val thresholds: List<Thresholds.Entry>, val spokenPercent: String?,
        override val priority: Int, override val weight: Int?, override val tap: CardSpec.Tap?, override val color: CardSpec.ColorSpec?, override val path: String,
    ) : R { override val spoken: String? get() = spokenPercent }

    data class ButtonR(
        val label: String, val icon: String?,
        override val priority: Int, override val weight: Int?, override val tap: CardSpec.Tap?, override val color: CardSpec.ColorSpec?, override val path: String,
        override val spoken: String,
    ) : R

    const val MAX_ROWS = 50

    /** A declared capability allows this tap (a `ui.openApp` package must be listed). A tap that isn't allowed is hidden or ignored. */
    fun allowed(spec: CardSpec.Spec, tap: CardSpec.Tap?): Boolean = when (tap) {
        null -> true
        is CardSpec.Tap.OpenUrl -> spec.hasOpenUrl
        is CardSpec.Tap.OpenApp -> "ui.openApp" in spec.kinds && tap.pkg in spec.packages
        CardSpec.Tap.Reload -> spec.hasReload
        is CardSpec.Tap.OpenDrawer -> "ui.openDrawer" in spec.kinds
    }

    /** `status` is `ok`/`warn`/`error`/`none` (a bad value draws no dot). */
    fun status(template: String?, env: Bindings.Env): String {
        if (template == null) return NONE
        val s = Bindings.expand(template, env).text.trim()
        return if (s == "ok" || s == "warn" || s == "error") s else NONE
    }

    private fun role(s: String) = when (s) {
        "caption" -> CardSizing.Role.Caption
        "title" -> CardSizing.Role.Title
        "display" -> CardSizing.Role.Display
        else -> CardSizing.Role.Body
    }

    /** `text` not drawn when it resolves to the empty string; a missing path is `—`. */
    private fun drawn(template: String, env: Bindings.Env): String? = Bindings.expand(template, env).let { if (it.empty) null else it.text }

    fun nodes(spec: CardSpec.Spec, nodes: List<CardSpec.Node>, env: Bindings.Env, words: Words): List<R> =
        nodes.mapNotNull { node(spec, it, env, words) }

    fun node(spec: CardSpec.Spec, n: CardSpec.Node, env: Bindings.Env, words: Words): R? {
        val tap = n.tap
        when (n) {
            is CardSpec.Container -> {
                val kids = nodes(spec, n.children, env, words)
                // A container whose children are all not drawn disappears with them.
                if (kids.isEmpty() && n.children.isNotEmpty()) return null
                return Group(n.kind, kids, n.priority, n.weight, tap, n.color, n.path)
            }
            is CardSpec.Text -> {
                val t = drawn(n.text, env) ?: return null
                return Text(t, role(n.role), n.align, n.mono, status(n.status, env), (n.maxLines ?: 1).coerceIn(Card.MIN_LINES, Card.MAX_LINES),
                    n.priority, n.weight, tap, n.color, n.path)
            }
            is CardSpec.Metric -> {
                val v = Bindings.expand(n.value, env)
                if (v.empty) return null
                val unit = n.unit?.let { drawn(it, env) }
                val st = status(n.status, env)
                val tn = if (n.status != null) st
                else if (n.thresholds.isNotEmpty() && v.number != null) Thresholds.tone(v.number, n.thresholds) else NONE
                val label = n.label?.let { drawn(it, env) }
                return Metric(label, v.text, unit, tn, n.priority, n.weight, tap, n.color, n.path)
            }
            is CardSpec.ListNode -> {
                val rows = rows(n.items, env)
                val label = n.label?.let { drawn(it, env) }
                val empty = n.emptyText?.let { drawn(it, env) } ?: words.nothing()
                return ListR(label, rows, n.maxItems, empty, words.list(label, rows.size), n.priority, n.weight, tap, n.color, n.path)
            }
            is CardSpec.Icon -> {
                val label = n.label?.let { drawn(it, env) }
                val spoken = label ?: (tap as? CardSpec.Tap.OpenUrl)?.let { words.openLink(CardLinks.spokenHost(it.url, env)) }
                return IconR(n.name, n.pkg, label, n.priority, n.weight, tap, n.color, n.path, spoken)
            }
            is CardSpec.Progress -> {
                val v = Bindings.expand(n.value, env)
                val number = if (v.empty) null else v.number
                val pct = number?.let { Thresholds.percent(it, n.max).coerceIn(0.0, 100.0) }
                val tn = if (pct != null && !n.byPosition) Thresholds.tone(pct, n.thresholds) else Thresholds.DEFAULT
                val label = n.label?.let { drawn(it, env) }
                val count = n.count?.coerceIn(Card.MIN_TICKS, Card.MAX_TICKS)
                val spoken = pct?.let { words.percent(label, it.toInt()) }
                return Progress(label, pct, n.segments?.coerceIn(2, Card.MAX_SEGMENTS), n.ticks, count, tn, n.byPosition, n.thresholds, spoken ?: label,
                    n.priority, n.weight, tap, n.color, n.path)
            }
            is CardSpec.Button -> {
                if (!allowed(spec, tap)) return null // never greyed-and-tappable
                val label = drawn(n.label, env) ?: return null
                val spoken = if (tap is CardSpec.Tap.Reload) words.reload() else words.button(label)
                return ButtonR(label, n.icon, n.priority, n.weight, tap, n.color, n.path, spoken)
            }
        }
    }

    /** The rows of a `list`: `{data:path}` must be an array; a row is a string or number (primary text) or an object `{text, caption, status}`. */
    fun rows(items: String, env: Bindings.Env): List<Row> {
        val parsed = Bindings.parse(items) as? Bindings.Result.Ok ?: return emptyList()
        val tok = parsed.parts.singleOrNull() as? Bindings.Tok ?: return emptyList()
        if (tok.kind != Bindings.Kind.Data) return emptyList()
        val arr = WidgetData.lookup(env.data, tok.path ?: return emptyList()) as? JsonArray ?: return emptyList()
        return arr.take(MAX_ROWS).mapNotNull { e ->
            when (e) {
                is JsonNull -> null
                is JsonPrimitive -> e.content.takeIf { it.isNotEmpty() }?.let { Row(it, null, NONE) }
                is JsonObject -> {
                    val text = (e["text"] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val cap = (e["caption"] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() }
                    val st = (e["status"] as? JsonPrimitive)?.content.let { if (it == "ok" || it == "warn" || it == "error") it else NONE }
                    Row(text, cap, st)
                }
                else -> null
            }
        }
    }

    /** Which layout the card draws at [w]×[h]: the largest declared one that fits both ways, else the smallest. */
    fun chooseLayout(layouts: List<CardSpec.Layout>, w: Int, h: Int): CardSpec.Layout? {
        if (layouts.isEmpty()) return null
        val fits = layouts.filter { it.w <= w && it.h <= h }
        return if (fits.isNotEmpty()) fits.maxWith(compareBy({ it.w * it.h }, { it.w }))
        else layouts.minWith(compareBy({ it.w * it.h }, { it.w }))
    }

    /** All the text TalkBack reads for the resolved nodes, in order (a dropped node is still read). */
    fun flatten(rs: List<R>): List<R> = rs.flatMap { if (it is Group) flatten(it.children) else listOf(it) }

    /**
     * Tappable nodes in order: a tappable container (a tile or row with `tap`) is itself one node, so its children
     * are not also listed. Used to append dropped taps to the content region's TalkBack text.
     */
    fun tappable(rs: List<R>): List<R> = rs.flatMap { n ->
        when {
            n.tap != null -> listOf(n)
            n is Group -> tappable(n.children)
            else -> emptyList()
        }
    }

    /** The label TalkBack uses for a dropped tappable node: the button label, not `, button`; a container's inner text. */
    fun labelOf(n: R): String = when (n) {
        is ButtonR -> n.label
        is Group -> flatten(n.children).mapNotNull { labelOf(it).takeIf(String::isNotEmpty) }.joinToString(". ")
        else -> n.spoken.orEmpty()
    }
}
