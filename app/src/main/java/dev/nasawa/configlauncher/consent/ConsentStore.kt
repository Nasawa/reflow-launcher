package dev.nasawa.configlauncher.consent

import kotlinx.coroutines.flow.update
import dev.nasawa.configlauncher.config.Elements
import dev.nasawa.configlauncher.model.LauncherConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream

/**
 * #138 (S3-B): device-local approvals, in app-private storage (`filesDir/consent/consent.json`, temp + rename).
 * Never in the synced folder or status.json, so nothing that writes launcher.json can approve its own widget
 * (ux.md §17 A1, Q-D6).
 *
 * Per widget id it keeps the approval **ceiling** (a union of every line ever allowed; file edits never shrink it),
 * the sticky **off** switch and the Q-D5 **Always allow** sites (separate from the ceiling, never in the fingerprint).
 */
class ConsentStore(private val dir: File?, private val clock: () -> Long = System::currentTimeMillis,
                   /** RW-10: below [Elements.FL_FETCH] a card has no `net.fetch` or `secret` lines and none of this is reachable. Tests build it at 7. */
                   private val featureLevel: Int = Elements.FEATURE_LEVEL) {
    private val file = dir?.let { File(it, "consent.json") }
    private var entries: MutableMap<String, Consent.Entry> = load()
    private val _version = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** #142: bumps on every change, so the UI recomputes tiles and prompts. */
    val version: kotlinx.coroutines.flow.StateFlow<Int> = _version

    @Synchronized fun entries(): Map<String, Consent.Entry> = entries.toMap()
    @Synchronized fun entry(id: String): Consent.Entry? = entries[id]

    @Synchronized fun report(c: LauncherConfig): List<Consent.Status> = Consent.report(c, entries, featureLevel)

    /**
     * After every successful load: drop approvals for ids that left the file (GC), and fold a live card's silent
     * lines into its ceiling, so the ceiling lists everything it may use ("Approved on this phone") and a later
     * broadening reads `Needs your OK again`. Writes only when something changed.
     */
    @Synchronized fun settle(c: LauncherConfig) {
        val cards = Consent.cards(c, featureLevel)
        // Every id still in the file, shown or skipped: a card skipped for now (e.g. a newer `requires`) keeps its approval.
        val ids = c.elements.orEmpty().mapNotNull { (it["id"] as? JsonPrimitive)?.content }.toSet()
        // Remember what each element is while it is in the file, so a re-add can be compared with it (#502, row 166).
        for (e in c.elements.orEmpty()) (e["id"] as? JsonPrimitive)?.content?.let { seen[it] = ident(e) }
        // #303 §16.7.1: a held record whose card left the file is set aside (not GC'd).
        entries.forEach { (id, e) -> if (id !in ids && id in held && id !in aside) { aside[id] = e; (seen[id] ?: fromLines(e))?.let { asideIdent[id] = it } } }
        held.retainAll { it !in ids || it in aside }
        val next = entries.filterKeys { it in ids }.toMutableMap()
        // #502 (Archimedes, row 166): a set-aside approval whose element is in the file again (the agent re-added the id during an
        // Undo window) goes back to it, but only when the element id, provider, profile and consent scope (the origins and
        // entities the approval covers) are all unchanged, and the element is a shown card. Otherwise the re-added element
        // gets a fresh consent tile and the record stays aside. The hold ends here, so the window's release can't take it away.
        val byId = c.elements.orEmpty().mapNotNull { e -> (e["id"] as? JsonPrimitive)?.content?.let { it to e } }.toMap()
        for ((id, rec) in aside.toMap()) {
            val e = byId[id] ?: continue
            if (id in next) continue
            if (Elements.typeOf(e, featureLevel) != dev.nasawa.configlauncher.config.Card) continue
            val was = asideIdent[id] ?: continue
            if (ident(e) != was) continue
            next[id] = rec; aside.remove(id); asideIdent.remove(id); held -= id; holdGen.remove(id)
        }
        cards.forEach { (_, e) ->
            val id = (e["id"] as JsonPrimitive).content
            val lines = Consent.lines(e, featureLevel)
            var cur = next[id] ?: Consent.Entry()
            val now by lazy { clock() }
            if (cur.seen == null) cur = cur.copy(seen = now)
            // #142: quiet history for a narrowed or restyled card (§17.2, §17.6); a broadened one prompts instead.
            val look = Consent.look(e)
            val before = cur.lines
            if (before == null) cur = cur.copy(lines = lines, look = look)
            else if (before != lines || cur.look != look) {
                val events = (before - lines.toSet()).map { Consent.Event(now, Consent.Event.Kind.NoLonger, it) }
                    .ifEmpty { if (before == lines) listOf(Consent.Event(now, Consent.Event.Kind.Layout)) else emptyList() }
                cur = cur.copy(lines = lines, look = look, changed = now).logged(events)
            }
            val (s, _) = Consent.state(lines, cur)
            val silent = lines.filterNot(Consent::needsOk).toSet()
            if (s == Consent.State.Allowed && !cur.ceiling.containsAll(silent)) cur = cur.copy(ceiling = cur.ceiling + silent)
            next[id] = cur
        }
        if (next != entries) { entries = next; save() }
    }

    /** Held for an Undo window ([hold]); see [settle]. */
    private val held = mutableSetOf<String>()
    private val aside = mutableMapOf<String, Consent.Entry>()

    /**
     * #303 NW-6 (ux.md §16.7.1): keep [id]'s record (ceiling, Always allow, Turn off, history) through the Remove's
     * Undo window. **Call this before the Remove write**: [settle] runs inside that write and would GC the record.
     * The first settle without the card sets it aside: out of [entries], so a card the agent re-adds with the same id
     * starts from scratch unless provider, profile and consent scope are unchanged (#502, row 166); [restore] puts it back on Undo. In memory only (an app close = released).
     */
    @Synchronized fun hold(id: String): Boolean = (id in entries).also { if (it) { held += id; holdGen[id] = ++genSeq } }

    private var genSeq = 0L
    private val holdGen = mutableMapOf<String, Long>()
    /** #502 review: the token of [id]'s current hold (0 when never held). */
    @Synchronized fun holdToken(id: String): Long = holdGen[id] ?: 0L
    /** #502 review: [release] for the removal whose hold had [token]; a later removal of the same id has another token. */
    @Synchronized fun release(id: String, token: Long) {
        if (token <= 0L || holdGen[id] != token || id !in held) return
        release(id)
    }

    /** What a re-added element must keep to inherit a held approval: type, provider, profile, and the consent scope (origins, entities). */
    private data class Ident(val type: String?, val provider: String?, val profile: String?, val origins: Set<String>, val entities: Set<String>)
    private val seen = mutableMapOf<String, Ident>()
    private val asideIdent = mutableMapOf<String, Ident>()

    /** No settle saw the element (e.g. approved before the first load): a card, with the scope of the lines it last had. */
    private fun fromLines(e: Consent.Entry): Ident? = (e.lines ?: e.ceiling.toList()).let { l ->
        Ident("card", null, null, Consent.netOrigins(l) + l.filter { it.startsWith("ui.openUrl ") }.map { it.removePrefix("ui.openUrl ") },
            l.mapNotNull { Consent.secretOf(it)?.first }.toSet() + l.filter { it.startsWith("ui.openApp ") }.map { it.removePrefix("ui.openApp ") })
    }

    private fun ident(e: JsonObject): Ident {
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val content = e["content"] as? JsonObject
        val p = content?.get("provider") as? JsonObject
        val provider = p?.let { (it.s("package") ?: "") + "/" + (it.s("class") ?: "") }
        val profile = if (content != null) content.s("profile") ?: "personal" else null
        val lines = Consent.lines(e, featureLevel)
        val origins = Consent.netOrigins(lines) + lines.filter { it.startsWith("ui.openUrl ") }.map { it.removePrefix("ui.openUrl ") }
        val entities = lines.mapNotNull { Consent.secretOf(it)?.first }.toSet() + lines.filter { it.startsWith("ui.openApp ") }.map { it.removePrefix("ui.openApp ") }
        return Ident(e.s("type"), provider, profile, origins, entities)
    }

    /** Undo succeeded (call once the Undo write keeps the restore, before that write; #314 review): the record is back, no re-prompt. */
    @Synchronized fun restore(id: String) {
        val e = aside.remove(id) ?: run { if (id !in entries) held -= id; return }
        entries[id] = e
        save()
    }

    /** #314 GO follow-up: the Undo write after [restore] failed: the record goes aside again, still held. */
    @Synchronized fun setAside(id: String) {
        if (id !in held || id in aside) return
        val e = entries.remove(id) ?: return
        aside[id] = e
        save()
    }

    /** The Undo window ended without a successful Undo: the set-aside record is deleted (the normal GC). */
    @Synchronized fun release(id: String) { aside.remove(id); held -= id }

    @Synchronized fun isAside(id: String) = id in aside

    private fun Consent.Entry.logged(events: List<Consent.Event>) =
        if (events.isEmpty()) this else copy(history = (history + events).takeLast(Consent.HISTORY_MAX))
    private fun Consent.Entry.logged(kind: Consent.Event.Kind, arg: String? = null) = logged(listOf(Consent.Event(clock(), kind, arg)))

    /**
     * `Allow`: union the lines the user was [shown] into the ceiling and turn the widget on. Refused (false, nothing
     * written) unless the card in [current] still has exactly that fingerprint, so no caller can approve lines the
     * user didn't see, e.g. after a poll broadened the file while the sheet was open (#158 review).
     */
    @Synchronized fun allow(id: String, shown: List<String>, current: LauncherConfig): Boolean {
        val card = Consent.cards(current, featureLevel).firstOrNull { (_, e) -> (e["id"] as? JsonPrimitive)?.content == id }?.second ?: return false
        if (Consent.lines(card, featureLevel) != shown) return false
        val cur = entries[id] ?: Consent.Entry()
        update(id, cur.copy(ceiling = cur.ceiling + shown, off = false).logged(Consent.Event.Kind.Allowed))
        return true
    }

    /** `Turn off`: sticky, keeps the ceiling, so `Allow` restores without a prompt while the file stays within it. */
    @Synchronized fun turnOff(id: String) {
        val cur = entries[id] ?: Consent.Entry()
        if (!cur.off) update(id, cur.copy(off = true).logged(Consent.Event.Kind.TurnedOff))
    }

    /** `Allow` on the detail page when nothing is missing: back on with the same ceiling. */
    @Synchronized fun turnOn(id: String) {
        entries[id]?.takeIf { it.off }?.let { update(id, it.copy(off = false).logged(Consent.Event.Kind.TurnedOn)) }
    }

    /** `Forget approval` (widget detail): clears the ceiling and the Always-allow sites; the widget stays off. History stays. */
    @Synchronized fun forget(id: String) {
        val cur = entries[id] ?: Consent.Entry()
        update(id, cur.copy(ceiling = emptySet(), alwaysAllow = emptySet(), off = true).logged(Consent.Event.Kind.Forgotten))
    }

    /** Q-D5 "Always allow <host>" ticked on a tap confirm: [origin] is the canonical scheme + host. */
    @Synchronized fun alwaysAllow(id: String, origin: String) {
        val cur = entries[id] ?: Consent.Entry()
        if (origin !in cur.alwaysAllow) update(id, cur.copy(alwaysAllow = cur.alwaysAllow + origin).logged(Consent.Event.Kind.Always, origin))
    }

    /** `Remove` under `Always allowed sites`: taps to [origin] ask again. */
    @Synchronized fun removeAlways(id: String, origin: String) {
        val cur = entries[id] ?: return
        if (origin in cur.alwaysAllow) update(id, cur.copy(alwaysAllow = cur.alwaysAllow - origin).logged(Consent.Event.Kind.SiteRemoved, origin))
    }

    /**
     * `Undo` on the Turn off and site-removed snackbars: put back the approval as it was in [before], and drop the
     * [undone] history row. What the file changed meanwhile (lines, look, times) is kept.
     */
    @Synchronized fun undo(id: String, before: Consent.Entry, undone: Consent.Event.Kind) {
        val cur = entries[id] ?: return
        val history = if (cur.history.lastOrNull()?.kind == undone) cur.history.dropLast(1) else cur.history
        update(id, cur.copy(ceiling = before.ceiling, off = before.off, alwaysAllow = before.alwaysAllow, history = history))
    }

    /**
     * RW-10: **exactly** the origins the user approved for [id]: the `net.fetch` lines of its approval ceiling, nothing declared in the file that isn't in it.
     * This is what a fetch may reach, so the card's own `net.fetch` list is never read for it. Empty before an approval, and again after `Forget approval`.
     */
    @Synchronized fun approvedOrigins(id: String): Set<String> =
        if (featureLevel < Elements.FL_FETCH) emptySet() else Consent.netOrigins(entries[id]?.ceiling.orEmpty())

    @Synchronized fun isAlwaysAllowed(id: String, origin: String): Boolean = origin in entries[id]?.alwaysAllow.orEmpty()

    private fun update(id: String, e: Consent.Entry) {
        if (entries[id] == e) return
        entries[id] = e
        save()
    }

    private fun load(): MutableMap<String, Consent.Entry> = try {
        val root = file?.takeIf { it.isFile }?.let { Json.parseToJsonElement(it.readText()).jsonObject }
        root?.get("widgets")?.jsonObject?.mapValues { (_, v) ->
            val o = v.jsonObject
            fun set(k: String) = o[k]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
            fun long(k: String) = (o[k] as? JsonPrimitive)?.content?.toLongOrNull()
            Consent.Entry(set("ceiling"), o["off"]?.jsonPrimitive?.booleanOrNull == true, set("alwaysAllow"), long("seen"),
                (o["lines"] as? JsonArray)?.map { it.jsonPrimitive.content }, long("look")?.toInt(), long("changed"),
                (o["history"] as? JsonArray).orEmpty().mapNotNull { h ->
                    val ho = h as? JsonObject ?: return@mapNotNull null
                    val k = Consent.Event.Kind.of((ho["kind"] as? JsonPrimitive)?.content) ?: return@mapNotNull null
                    val at = (ho["at"] as? JsonPrimitive)?.content?.toLongOrNull() ?: return@mapNotNull null
                    Consent.Event(at, k, (ho["arg"] as? JsonPrimitive)?.content)
                })
        }?.toMutableMap() ?: mutableMapOf()
    } catch (_: Exception) {
        // An unreadable store asks again rather than guessing: every card that needs OK waits.
        mutableMapOf()
    }

    private fun save() {
        _version.update { it + 1 }
        val f = file ?: return
        val bytes = buildJsonObject {
            put("version", 1)
            put("widgets", JsonObject(entries.toSortedMap().mapValues { (_, e) ->
                buildJsonObject {
                    put("ceiling", JsonArray(e.ceiling.sorted().map { JsonPrimitive(it) }))
                    put("off", e.off)
                    put("alwaysAllow", JsonArray(e.alwaysAllow.sorted().map { JsonPrimitive(it) }))
                    e.seen?.let { put("seen", it) }
                    e.lines?.let { l -> put("lines", JsonArray(l.map { JsonPrimitive(it) })) }
                    e.look?.let { put("look", it) }
                    e.changed?.let { put("changed", it) }
                    if (e.history.isNotEmpty()) put("history", JsonArray(e.history.map { h ->
                        buildJsonObject { put("at", h.at); put("kind", h.kind.key); h.arg?.let { put("arg", it) } }
                    }))
                }
            }))
        }.toString().toByteArray(Charsets.UTF_8)
        try {
            dir!!.mkdirs()
            val tmp = File(dir, "consent.json.tmp")
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: Exception) { /* kept in memory; the next change retries */ }
    }
}
