package dev.nasawa.configlauncher.secrets

import dev.nasawa.configlauncher.config.Card
import dev.nasawa.configlauncher.config.Origins

/**
 * The one-shot `secrets.import.json` (#367 RW-7b, reflow-widgets.md §6.6), apart from where the file lives and how it
 * is deleted ([SecretImportController]). Pure Kotlin, in memory only: no temp file, no log, no value in any message.
 *
 * ```json
 * { "secrets": [ { "name": "ha", "origin": "https://ha.example.com", "value": "…" } ] }
 * ```
 *
 * Two passes over the same bytes:
 * - [peek] is for the sheet. It finds each entry's `name` and `origin` and **steps over the `value` token without
 *   decoding it**, so until the person picks Import no value has been turned into text.
 * - [import] runs after Import. It decodes the values, judges each with [SecretValues.normalize] (the entry sheet's
 *   rule: trim, not empty, at most [SECRET_VALUE_MAX_BYTES] UTF-8 bytes, no control character), and writes each good
 *   one to the [SecretStore] as an overwrite by `(name, origin)`. A bad entry is skipped; the others still import.
 *
 * A file that isn't this shape (not JSON, an unknown key, a nested value, over [MAX_FILE_BYTES] bytes or
 * [MAX_ENTRIES] entries) is unreadable: nothing is listed or imported.
 */
object SecretImport {
    const val FILE = "secrets.import.json"
    /** 4 KiB, the same as the spec's cap for the file. */
    const val MAX_FILE_BYTES = 4096
    const val MAX_ENTRIES = 16

    /** How a row relates to what the phone already holds: nothing, the same `(name, origin)`, or the name at another origin. */
    enum class Kind { New, Replace, Rebind }

    /** One line of the sheet: names and origins only. [oldOrigin] is set for [Kind.Rebind]. */
    data class Row(val name: String, val origin: String, val kind: Kind, val oldOrigin: String? = null)

    sealed interface Peek {
        /** The entries that have a legal name and origin, in file order, one per `(name, origin)`. Never empty. */
        class Rows(val rows: List<Row>) : Peek
        /** The file can't be used as written; nothing is listed. */
        data object Unreadable : Peek
    }

    /**
     * What [import] did. [failed] counts values the Keystore couldn't seal: the file must stay, so a retry is safe.
     * [unreadable] is true when the file stopped being the right shape between [peek] and [import].
     */
    class Result(val imported: Int, val skipped: Int, val failed: Int, val unreadable: Boolean = false) {
        override fun toString() = "Result(imported=$imported, skipped=$skipped, failed=$failed, unreadable=$unreadable)"
    }

    private class Bad : Exception()
    private class Entry(val name: String?, val origin: String?, val hasValue: Boolean, val value: String?)

    fun peek(bytes: ByteArray, store: SecretStore): Peek {
        val entries = try { parse(bytes, decodeValues = false, MAX_FILE_BYTES) } catch (_: Bad) { return Peek.Unreadable }
        val seen = LinkedHashSet<Pair<String, String>>()
        val stored = store.refs()
        val rows = ArrayList<Row>()
        for (e in entries) {
            val key = keyOf(e) ?: continue
            if (!seen.add(key)) continue
            val (name, origin) = key
            val here = stored.any { it.name == name && it.origin == origin }
            val elsewhere = if (here) null else stored.firstOrNull { it.name == name }?.origin
            rows += Row(name, origin, when { here -> Kind.Replace; elsewhere != null -> Kind.Rebind; else -> Kind.New }, elsewhere)
        }
        return if (rows.isEmpty()) Peek.Unreadable else Peek.Rows(rows)
    }

    fun import(bytes: ByteArray, store: SecretStore): Result = import(bytes, store, MAX_FILE_BYTES)

    /** [fileCap] is only for tests: a value is capped at [SECRET_VALUE_MAX_BYTES], and a file at 4 KiB can't hold one that long, so the value rule is exercised with a bigger file cap. */
    internal fun import(bytes: ByteArray, store: SecretStore, fileCap: Int): Result {
        val entries = try { parse(bytes, decodeValues = true, fileCap) } catch (_: Bad) { return Result(0, 0, 0, unreadable = true) }
        // Last one wins when a file repeats a (name, origin): the same as importing them one after the other.
        val last = LinkedHashMap<Pair<String, String>, Entry>()
        var skipped = 0
        for (e in entries) { val k = keyOf(e); if (k == null) skipped++ else last[k] = e }
        var imported = 0; var failed = 0
        for ((k, e) in last) {
            val v = e.value
            if (!e.hasValue || v == null) { skipped++; continue }
            val n = SecretValues.normalize(v)
            if (n.status != SecretValues.Status.Ok) { skipped++; continue }
            when (store.put(k.first, k.second, n.value!!)) {
                SecretStore.PutResult.Saved -> imported++
                SecretStore.PutResult.Failed -> failed++
                else -> skipped++
            }
        }
        return Result(imported, skipped, failed)
    }

