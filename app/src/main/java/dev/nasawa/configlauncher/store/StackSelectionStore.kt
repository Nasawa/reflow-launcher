package dev.nasawa.configlauncher.store

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * #474 S3 (docs/design/widget-stacks.md §6): device-local active member selection per `widgetStack`,
 * keyed by stack id -> shown member id. Stored under `filesDir/widgets/` (excluded from cloud backup
 * and device-to-device transfer in `data_extraction_rules.xml`), never written to `launcher.json`.
 *
 * Survives activity recreation (app-scoped + on disk) and config reloads. If the saved member id is
 * absent, removed, or skipped, [active] falls back to the first shown member without mutating disk.
 */
class StackSelectionStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    private val entries: LinkedHashMap<String, String> = load()

    @Synchronized fun saved(stackId: String): String? = entries[stackId]

    /**
     * The active member id for [stackId]: the saved member id when it is in the shown candidates,
     * otherwise the first shown member (or the first member in [allMembers] if none are shown).
     */
    @Synchronized fun active(stackId: String, shownMembers: List<String>, allMembers: List<String> = shownMembers): String? {
        val candidates = shownMembers.ifEmpty { allMembers }
        val s = entries[stackId]
        return if (s != null && s in candidates) s else candidates.firstOrNull()
    }

    @Synchronized fun select(stackId: String, memberId: String) {
        if (entries[stackId] == memberId) return
        entries[stackId] = memberId
        save()
        _version.value++
    }

    @Synchronized fun clear(stackId: String) {
        if (entries.remove(stackId) == null) return
        save()
        _version.value++
    }

    private fun load(): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (!file.exists()) return out
        val obj = runCatching { json.parseToJsonElement(file.readText()) as? JsonObject }.getOrNull() ?: return out
        for ((k, v) in obj) {
            val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            out[k] = s
        }
        return out
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val obj = JsonObject(entries.mapValues { (_, v) -> JsonPrimitive(v) })
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(obj.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(obj.toString())
            tmp.delete()
        }
    }
}
