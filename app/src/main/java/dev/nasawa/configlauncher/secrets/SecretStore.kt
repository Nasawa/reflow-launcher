package dev.nasawa.configlauncher.secrets

import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.config.Origins
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * #366 RW-7: device-local secret values (reflow-widgets.md §6.1, §6.3, §6.4), in app-private `filesDir/secrets/`, one
 * record per `(name, canonical origin)`. The value is sealed by a [SecretCipher] (an `AndroidKeyStore` AES-GCM key in
 * the app) and never written in the clear, to the config folder, to `status.json`, to a log or to a backup
 * (`data_extraction_rules.xml` excludes `secrets/`).
 *
 * - **Key:** the secret name plus the canonical origin ([Origins]). The same `ha` for another origin is another secret,
 *   so one origin can never receive another origin's value. [get] canonicalises the request's origin and fails closed
 *   (null) on a name or origin that isn't legal, on no record, on a record whose own name or origin differs, and on a
 *   record the cipher won't open (the name and origin are in the GCM tag, so a record moved to another key is refused).
 * - **Overwrite:** [put] writes a temp file, syncs it and renames it over the record (atomic), so a crash leaves the old
 *   value or the new one. The new record carries no `rejected` flag, so re-entering clears it in the same rename.
 * - **Rejected:** [markRejected] (a 401 or 403) keeps the value and sets a flag in the record's header, so every card
 *   that uses it stops fetching until a re-enter (§6.3).
 * - **Retention:** nothing deletes a secret when its last widget leaves the file; only [forget] (`Forget secret`, §6.4).
 *
 * Nothing in this class logs, and no exception or result holds a value, a name or an origin.
 */
class SecretStore(private val dir: File, internal val cipher: SecretCipher) {
    /** A secret's key: the name and the canonical origin. Holds no value. */
    data class Ref(val name: String, val origin: String)

    enum class PutResult { Saved, BadName, BadOrigin, Empty, BadValue, TooLong, Failed }

    private val _version = MutableStateFlow(0)
    /** Bumps on every change, so the UI and the fetcher recompute (like `ConsentStore.version`). */
    val version: StateFlow<Int> = _version

    init { sweepTemps() }

    /** The key for [name] at [origin] (any spelling [Origins.canonical] accepts), or null if either is illegal. */
    fun ref(name: String, origin: String): Ref? {
        if (!Card.SECRET_NAME.matches(name)) return null
        return Origins.canonical(origin)?.let { Ref(name, it) }
    }

    /** The key for [name] at the origin of a request [url], or null (not an http(s) URL with a host, or a bad name). */
    fun refForUrl(name: String, url: String): Ref? {
        if (!Card.SECRET_NAME.matches(name)) return null
        return Origins.ofUrl(url)?.let { Ref(name, it) }
    }

    /**
     * Stores [value] for [name] at [origin], replacing any earlier value atomically and clearing `rejected`. The same
     * order as [SecretValues.normalize], the entry sheet's rule: surrounding whitespace is trimmed (and is not stored),
     * then the value is refused when empty, then over [SECRET_VALUE_MAX_BYTES] UTF-8 bytes (4096 passes), then when it
     * holds a control character (U+0000 to U+001F, U+007F): it goes into a header or a query, and a line break there
     * would split the request.
     */
    @Synchronized fun put(name: String, origin: String, value: CharSequence): PutResult {
        if (!Card.SECRET_NAME.matches(name)) return PutResult.BadName
        val o = Origins.canonical(origin) ?: return PutResult.BadOrigin
        val n = SecretValues.normalize(value)
        when (n.status) {
            SecretValues.Status.Empty -> return PutResult.Empty
            SecretValues.Status.TooLong -> return PutResult.TooLong
            SecretValues.Status.ControlCharacter -> return PutResult.BadValue
            SecretValues.Status.Ok -> Unit
        }
        sweepIfKeyGone()
        val plain = n.value!!.toByteArray(Charsets.UTF_8)
        try {
            val ref = Ref(name, o)
            val sealed = try { cipher.seal(plain, aad(ref)) } catch (_: SecretStoreException) { return PutResult.Failed }
            return if (write(ref, flags = 0, sealed = sealed)) { _version.update { it + 1 }; PutResult.Saved } else PutResult.Failed
        } finally { plain.fill(0) }
    }

    /** One value to store in a [putAll]. */
    class Item(val name: String, val origin: String, val value: CharSequence) {
        override fun toString() = "Item(${name})"
    }
    enum class BatchResult { Saved, Invalid, EncryptFailed, CommitFailed }

