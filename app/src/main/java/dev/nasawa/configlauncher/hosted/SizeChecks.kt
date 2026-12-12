package dev.nasawa.configlauncher.hosted

import android.content.SharedPreferences

/**
 * #444 / #482: the last §16.5 size check of each hosted widget (`elements[].id` → the placement and provider it was run for,
 * and its [HostedWidgets.Range], or null for "in range"). Held in memory and mirrored to app-private preferences, so it
 * survives a restart of the process. Callers lock on the instance around a read-modify-write; each call is atomic on its own.
 */
internal class SizeChecks(private val prefs: SharedPreferences?) {
    class Entry(val key: String, val range: HostedWidgets.Range?)

    private val map = HashMap<String, Entry>()

    init {
        prefs?.all?.forEach { (id, v) -> decode(v as? String)?.let { map[id] = it } }
    }

    @Synchronized fun get(id: String): Entry? = map[id]

    @Synchronized fun put(id: String, key: String, range: HostedWidgets.Range?) {
        val old = map[id]
        if (old != null && old.key == key && old.range == range) return
        map[id] = Entry(key, range)
        prefs?.edit()?.putString(id, encode(key, range))?.apply()
    }

    @Synchronized fun remove(id: String) {
        if (map.remove(id) != null) prefs?.edit()?.remove(id)?.apply()
    }

    /** Drops every widget that is not in [ids] (a removed widget, so a re-added id is checked afresh). */
    @Synchronized fun retainAll(ids: Set<String>) {
        val gone = map.keys.filter { it !in ids }
        if (gone.isEmpty()) return
        gone.forEach { map.remove(it) }
        prefs?.edit()?.apply { gone.forEach { remove(it) } }?.apply()
    }

    private fun encode(key: String, r: HostedWidgets.Range?): String =
        key + SEP + (if (r == null) "-" else (if (r.below) "b" else "a") + ":" + r.limitW + ":" + r.limitH)

    private fun decode(s: String?): Entry? {
        val i = s?.lastIndexOf(SEP) ?: return null
        if (i < 0) return null
        val key = s.substring(0, i)
        val code = s.substring(i + 1)
        if (code == "-") return Entry(key, null)
        val p = code.split(":")
        if (p.size != 3 || (p[0] != "b" && p[0] != "a")) return null
        val w = p[1].toIntOrNull() ?: return null
        val h = p[2].toIntOrNull() ?: return null
        return Entry(key, HostedWidgets.Range(p[0] == "b", w, h))
    }

    companion object {
        const val PREFS = "widget_size_checks"
        private const val SEP = '\n'
    }
}
