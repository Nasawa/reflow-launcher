package dev.nasawa.configlauncher.widgetdata

import dev.nasawa.configlauncher.store.ConfigSource
import dev.nasawa.configlauncher.store.Stamp

/**
 * #139 (S3-D): reads each allowed card's data file and keeps the last good values (ux.md §17.9).
 *
 * - Only cards the caller lets through (consent `allowed`, `data.file` declared) are read. A card that isn't is
 *   forgotten here, so no data stays in memory for it.
 * - Polled with launcher.json (every 2 s in the foreground). A file is re-read when its stamp changes, every 5th poll
 *   anyway (coarse mtimes), or on [reload].
 * - Missing or unreadable: the last values are kept and the card is marked [Snapshot.problem] (`warn_data_missing`).
 *   On the first ever read there are no values, so bindings show `—`.
 * Not thread-safe: the engine calls it under its mutex.
 */
class WidgetDataReader(private val clock: () -> Long = System::currentTimeMillis, private val store: CardSnapshotStore? = null) {
    /**
     * What a card shows: the last good data (null before the first good read) and whether the last read failed.
     * [unreadable] is a file that is there but empty, mid-sync, too big or not valid (§4.6), as against missing;
     * [goodAt] is when the last good values were read (the as-of time when they carry no `updatedAt`).
     */
    data class Snapshot(val data: WidgetData.Data?, val problem: Boolean, val readAt: Long, val unreadable: Boolean = false, val goodAt: Long? = null)

    /** A card to read: its id and its path in launcher.json (for the warning). */
    data class Target(val id: String, val path: String)

    enum class Reload { Updated, Same, Ignored }

    private val snapshots = LinkedHashMap<String, Snapshot>()
    private val stamps = HashMap<String, Stamp?>()
    private var polls = 0

    fun snapshots(): Map<String, Snapshot> = LinkedHashMap(snapshots)

    /** Read [targets] as needed and drop everyone else. Returns true when any snapshot changed. */
    fun poll(src: ConfigSource, targets: List<Target>, force: Boolean = false): Boolean {
        val before = snapshots()
        val ids = targets.map { it.id }.toSet()
        snapshots.keys.retainAll(ids); stamps.keys.retainAll(ids)
        store?.retain(ids)
        val anyway = force || (++polls % 5 == 0)
        for (t in targets) read(src, t.id, anyway)
        return snapshots != before
    }

    /**
     * `ui.reload`: re-read [id] now. At most once every 2 s per widget (§17.9); extra taps do nothing ([Reload.Ignored]).
     * [Reload.Updated] when the values changed, so TalkBack can say `Updated` or `No new data`.
     */
    fun reload(src: ConfigSource, target: Target): Reload {
        val prev = snapshots[target.id]
        if (prev != null && clock() - prev.readAt < 2_000) return Reload.Ignored
        read(src, target.id, true)
        return if (snapshots[target.id]?.data?.hash != prev?.data?.hash) Reload.Updated else Reload.Same
    }

    private fun read(src: ConfigSource, id: String, anyway: Boolean) {
        val name = WidgetData.fileName(id) ?: return
        val prev = snapshots[id]
        val stamp = try { src.sidecarStamp(WidgetData.DIR, name) } catch (_: Exception) { null }
        if (!anyway && prev != null && stamp != null && stamp == stamps[id]) return
        var failed = false
        val bytes = try { src.readSidecar(WidgetData.DIR, name, WidgetData.MAX_BYTES) } catch (_: Exception) { failed = true; null }
        val parsed = bytes?.let(WidgetData::parse)
        stamps[id] = stamp
        val now = clock()
        snapshots[id] = when (parsed) {
            is WidgetData.Parsed.Ok -> {
                store?.save(id, bytes, parsed.data.hash)
                Snapshot(parsed.data, false, now, goodAt = now)
            }
            else -> {
                // §4.6: keep the last good values and their time; after a restart they come from the private copy.
                val kept = prev?.data?.let { it to prev.goodAt } ?: restored(id)
                Snapshot(kept?.first, true, now, unreadable = failed || bytes != null, goodAt = kept?.second)
            }
        }
    }

    private fun restored(id: String): Pair<WidgetData.Data, Long>? {
        val (bytes, at) = store?.load(id) ?: return null
        return (WidgetData.parse(bytes) as? WidgetData.Parsed.Ok)?.let { it.data to at }
    }

    /**
     * Cards whose last read failed. A missing file is `warn_data_missing`; a file that is there but can't be read is
     * the §4.6 sentence, with the last good values' as-of time ([asOfText] formats it) or "no last good values yet".
     * One line per card while the file stays bad, so once per file until it parses again.
     */
    fun warnings(targets: List<Target>, asOfText: (Long) -> String = DEFAULT_AS_OF): List<String> =
        targets.mapNotNull { t ->
            val s = snapshots[t.id]?.takeIf { it.problem } ?: return@mapNotNull null
            when {
                !s.unreadable -> WidgetData.missingWarning(t.path, t.id)
                s.data == null -> WidgetData.unreadableNoValuesWarning(t.path, t.id)
                else -> WidgetData.unreadableWarning(t.path, t.id, asOfText(lastGoodAsOf(s)))
            }
        }

    /**
     * #535 item 3: the as-of time of the last good values, as the card header computes it (reflow-widgets.md 5, C4): the
     * file's updatedAt clamped to no later than the time it was read (Snapshot.goodAt), else that read time. A future
     * updatedAt used to be written raw here while the header showed the clamped time.
     */
    internal fun lastGoodAsOf(s: Snapshot): Long {
        val read = s.goodAt ?: s.readAt
        return s.data?.updatedAt?.let { minOf(it, read) } ?: read
    }

    companion object {
        /** `21:06` in the system zone; the app passes the phone's 12/24-hour form. */
        val DEFAULT_AS_OF: (Long) -> String = { ms -> java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault())) }
    }
}
