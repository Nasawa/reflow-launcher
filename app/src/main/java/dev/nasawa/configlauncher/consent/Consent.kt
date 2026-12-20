package dev.nasawa.configlauncher.consent

import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.config.Origins
import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * #138 (S3-B): the per-widget approval model, pure Kotlin (dynamic-widgets.md §4 at #146 3237674; ux.md §17.2).
 *
 * A card's capabilities become **lines**, one `(kind, target)` each: `data.file`, `ui.reload`, `ui.openApp <package>`
 * and, only when the card has a `source`, `ui.openUrl <scheme://host>`. `ui.openDrawer` (#364) adds no line: it is silent and
 * opens only the launcher's own drawer. Ambient tokens (`{battery}`, `{nextAlarm}`, …) are not capabilities, so they never
 * prompt. The sorted lines are the card's fingerprint.
 * Layout, text, style, span and `author` aren't in it, so editing them never changes the consent state.
 *
 * Only lines in [needsOk] can make a card wait. Show-tier `data.file` and `ui.reload` and Open-tier `ui.openApp` are
 * silent (Q-D1, Pragma's Open-tier split). Bare `ui.openUrl` without `source` adds no line at all: every tap confirms
 * anyway (Q-D5 follow-up), so removing `source` never re-prompts.
 */
object Consent {
    enum class State(val key: String) { NeedsApproval("needsApproval"), NeedsApprovalAgain("needsApprovalAgain"), Off("off"), Allowed("allowed") }

    /** One card's consent on this phone: its state, the declared lines and the ones still outside the ceiling. */
    data class Status(val id: String, val path: String, val title: String, val state: State, val lines: List<String>, val missing: List<String>) {
        /** The status.json sentence (Pragma §17.13, English in code), or null when the card is live. */
        val warning: String? get() = when (state) {
            State.NeedsApproval -> "$path: widget \"$title\" is waiting for approval on this phone. It isn't shown until then."
            State.NeedsApprovalAgain -> "$path: widget \"$title\" asks for more access and is waiting for approval on this phone. It isn't shown until then."
            State.Off -> "$path: widget \"$title\" is turned off on this phone."
            State.Allowed -> null
        }
    }

    /** What this phone remembers for one widget id. Never written to the synced folder. */
    data class Entry(val ceiling: Set<String> = emptySet(), val off: Boolean = false, val alwaysAllow: Set<String> = emptySet(),
                     /** #142: when this phone first saw the card in launcher.json (epoch ms), for `Added in launcher.json · <time>`. */
                     val seen: Long? = null,
                     /** #142: the card's lines and look at the last load, to log narrowing and layout changes (§17.6). */
                     val lines: List<String>? = null, val look: Int? = null,
                     /** #142: when the card last changed in launcher.json (epoch ms), for `Changed in launcher.json · <time>`. */
                     val changed: Long? = null,
                     /** #142: the last [HISTORY_MAX] consent-relevant changes on this phone, oldest first. Kept through Forget. */
                     val history: List<Event> = emptyList())

    /** One history row (§17.6). [arg] is the capability line or the site, when the event has one. */
    data class Event(val at: Long, val kind: Kind, val arg: String? = null) {
        enum class Kind(val key: String) {
            Allowed("allowed"), TurnedOff("turnedOff"), TurnedOn("turnedOn"), Forgotten("forgotten"),
            Always("always"), SiteRemoved("siteRemoved"), NoLonger("noLonger"), Layout("layout");
            companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } }
        }
    }

    const val HISTORY_MAX = 5

    /**
     * What the card looks like apart from where it sits: everything but `page`/`x`/`y` and the capabilities. The span
     * (`w`/`h`) counts (§17.2: a span change is cosmetic, a quiet `Layout changed in launcher.json` row). Hashed in a
     * key-sorted form, so the same card re-serialised with its keys in another order isn't a change (Grace #164 review).
     */
    fun look(card: JsonObject): Int = sorted(JsonObject(card.filterKeys { it !in setOf("page", "x", "y", "capabilities") })).toString().hashCode()

    /** [e] with every object's keys sorted (arrays keep their order: it's meaningful). */
    private fun sorted(e: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement = when (e) {
        is JsonObject -> JsonObject(e.toSortedMap().mapValues { (_, v) -> sorted(v) })
        is JsonArray -> JsonArray(e.map(::sorted))
        else -> e
    }

    /**
     * `source` as scheme + host: a bare host means https (dynamic-widgets.md §4 "Normalising source"). Scheme and host
     * are case-insensitive, so they're lowercased and a case-only edit never re-prompts (#158 review).
     */
    fun canonicalSource(s: String): String {
        val l = s.lowercase(java.util.Locale.ROOT)
        return if (l.startsWith("http://") || l.startsWith("https://")) l else "https://$l"
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** RW-10 (reflow-widgets.md §6.1): `net.fetch <canonical origin>`, one per origin, and `secret <name> @ <canonical origin>`, one per declared secret and origin. */
    const val NET = "net.fetch "
    const val SECRET = "secret "
    private const val AT = " @ "

    fun netLine(origin: String) = "$NET$origin"
    fun secretLine(name: String, origin: String) = "$SECRET$name$AT$origin"

    /** The canonical origins of the `net.fetch` lines in [lines] (a card's lines or an approval ceiling). */
    fun netOrigins(lines: Collection<String>): Set<String> = lines.filter { it.startsWith(NET) }.map { it.removePrefix(NET) }.toSet()

    /** `(name, canonical origin)` of a `secret` line, or null for any other line. */
    fun secretOf(line: String): Pair<String, String>? {
        if (!line.startsWith(SECRET)) return null
        val rest = line.removePrefix(SECRET)
        val i = rest.indexOf(AT)
        return if (i <= 0) null else rest.substring(0, i) to rest.substring(i + AT.length)
    }

    /**
     * The card's lines, sorted and de-duplicated (its fingerprint). From [featureLevel] 7 (`FL_FETCH`) a `net.fetch` capability gives one `net.fetch` line
     * per origin and one `secret` line per declared secret and origin, **from the capabilities only** (a source's `auth` adds nothing). Below 7 it is the bare kind, as before.
     */
    fun lines(card: JsonObject, featureLevel: Int = Elements.FEATURE_LEVEL): List<String> {
        val source = card.str("source")?.let(::canonicalSource)
        val out = sortedSetOf<String>()
        (card["capabilities"] as? JsonArray).orEmpty().forEach { c ->
            val o = c as? JsonObject ?: return@forEach
            when (val kind = o.str("kind")) {
                "ui.openApp" -> (o["packages"] as? JsonArray).orEmpty().forEach { p -> (p as? JsonPrimitive)?.content?.let { out += "ui.openApp $it" } }
                "ui.openUrl" -> if (source != null) out += "ui.openUrl $source"
                // #364: silent and never listed; it opens the launcher's own drawer and reaches nothing.
                "ui.openDrawer" -> {}
                null -> {}
                "net.fetch" -> if (featureLevel < Elements.FL_FETCH) out += kind else {
                    val origins = (o["origins"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.let(Origins::canonical) }
                    val secrets = (o["secrets"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                    origins.forEach { og -> out += netLine(og); secrets.forEach { s -> out += secretLine(s, og) } }
                }
                else -> out += kind
            }
        }
        return out.toList()
    }

    /** Lines that need the user's OK before the card goes live: `ui.openUrl` with a `source`, and (level 7) every `net.fetch` origin and `secret` line. */
    fun needsOk(line: String): Boolean = line.startsWith("ui.openUrl ") || line.startsWith(NET) || line.startsWith(SECRET)

    /**
     * Phone data + Internet combination (ux.md §17.1): prompts once even when each part was approved alone. Stage 3
     * has no `phone.*` or `net.fetch` kinds, so there is never a combination line yet.
     */
    @Suppress("UNUSED_PARAMETER")
    fun comboLine(lines: List<String>): String? = null

    private fun required(lines: List<String>): List<String> = lines.filter(::needsOk) + listOfNotNull(comboLine(lines))

    /** The state of one card. Off wins; otherwise live iff every line that needs OK is within the ceiling. */
    fun state(lines: List<String>, e: Entry?): Pair<State, List<String>> {
        val missing = required(lines).filter { it !in e?.ceiling.orEmpty() }
        val s = when {
            e?.off == true -> State.Off
            missing.isEmpty() -> State.Allowed
            e?.ceiling.orEmpty().isEmpty() -> State.NeedsApproval
            else -> State.NeedsApprovalAgain
        }
        return s to missing
    }

    /** Cards this phone shows (top-level and stack members; skipped ones have no consent state), with their status.json path. */
    fun cards(c: LauncherConfig, featureLevel: Int = Elements.FEATURE_LEVEL): List<Pair<String, JsonObject>> =
        Elements.walk(c, featureLevel).mapNotNull { w ->
            if (w.shown && Elements.typeOf(w.element, featureLevel) == Card) w.path to w.element else null
        }

    fun report(c: LauncherConfig, entries: Map<String, Entry>, featureLevel: Int = Elements.FEATURE_LEVEL): List<Status> = cards(c, featureLevel).map { (path, e) ->
        val id = e.str("id")!!
        val lines = lines(e, featureLevel)
        val (s, missing) = state(lines, entries[id])
        Status(id, path, e.str("title")?.takeIf { it.isNotBlank() } ?: id, s, lines, missing)
    }
}
