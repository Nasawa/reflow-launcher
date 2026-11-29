package dev.nasawa.configlauncher.card

import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.config.Thresholds
import dev.nasawa.configlauncher.widgetdata.WidgetData
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * #362 RW-2: a typed view of one `card` element for the renderer. Pure. Load-time validation is [Card]; this reads a card
 * that already passed it and is lenient about anything else (a malformed part is skipped, never thrown).
 *
 * Paths are relative to the element (`layouts.4x5[1].children[0]`); prefix with `elements[N].` for a message.
 */
object CardSpec {
    /** A colour from the title-bar grammar: one token or `#RRGGBB` for both themes, or a `{light, dark}` pair. */
    data class ColorSpec(val light: String, val dark: String) {
        fun pick(dark: Boolean) = if (dark) this.dark else light
    }

    sealed interface Surface {
        data object Auto : Surface
        data object None : Surface
        data class Custom(val color: ColorSpec, val opacity: Int) : Surface
    }

    sealed interface Scrim {
        data object Auto : Scrim
        data object None : Scrim
        data class Custom(val color: ColorSpec, val opacity: Double) : Scrim
    }

    sealed interface Layer {
        data object Content : Layer
        data class Picture(
            val src: String,
            val default: String?,
            val fit: String,
            val width: Double?,
            val align: String,
            val offsetX: Double,
            val offsetY: Double,
            val opacity: Double,
            val overflow: Boolean,
            val scrim: Scrim,
        ) : Layer
    }

    sealed interface Tap {
        data class OpenUrl(val url: String) : Tap
        data class OpenApp(val pkg: String) : Tap
        data object Reload : Tap
        /** #364: open the app drawer; [keyboard] is true when the file leaves it out. */
        data class OpenDrawer(val keyboard: Boolean) : Tap
    }

    /** What every node takes. [path] is relative to the element. */
    sealed interface Node {
        val path: String
        val priority: Int
        val weight: Int?
        val tap: Tap?
        val color: ColorSpec?
    }

    data class Container(
        val kind: String, val children: List<Node>,
        override val path: String, override val priority: Int, override val weight: Int?, override val tap: Tap?, override val color: ColorSpec?,
    ) : Node

    data class Text(
        val text: String, val role: String, val align: String, val mono: Boolean, val status: String?, val maxLines: Int?,
        override val path: String, override val priority: Int, override val weight: Int?, override val tap: Tap?, override val color: ColorSpec?,
    ) : Node

    data class Metric(
        val label: String?, val value: String, val unit: String?, val status: String?, val thresholds: List<Thresholds.Entry>,
        override val path: String, override val priority: Int, override val weight: Int?, override val tap: Tap?, override val color: ColorSpec?,
    ) : Node

    data class ListNode(
        val label: String?, val items: String, val maxItems: Int?, val auto: Boolean, val emptyText: String?,
        override val path: String, override val priority: Int, override val weight: Int?, override val tap: Tap?, override val color: ColorSpec?,
    ) : Node

    data class Icon(
        val name: String?, val pkg: String?, val label: String?,
        override val path: String, override val priority: Int, override val weight: Int?, override val tap: Tap?, override val color: ColorSpec?,
    ) : Node

    data class Progress(
        val label: String?, val value: String, val max: Double, val segments: Int?, val ticks: Boolean, val count: Int?,
        val thresholds: List<Thresholds.Entry>, val byPosition: Boolean,
        override val path: String, override val priority: Int, override val weight: Int?, override val tap: Tap?, override val color: ColorSpec?,
    ) : Node

    data class Button(
        val label: String, val icon: String?,
        override val path: String, override val priority: Int, override val weight: Int?, override val tap: Tap?, override val color: ColorSpec?,
    ) : Node

    data class Layout(val w: Int, val h: Int, val key: String, val nodes: List<Node>)

