package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.secrets.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream

/**
 * The one-time acknowledgement to send a secret over plain http (reflow-widgets.md §6.5, ux.md §17.13 `http_secret_*`), kept per
 * `(secret name, canonical origin)`. Device-local: it lives in `consent/` (excluded from backup and device transfer), is never
 * in a synced file, and is cleared by [forget] (**Forget secret** calls [SecretForget.forget]). Holds names and origins, never a value.
 *
 * [dir] null keeps it in memory (tests). An unreadable file asks again rather than guessing: nothing is acknowledged.
 */
class HttpSecretAcks(private val dir: File?) {
    private val file = dir?.let { File(it, FILE) }
    private var acks: MutableSet<SecretStore.Ref> = load()
    private val _version = MutableStateFlow(0)
    /** Bumps on every change. */
    val version: StateFlow<Int> = _version

    @Synchronized fun isAcknowledged(name: String, origin: String): Boolean = SecretStore.Ref(name, origin) in acks

    @Synchronized fun acknowledge(name: String, origin: String) {
        if (acks.add(SecretStore.Ref(name, origin))) save()
    }

    /** True if there was one. */
    @Synchronized fun forget(name: String, origin: String): Boolean = acks.remove(SecretStore.Ref(name, origin)).also { if (it) save() }

    private fun load(): MutableSet<SecretStore.Ref> = try {
        val f = file
        if (f == null || !f.isFile) mutableSetOf()
        else Json.parseToJsonElement(f.readText(Charsets.UTF_8)).jsonObject["acks"]!!.jsonArray.map {
            val o = it.jsonObject
            SecretStore.Ref(o["name"]!!.jsonPrimitive.content, o["origin"]!!.jsonPrimitive.content)
        }.toMutableSet()
    } catch (_: Exception) { mutableSetOf() }

    private fun save() {
        _version.update { it + 1 }
        val f = file ?: return
        val bytes = buildJsonObject {
            put("version", 1)
            put("acks", JsonArray(acks.sortedWith(compareBy({ it.origin }, { it.name })).map { r ->
                buildJsonObject { put("name", r.name); put("origin", r.origin) }
            }))
        }.toString().toByteArray(Charsets.UTF_8)
        try {
            dir!!.mkdirs()
            val tmp = File(dir, "$FILE.tmp")
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: Exception) { /* kept in memory; the next change retries */ }
    }

    companion object { const val FILE = "http-secret-acks.json" }
}

/**
 * **Forget secret**: the stored value and its http acknowledgement go together (§6.5). **RW-10's Forget secret must call this**, not
 * `SecretStore.forget` on its own: that would leave the acknowledgement behind, and a secret entered again for the same
 * `(name, origin)` would then be sent over http without asking. (`SecretEntry.forget`, a second path that skipped this, is removed.)
 */
object SecretForget {
    fun forget(store: SecretStore, acks: HttpSecretAcks, name: String, origin: String): Boolean {
        acks.forget(name, origin)
        return store.forget(name, origin)
    }
}