    /**
     * All-or-nothing (reflow-widgets.md §6.6): every item is judged and **encrypted in memory first**, and nothing is
     * written unless every one succeeds ([BatchResult.Invalid], [BatchResult.EncryptFailed]). Then each is written as
     * an overwrite by `(name, origin)`. If the file system fails partway through that commit ([BatchResult.CommitFailed]),
     * the writes already made stay: nothing is rolled back, the caller keeps its import file, and running it again is
     * safe because each write is an idempotent overwrite.
     */
    @Synchronized fun putAll(items: List<Item>): BatchResult {
        sweepIfKeyGone()
        val prepared = ArrayList<Pair<Ref, ByteArray>>(items.size)
        for (it in items) {
            if (!Card.SECRET_NAME.matches(it.name)) return BatchResult.Invalid
            val o = Origins.canonical(it.origin) ?: return BatchResult.Invalid
            val n = SecretValues.normalize(it.value)
            if (n.status != SecretValues.Status.Ok) return BatchResult.Invalid
            val plain = n.value!!.toByteArray(Charsets.UTF_8)
            try {
                val ref = Ref(it.name, o)
                prepared += ref to (try { cipher.seal(plain, aad(ref)) } catch (_: SecretStoreException) { return BatchResult.EncryptFailed })
            } finally { plain.fill(0) }
        }
        var wrote = false
        try {
            for ((ref, sealed) in prepared) {
                if (!write(ref, flags = 0, sealed = sealed)) return BatchResult.CommitFailed
                wrote = true
            }
        } finally { if (wrote) _version.update { it + 1 } }
        return BatchResult.Saved
    }

    /** The value for [name] at [origin], or null: missing, a bad key, a mismatched or unreadable record. Fails closed. */
    @Synchronized fun get(name: String, origin: String): SecretValue? = ref(name, origin)?.let(::open)

    /** As [get], for the origin of a request [url]. The client uses this, so a redirect to another origin finds nothing. */
    @Synchronized fun getForUrl(name: String, url: String): SecretValue? = refForUrl(name, url)?.let(::open)

    /**
     * Whether a record exists for the key **and opens**. A record the cipher can't open (the Keystore key was lost or
     * reset) is dead: it reads as missing, the same as [get], so the card says "needs this secret" and the user can
     * enter it again. The file is left alone (nothing deletes a secret but [forget]); the next [put] replaces it.
     */
    @Synchronized fun has(name: String, origin: String): Boolean = ref(name, origin)?.let { live(it) != null } == true

    /** Whether the stored value was refused by the origin (a 401 or 403) and is waiting for a re-enter. False when there is none, or it is dead. */
    @Synchronized fun isRejected(name: String, origin: String): Boolean = ref(name, origin)?.let { live(it)?.rejected } == true

    /** Marks the stored value `rejected` and keeps it (§6.3). False, and nothing written, when there is no record that opens (a dead one reads as missing, as [has] does). */
    @Synchronized fun markRejected(name: String, origin: String): Boolean {
        val ref = ref(name, origin) ?: return false
        val h = live(ref) ?: return false
        if (h.rejected) return true
        val bytes = h.bytes.copyOf().also { it[FLAGS_AT] = (it[FLAGS_AT].toInt() or REJECTED).toByte() }
        return writeBytes(ref, bytes).also { if (it) _version.update { v -> v + 1 } }
    }

    /** `Forget secret` (§6.4): deletes the record. True if one existed. */
    @Synchronized fun forget(name: String, origin: String): Boolean {
        val ref = ref(name, origin) ?: return false
        val gone = try { Files.deleteIfExists(fileOf(ref).toPath()) } catch (_: Exception) { false }
        if (gone) _version.update { it + 1 }
        return gone
    }

    /**
     * Every stored key whose record opens, sorted by name then origin. A dead record (lost Keystore key) is not listed,
     * as [has] is false for it. Each record is opened to check and the plaintext is wiped at once; names and origins
     * only are returned.
     */
    @Synchronized fun refs(): List<Ref> =
        (dir.listFiles { f -> f.name.endsWith(SUFFIX) }.orEmpty()).mapNotNull { f -> parse(f.readBytesOrNull())?.let { Ref(it.name, it.origin) } }
            .distinct().filter { live(it) != null }.sortedWith(compareBy({ it.name }, { it.origin }))

    // ---- record format: "RSEC" | version | flags | u16 nameLen | name | u16 originLen | origin | sealed (rest) ----
    // The `rejected` flag byte is deliberately unauthenticated and kept out of the GCM AAD: flipping it can only force
    // a re-enter (it never releases a value to another origin), and a write that clears it must not need the old key.

    private class Record(val name: String, val origin: String, val rejected: Boolean, val sealedAt: Int, val bytes: ByteArray)

    private fun open(ref: Ref): SecretValue? {
        val h = header(ref) ?: return null
        val sealed = h.bytes.copyOfRange(h.sealedAt, h.bytes.size)
        val plain = openPlain(sealed, aad(ref)) ?: return null
        return try { SecretValue(String(plain, Charsets.UTF_8)) } finally { plain.fill(0) }
    }

    /** The record for [ref] if it is well formed, is [ref]'s own, and the cipher opens it (the value is wiped again at once). */
    private fun live(ref: Ref): Record? {
        val h = header(ref) ?: return null
        val plain = openPlain(h.bytes.copyOfRange(h.sealedAt, h.bytes.size), aad(ref)) ?: return null
        plain.fill(0)
        return h
    }