    data class Spec(
        val id: String,
        val title: String?,
        val source: String?,
        val surface: Surface,
        /** The raw `header` key (default true). Whether it is honoured is [CardChrome.header]. */
        val headerKey: Boolean,
        val summary: String?,
        val layers: List<Layer>,
        val layouts: List<Layout>,
        val minSpan: Pair<Int, Int>?,
        val staleAfterMs: Long,
        val asOf: String?,
        val kinds: Set<String>,
        val packages: Set<String>,
        val hasOpenUrl: Boolean,
        /** A `net.fetch` capability (#368): like `ui.openUrl`, it may need your OK, so `header: false` is not honoured. */
        val hasNetFetch: Boolean = false,
        val hasReload: Boolean,
        val w: Int,
        val h: Int,
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()?.toInt()
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.let { if (it == "true") true else if (it == "false") false else null }

    fun color(e: JsonElement?): ColorSpec? = when (e) {
        is JsonPrimitive -> if (e.isString) ColorSpec(e.content, e.content) else null
        is JsonObject -> {
            val l = e.str("light"); val d = e.str("dark")
            if (l == null && d == null) null else ColorSpec(l ?: "light", d ?: "light")
        }
        else -> null
    }

    private fun tap(e: JsonElement?): Tap? {
        val o = e as? JsonObject ?: return null
        return when (o.str("kind")) {
            "ui.openUrl" -> o.str("url")?.let { Tap.OpenUrl(it) }
            "ui.openApp" -> o.str("package")?.let { Tap.OpenApp(it) }
            "ui.reload" -> Tap.Reload
            "ui.openDrawer" -> Tap.OpenDrawer(o.bool("keyboard") ?: true)
            else -> null
        }
    }

    private fun thresholds(e: JsonElement?): List<Thresholds.Entry> =
        (e as? JsonArray)?.mapNotNull { t ->
            val o = t as? JsonObject ?: return@mapNotNull null
            Thresholds.Entry(o.num("from") ?: return@mapNotNull null, o.str("tone") ?: return@mapNotNull null)
        }.orEmpty()

    private fun node(e: JsonElement, path: String): Node? {
        val o = e as? JsonObject ?: return null
        val priority = (o.int("priority") ?: 5).coerceIn(0, 9)
        val weight = o.int("weight")
        val tap = tap(o["tap"])
        val color = color(o["color"])
        return when (o.str("type")) {
            "column", "row", "tile" -> {
                val kids = (o["children"] as? JsonArray).orEmpty().mapIndexedNotNull { i, c -> node(c, "$path.children[$i]") }
                Container(o.str("type")!!, kids, path, priority, weight, tap, color)
            }
            "text" -> Text(o.str("text") ?: return null, o.str("role") ?: "body", o.str("align") ?: "start", o.str("font") == "mono",
                o.str("status"), o.int("maxLines"), path, priority, weight, tap, color)
            "metric" -> Metric(o.str("label"), (o["value"] as? JsonPrimitive)?.content ?: return null, o.str("unit"), o.str("status"),
                thresholds(o["thresholds"]), path, priority, weight, tap, color)
            "list" -> {
                val n = (o["maxItems"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()?.coerceAtLeast(1)
                ListNode(o.str("label"), o.str("items") ?: return null, n, n == null, o.str("emptyText"), path, priority, weight, tap, color)
            }
            "icon" -> Icon(o.str("name"), o.str("package"), o.str("label"), path, priority, weight, tap, color)
            "progress" -> Progress(o.str("label"), (o["value"] as? JsonPrimitive)?.content ?: return null, o.num("max") ?: 1.0,
                o.int("segments"), o.str("style") == "ticks", o.int("count"), thresholds(o["thresholds"]), o.str("by") == "position",
                path, priority, weight, tap, color)
            "button" -> Button(o.str("label") ?: return null, o.str("icon"), path, priority, weight, tap, color)
            else -> null
        }
    }

    private fun scrim(e: JsonElement?): Scrim = when (e) {
        is JsonPrimitive -> if (e.isString && e.content == "none") Scrim.None else Scrim.Auto
        is JsonObject -> Scrim.Custom(color(e["color"]) ?: ColorSpec("#000000", "#000000"), e.num("opacity") ?: 0.5)
        else -> Scrim.Auto
    }

    private fun layer(e: JsonElement): Layer? {
        val o = e as? JsonObject ?: return null
        return when (o.str("kind")) {
            "content" -> Layer.Content
            "picture" -> {
                val off = o["offset"] as? JsonObject
                val fit = o.str("fit") ?: "cover"
                Layer.Picture(o.str("src") ?: return null, o.str("default"), fit,
                    o.num("width") ?: if (fit == "fixed") 1.0 else null,
                    o.str("align") ?: "center", off?.num("x") ?: 0.0, off?.num("y") ?: 0.0,
                    o.num("opacity") ?: 1.0, o.bool("overflow") == true, scrim(o["scrim"]))
            }
            else -> null
        }
    }

    /**
     * The layers actually drawn, back to front, with `content` at its position (implicit at the top when not listed) and
     * the cap of [Card.MAX_LAYERS] applied (the last ones are skipped, as the load warning says).
     */
    fun drawnLayers(layers: List<Layer>): List<Layer> {
        val kept = layers.take(Card.MAX_LAYERS)
        return if (kept.any { it is Layer.Content }) kept else kept + Layer.Content
    }

    fun parse(o: JsonObject): Spec? {
        val id = o.str("id") ?: return null
        val layoutsObj = o["layouts"] as? JsonObject ?: return null
        val layouts = layoutsObj.mapNotNull { (k, v) ->
            val m = Card.LAYOUT.matchEntire(k) ?: return@mapNotNull null
            val nodes = (v as? JsonArray).orEmpty().mapIndexedNotNull { i, n -> node(n, "layouts.$k[$i]") }
            Layout(m.groupValues[1].toInt(), m.groupValues[2].toInt(), k, nodes)
        }
        val caps = (o["capabilities"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val kinds = caps.mapNotNull { it.str("kind") }.toSet()
        val pkgs = caps.flatMap { c -> (c["packages"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content } }.toSet()
        val surface = when (val s = o["surface"]) {
            is JsonObject -> Surface.Custom(color(s["color"]) ?: ColorSpec("surface", "surface"), (s.int("opacity") ?: 100).coerceIn(50, 100))
            is JsonPrimitive -> if (s.isString && s.content == "none") Surface.None else Surface.Auto
            else -> Surface.Auto
        }
        val min = (o["minSpan"] as? JsonObject)?.let { m -> (m.int("w") ?: return@let null) to (m.int("h") ?: return@let null) }
        val data = o["data"] as? JsonObject
        return Spec(
            id = id, title = o.str("title")?.takeIf { it.isNotBlank() }, source = o.str("source"), surface = surface,
            headerKey = o.bool("header") != false, summary = o.str("summary"),
            layers = (o["layers"] as? JsonArray).orEmpty().mapNotNull(::layer),
            layouts = layouts, minSpan = min, staleAfterMs = WidgetData.staleAfterMs(o), asOf = data?.str("asOf"),
            kinds = kinds, packages = pkgs, hasOpenUrl = "ui.openUrl" in kinds, hasNetFetch = "net.fetch" in kinds, hasReload = "ui.reload" in kinds,
            w = o.int("w") ?: 1, h = o.int("h") ?: 1,
        )
    }
}
