package dev.nasawa.configlauncher.fetch

import dev.nasawa.configlauncher.config.Origins
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.cert.X509Certificate

/**
 * #371 TOFU M1 (docs/design/tofu-https.md §4): the certificate pins a person chose for self-signed `https` origins, one per
 * canonical origin. Device-local: `filesDir/consent/cert-pins.json` (`consent/` is excluded from cloud backup and device
 * transfer), never in `launcher.json`, `status.json`, logs, History or the config folder. A fingerprint is not a secret, but it
 * is still never logged.
 *
 * **Fail closed.** A file that can't be read, isn't valid JSON, isn't an object with `version` 1 and a `pins` array, or has a
 * duplicate origin (at most one entry per origin) pins nothing. A single bad entry (not an object, an origin that isn't a
 * canonical `https://` origin, or a digest that isn't 64 uppercase hex digits) is ignored on its own. An unpinned origin waits
 * as `NeedsPin`; nothing is ever trusted because of a broken file. A broken file is left as it is on disk until the next change
 * by the person (`Trust` / `Forget`), which rewrites it from what was loaded.
 *
 * Writes are atomic: temp file, `fd.sync()`, rename (as [HttpSecretAcks]).
 */
class CertPins(private val dir: File?, private val clock: () -> Long = System::currentTimeMillis) {
    /** One stored pin. [trustedAt] is epoch ms, for information only. */
    data class Pin(val origin: String, val sha256: String, val trustedAt: Long)

    private val file = dir?.let { File(it, FILE) }
    private var pins: MutableMap<String, Pin> = load()
    /** True when the last write failed, so the next change writes again even if it changes nothing else. */
    private var unsaved = false
    private val _version = MutableStateFlow(0)
    /** Bumps on every change. */
    val version: StateFlow<Int> = _version.asStateFlow()

    /** The pinned digest (64 uppercase hex digits) for [origin], or null when it isn't pinned. [origin] may be any spelling. */
    @Synchronized fun pin(origin: String): String? = key(origin)?.let { pins[it]?.sha256 }

    /** Every stored pin, sorted by origin. */
    @Synchronized fun all(): List<Pin> = pins.values.sortedBy { it.origin }

    /**
     * Pins [sha256] for [origin]: the first pin, or a re-pin that replaces the old one. Only a sheet button the person tapped
     * (`Trust certificate` / `Trust new certificate`) may call this, with the fingerprint that sheet showed.
     * False, and nothing stored, when [origin] isn't an `https` origin or [sha256] isn't 64 hex digits.
     */
    @Synchronized fun trust(origin: String, sha256: String): Boolean {
        val k = key(origin) ?: return false
        val fp = CertFingerprint.normalize(sha256) ?: return false
        if (pins[k]?.sha256 == fp) { if (unsaved) save(); return true }
        pins[k] = Pin(k, fp, clock())
        save()
        return true
    }

    /** Removes the pin for [origin]. True if there was one. */
    @Synchronized fun forget(origin: String): Boolean {
        val k = key(origin) ?: return false
        if (pins.remove(k) == null) return false
        save()
        return true
    }

    /** The canonical `https` origin for any spelling, or null for `http` or anything that isn't an origin. */
    private fun key(origin: String): String? = Origins.canonical(origin)?.takeIf { it.startsWith(HTTPS) }

    private fun load(): MutableMap<String, Pin> {
        val out = LinkedHashMap<String, Pin>()
        val f = file ?: return out
        if (!f.exists()) return out
        if (!f.isFile) return out                                   // a directory in its place: broken, pins nothing
        val root = try {
            Json.parseToJsonElement(f.readText(Charsets.UTF_8)) as? JsonObject
        } catch (_: Exception) { null } ?: return out               // unreadable or invalid JSON: broken, pins nothing
        val version = root["version"] as? JsonPrimitive
        if (version == null || version.isString || version.content != "1") return out   // unknown version: pins nothing
        val list = root["pins"] as? JsonArray ?: return out
        val seen = HashSet<String>()
        val repeated = HashSet<String>()
        for (e in list) {
            val o = e as? JsonObject ?: continue
            val origin = (o["origin"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val sha = (o["sha256"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            if (!origin.startsWith(HTTPS) || Origins.canonical(origin) != origin) continue
            if (!CertFingerprint.isStored(sha)) continue
            if (origin in repeated) continue                         // seen twice already: that origin pins nothing
            if (!seen.add(origin)) { out.remove(origin); repeated.add(origin); continue }   // duplicate origin: that origin pins nothing
            val at = (o["trustedAt"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull() ?: 0L
            out[origin] = Pin(origin, sha, at)
        }
        return out
    }

    private fun save() {
        _version.value = _version.value + 1
        val d = dir ?: return
        val bytes = buildJsonObject {
            put("version", 1)
            put("pins", JsonArray(pins.values.sortedBy { it.origin }.map { p ->
                buildJsonObject { put("origin", p.origin); put("sha256", p.sha256); put("trustedAt", p.trustedAt) }
            }))
        }.toString().toByteArray(Charsets.UTF_8)
        val tmp = File(d, "$FILE.tmp")
        unsaved = true
        try {
            d.mkdirs()
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            if (!tmp.renameTo(file!!)) { file.delete(); if (!tmp.renameTo(file)) return }
            unsaved = false
        } catch (_: Exception) {
            /* kept in memory; the next change retries */
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        const val FILE = "cert-pins.json"
        private const val HTTPS = "https://"
    }
}

/**
 * #371 TOFU M1 (docs/design/tofu-https.md D1, §8.6): the SHA-256 of the **whole leaf certificate** (`SHA-256(leaf.encoded)`,
 * not of its public key) and how it is shown and spoken.
 */
object CertFingerprint {
    private val STORED = Regex("^[0-9A-F]{64}$")
    private val ANY_CASE = Regex("^[0-9A-Fa-f]{64}$")

    /** The digest as stored and compared: 64 uppercase hex digits, no colons. */
    fun of(leaf: X509Certificate): String = ofDer(leaf.encoded)

    /** The SHA-256 of [der] (a certificate's DER encoding) as 64 uppercase hex digits. */
    fun ofDer(der: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02X".format(it.toInt() and 0xff) }

    /** True for a digest exactly as it is written on disk: 64 uppercase hex digits. */
    fun isStored(s: String): Boolean = STORED.matches(s)

    /** [s] uppercased when it is 64 hex digits (either case); otherwise null. */
    fun normalize(s: String): String? = if (ANY_CASE.matches(s)) s.uppercase() else null

    /** Visual form (§8.6): colon-separated uppercase hex pairs, `A1:B2:…`. Null when [sha256] isn't a digest. */
    fun display(sha256: String): String? = normalize(sha256)?.chunked(2)?.joinToString(":")

    /**
     * TalkBack form (§8.6), "in pairs": space-separated hex characters grouped in comma-separated pairs,
     * `"A 1, B 2, C 3, …"`, so speech never reads colons as times or pairs such as `CA` / `DE` as abbreviations.
     */
    fun spoken(sha256: String): String? = normalize(sha256)?.chunked(2)?.joinToString(", ") { "${it[0]} ${it[1]}" }
}