    /**
     * [SecretCipher.open], with §6.3's key-loss rule: when the key is definitively gone the records it can't open
     * are deleted ([sweepLost]) and this one reads as missing; on any other failure the record stays and reads as
     * missing for this attempt only.
     */
    private fun openPlain(sealed: ByteArray, aad: ByteArray): ByteArray? =
        try { cipher.open(sealed, aad) } catch (_: KeyLostException) { sweepLost(); null }

    /** Before a write: if the key is gone, the old records are dead for good, so they go before a new key seals anything. */
    private fun sweepIfKeyGone() { if (cipher.keyIsGone()) sweepLost() }

    /**
     * Deletes every record the cipher definitively can't open (each delete is atomic), and announces the change so a
     * card asks for its secret again (`warn_secret_missing`). A record that does open, or one that fails any other way, stays.
     */
    private fun sweepLost() {
        var any = false
        for (f in dir.listFiles { f -> f.name.endsWith(SUFFIX) }.orEmpty()) {
            val r = parse(f.readBytesOrNull()) ?: continue
            val lost = try { cipher.open(r.bytes.copyOfRange(r.sealedAt, r.bytes.size), aad(Ref(r.name, r.origin)))?.fill(0); false } catch (_: KeyLostException) { true }
            if (lost && (try { Files.deleteIfExists(f.toPath()) } catch (_: Exception) { false })) any = true
        }
        if (any) _version.update { it + 1 }
    }

    /** The parsed record for [ref], only if its own name and origin are exactly [ref]'s. */
    private fun header(ref: Ref): Record? =
        parse(fileOf(ref).readBytesOrNull())?.takeIf { it.name == ref.name && it.origin == ref.origin }

    private fun parse(b: ByteArray?): Record? {
        if (b == null || b.size < HEADER_MIN) return null
        return try {
            val buf = ByteBuffer.wrap(b)
            for (m in MAGIC) if (buf.get() != m) return null
            if (buf.get().toInt() != VERSION) return null
            val flags = buf.get().toInt()
            val nameLen = buf.short.toInt() and 0xffff
            if (nameLen > 64 || nameLen > buf.remaining()) return null
            val name = ByteArray(nameLen).also { buf.get(it) }.toString(Charsets.UTF_8)
            if (buf.remaining() < 2) return null
            val originLen = buf.short.toInt() and 0xffff
            if (originLen > 300 || originLen >= buf.remaining()) return null
            val origin = ByteArray(originLen).also { buf.get(it) }.toString(Charsets.UTF_8)
            Record(name, origin, flags and REJECTED != 0, buf.position(), b)
        } catch (_: Exception) { null }
    }

    private fun encode(ref: Ref, flags: Int, sealed: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            write(MAGIC); writeByte(VERSION); writeByte(flags)
            val n = ref.name.toByteArray(Charsets.UTF_8); writeShort(n.size); write(n)
            val o = ref.origin.toByteArray(Charsets.UTF_8); writeShort(o.size); write(o)
            write(sealed)
        }
        return out.toByteArray()
    }

    private fun write(ref: Ref, flags: Int, sealed: ByteArray) = writeBytes(ref, encode(ref, flags, sealed))

    /** Temp file in the same folder, synced, then an atomic rename over the record. The temp is removed on any failure. */
    private fun writeBytes(ref: Ref, bytes: ByteArray): Boolean {
        val tmp = File(dir, "${fileOf(ref).name}.${random.nextLong().toULong().toString(16)}$TEMP")
        return try {
            dir.mkdirs()
            FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
            Files.move(tmp.toPath(), fileOf(ref).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: Exception) {
            runCatching { tmp.delete() }
            false
        }
    }

    private fun fileOf(ref: Ref) = File(dir, fileName(ref))

    /** A temp from a run that died mid-write: never a record (wrong suffix), so it is just removed. */
    private fun sweepTemps() { dir.listFiles { f -> f.name.endsWith(TEMP) }?.forEach { runCatching { it.delete() } } }

    private fun File.readBytesOrNull(): ByteArray? = try { if (isFile && length() <= MAX_FILE) readBytes() else null } catch (_: Exception) { null }

    companion object {
        private const val MAX_FILE = 16 * 1024L
        private const val SUFFIX = ".sec"
        private const val TEMP = ".tmp"
        private val MAGIC = byteArrayOf('R'.code.toByte(), 'S'.code.toByte(), 'E'.code.toByte(), 'C'.code.toByte())
        private const val VERSION = 1
        private const val FLAGS_AT = 5
        private const val REJECTED = 1
        private const val HEADER_MIN = 4 + 1 + 1 + 2 + 2
        private val random = SecureRandom()

        /** The record's file name: a hash of the key, so a folder listing names neither the secret nor the origin. */
        internal fun fileName(ref: Ref): String =
            MessageDigest.getInstance("SHA-256").digest("${ref.name}\u0000${ref.origin}".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) } + SUFFIX

        /** What the tag covers: the key itself, so a record copied to another `(name, origin)` can't be opened. */
        internal fun aad(ref: Ref): ByteArray = "reflow-secret-v1\u0000${ref.name}\u0000${ref.origin}".toByteArray(Charsets.UTF_8)
    }
}