    private fun keyOf(e: Entry): Pair<String, String>? {
        val name = e.name?.takeIf { Card.SECRET_NAME.matches(it) } ?: return null
        val origin = e.origin?.let { Origins.canonical(it) } ?: return null
        return name to origin
    }

    // ---- a small reader for exactly this shape ----------------------------------------------------------------

    private fun parse(bytes: ByteArray, decodeValues: Boolean, fileCap: Int): List<Entry> {
        if (bytes.size > fileCap) throw Bad()
        return Reader(bytes, decodeValues).file()
    }

    private class Reader(val b: ByteArray, val decodeValues: Boolean) {
        var p = if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()) 3 else 0

        fun file(): List<Entry> {
            ws(); expect('{'); ws()
            if (string(true) != "secrets") throw Bad()
            ws(); expect(':'); ws(); expect('['); ws()
            val out = ArrayList<Entry>()
            if (peekc() == ']'.code) p++ else while (true) {
                if (out.size >= MAX_ENTRIES) throw Bad()
                out += entry()
                ws()
                when (next()) { ','.code -> ws(); ']'.code -> break; else -> throw Bad() }
            }
            ws(); expect('}'); ws()
            if (p != b.size) throw Bad()
            return out
        }

        private fun entry(): Entry {
            expect('{'); ws()
            var name: String? = null; var origin: String? = null; var hasValue = false; var value: String? = null
            val seen = HashSet<String>()
            if (peekc() == '}'.code) { p++; return Entry(null, null, false, null) }
            while (true) {
                val key = string(true) ?: throw Bad()
                if (!seen.add(key)) throw Bad()
                ws(); expect(':'); ws()
                when (key) {
                    "name" -> name = if (peekc() == '"'.code) string(true) else { scalar(); null }
                    "origin" -> origin = if (peekc() == '"'.code) string(true) else { scalar(); null }
                    "value" -> { hasValue = true; value = if (peekc() == '"'.code) string(decodeValues) else { scalar(); null } }
                    else -> throw Bad()
                }
                ws()
                when (next()) { ','.code -> ws(); '}'.code -> break; else -> throw Bad() }
            }
            return Entry(name, origin, hasValue, value)
        }

        private fun peekc(): Int = if (p < b.size) b[p].toInt() and 0xff else -1
        private fun next(): Int = peekc().also { if (it < 0) throw Bad(); p++ }
        private fun expect(c: Char) { if (next() != c.code) throw Bad() }
        private fun ws() { while (p < b.size && (b[p] == ' '.code.toByte() || b[p] == '\n'.code.toByte() || b[p] == '\r'.code.toByte() || b[p] == '\t'.code.toByte())) p++ }

        /** A number, `true`, `false` or `null`: stepped over, never kept. A nested object or array is not allowed. */
        private fun scalar() {
            val start = p
            while (p < b.size) {
                val c = b[p].toInt().toChar()
                if (c == ',' || c == '}' || c == ']' || c == ' ' || c == '\n' || c == '\r' || c == '\t') break
                if (c == '{' || c == '[' || c == '"') throw Bad()
                p++
            }
            if (p == start) throw Bad()
        }

        /**
         * A JSON string at [p]. With [decode] false the bytes are only scanned to find the closing quote (escapes are
         * honoured so a `\\"` doesn't end it) and null is returned: the text is never built. With [decode] true the
         * text is built; null comes back for bytes that aren't valid UTF-8 (the entry is then skipped, the secret is
         * never silently changed). A lone `\\uD800`-style surrogate is kept so the value rules refuse it.
         */
        fun string(decode: Boolean): String? {
            expect('"')
            val sb = if (decode) StringBuilder() else null
            val raw = if (decode) java.io.ByteArrayOutputStream() else null
            var ok = true
            fun flush() {
                if (raw == null || raw.size() == 0) return
                try {
                    sb!!.append(Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(raw.toByteArray())))
                } catch (_: java.nio.charset.CharacterCodingException) { ok = false }
                raw.reset()
            }
            while (true) {
                val c = next()
                when {
                    c == '"'.code -> { flush(); return if (sb != null && ok) sb.toString() else null }
                    c < 0x20 -> throw Bad()
                    c == '\\'.code -> {
                        val ch: Int = when (val e = next()) {
                            '"'.code, '\\'.code, '/'.code -> e
                            'b'.code -> 8; 'f'.code -> 12; 'n'.code -> 10; 'r'.code -> 13; 't'.code -> 9
                            'u'.code -> { var v = 0; repeat(4) { val h = Character.digit(next(), 16); if (h < 0) throw Bad(); v = v * 16 + h }; v }
                            else -> throw Bad()
                        }
                        if (sb != null) { flush(); sb.append(ch.toChar()) }
                    }
                    else -> raw?.write(c)
                }
            }
        }
    }
}
