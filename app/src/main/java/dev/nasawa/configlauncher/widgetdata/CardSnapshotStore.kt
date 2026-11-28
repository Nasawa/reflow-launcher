package dev.nasawa.configlauncher.widgetdata

import java.io.File
import java.io.FileOutputStream

/**
 * #363 (reflow-widgets.md §4.6): the last good data file of each card, kept in app-private `filesDir/cards/<id>.json`
 * so a half-written or unreadable file after a restart still shows the last values. Never in the synced folder: the
 * launcher never writes there while loading, and a bad file is never repaired. Excluded from backup and device
 * transfer (`data_extraction_rules.xml`). Writes are temp + rename in this folder only.
 */
class CardSnapshotStore(private val dir: File) {
    private val saved = HashMap<String, String>()

    private fun file(id: String): File? = WidgetData.fileName(id)?.let { File(dir, it) }

    /** The bytes and when they were written, or null. */
    fun load(id: String): Pair<ByteArray, Long>? {
        val f = file(id)?.takeIf { it.isFile } ?: return null
        return try { f.readBytes() to f.lastModified() } catch (_: Exception) { null }
    }

    /** Keep [bytes] as [id]'s last good file (a no-op when they are what's stored). Failure is silent: it is a cache. */
    fun save(id: String, bytes: ByteArray, hash: String) {
        if (saved[id] == hash) return
        val f = file(id) ?: return
        try {
            if (!dir.isDirectory && !dir.mkdirs()) return
            val tmp = File(dir, "${f.name}.tmp")
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            if (tmp.renameTo(f)) saved[id] = hash else tmp.delete()
        } catch (_: Exception) { }
    }

    /**
     * Forget stored snapshots for cards that aren't live any more. Only files this store writes
     * (`<id>.json` and a leftover `<id>.json.tmp`) are deleted; anything else in the folder is left alone.
     */
    fun retain(ids: Set<String>) {
        saved.keys.retainAll(ids)
        dir.listFiles()?.forEach { f ->
            val id = ownedId(f.name) ?: return@forEach
            if (id !in ids) f.delete()
        }
    }

    /** The card id if [name] is `<id>.json` or `<id>.json.tmp` for a valid element id, else null. */
    private fun ownedId(name: String): String? {
        val id = when {
            name.endsWith(".json.tmp") -> name.removeSuffix(".json.tmp")
            name.endsWith(".json") -> name.removeSuffix(".json")
            else -> return null
        }
        return id.takeIf { WidgetData.fileName(it) == "$id.json" }
    }
}
