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
 *   decoding it**, so until the person picks Import no value has been turned into text. A bad name or origin is
 *   skipped here.
 * - [import] runs after Import, **before anything is written**. It decodes the values and judges each with
 *   [SecretValues.normalize] (the entry sheet's rule: the explicit trim set, not empty, at most
 *   [SECRET_VALUE_MAX_BYTES] UTF-8 bytes, no control character). A bad entry is skipped and the others still import. If
 *   no valid entry is left after both checks, the file is unreadable and nothing is written. Otherwise
 *   [SecretStore.putAll] writes them all-or-nothing: every value is encrypted in memory first and nothing is written
 *   unless all succeed.
 *
 * A file that isn't this shape (not JSON, an unknown key, a nested value, over [MAX_FILE_BYTES] bytes or
 * [MAX_ENTRIES] entries, or no valid row) is unreadable: nothing is listed or imported.
 */
object SecretImport {
    const val FILE = "secrets.import.json"
    /** 4 KiB, the same as the spec's cap for the file. */
    const val MAX_FILE_BYTES = 4096
    const val MAX_ENTRIES = 16

    /** How a row relates to what the phone already holds: nothing, the same `(name, origin)`, or the name for another origin (that one stays). */
    enum class Kind { New, Replace, OtherOrigin }

    /** One line of the sheet: names and origins only. [oldOrigin] is the existing origin for [Kind.OtherOrigin]. */
    data class Row(val name: String, val origin: String, val kind: Kind, val oldOrigin: String? = null)

    /**
     * An entry that can't be used (`warn_secret_import_skipped`). [index] is its place in `secrets` (0-based). [name]
     * is kept only when it passes the name rule and [origin] only when it canonicalizes, so a rejected name or origin
     * is never echoed. It never holds a value or says which part failed.
     */
    class Skipped(val index: Int, val name: String?, val origin: String?) {
        /** The status.json line: `"name" for origin`, `entries[N] for origin`, or either without ` for …`. */
        fun line(): String {
            val who = if (name != null) "\"$name\"" else "entries[$index]"
            val where = if (origin != null) " for ${SecretEntry.displayOrigin(origin)}" else ""
            return "secrets.import.json: $who$where has a name, origin or value that can't be used, so it was skipped. Fix that entry and add it in a new import file."
        }
        override fun toString() = "Skipped($index)"
    }

    sealed interface Peek {
        /** The entries that have a legal name and origin, in file order, one per `(name, origin)`. Never empty. [skipped] are the others. */
        class Rows(val rows: List<Row>, val skipped: List<Skipped> = emptyList()) : Peek
        /** The file can't be used as written; nothing is listed. [skipped] are the entries with a bad name or origin, if it parsed. */
        class Unreadable(val skipped: List<Skipped> = emptyList()) : Peek
    }

    /**
     * What [import] did. [unreadable]: not the right shape, or no valid entry left after both checks; nothing was
     * written. [failed] is non-zero only when the valid entries could not be stored (all of them are counted); then
     * nothing was imported (an encryption failure) or the file system failed partway ([partial]), and the file must stay.
     */
    class Result(val imported: Int, val skipped: List<Skipped>, val failed: Int, val unreadable: Boolean = false, val partial: Boolean = false) {
        override fun toString() = "Result(imported=$imported, skipped=${skipped.size}, failed=$failed, unreadable=$unreadable, partial=$partial)"
    }

    private class Bad : Exception()
    private class Entry(val index: Int, val name: String?, val origin: String?, val hasValue: Boolean, val value: String?)

    fun peek(bytes: ByteArray, store: SecretStore): Peek {
        val entries = try { parse(bytes, decodeValues = false, MAX_FILE_BYTES) } catch (_: Bad) { return Peek.Unreadable() }
        val seen = LinkedHashSet<Pair<String, String>>()
        val stored = store.refs()
        val rows = ArrayList<Row>()
        val skipped = ArrayList<Skipped>()
        for (e in entries) {
            val key = keyOf(e)
            if (key == null) { skipped += skippedOf(e); continue }
            if (!seen.add(key)) continue
            val (name, origin) = key
            val here = stored.any { it.name == name && it.origin == origin }
            val elsewhere = if (here) null else stored.firstOrNull { it.name == name }?.origin
            rows += Row(name, origin, when { here -> Kind.Replace; elsewhere != null -> Kind.OtherOrigin; else -> Kind.New }, elsewhere)
        }
        return if (rows.isEmpty()) Peek.Unreadable(skipped) else Peek.Rows(rows, skipped)
    }

    fun import(bytes: ByteArray, store: SecretStore): Result = import(bytes, store, MAX_FILE_BYTES)

    /** [fileCap] is only for tests (a larger file cap); the value cap itself is tested on [SecretValues.normalize]. */
    internal fun import(bytes: ByteArray, store: SecretStore, fileCap: Int): Result {
        val entries = try { parse(bytes, decodeValues = true, fileCap) } catch (_: Bad) { return Result(0, emptyList(), 0, unreadable = true) }
        // Last one wins when a file repeats a (name, origin): the same as importing them one after the other.
        val last = LinkedHashMap<Pair<String, String>, Entry>()
        val skipped = ArrayList<Skipped>()
        for (e in entries) { val k = keyOf(e); if (k == null) skipped += skippedOf(e) else last[k] = e }
        // The value rules, before anything is written: only entries that pass go on.
        val good = ArrayList<Pair<Pair<String, String>, String>>()
        for ((k, e) in last) {
            val v = e.value
            val n = if (!e.hasValue || v == null) null else SecretValues.normalize(v)
            if (n == null || n.status != SecretValues.Status.Ok) { skipped += Skipped(e.index, k.first, k.second); continue }
            good += k to n.value!!
        }
        skipped.sortBy { it.index }
        if (good.isEmpty()) return Result(0, skipped, 0, unreadable = true)
        return when (store.putAll(good.map { (k, v) -> SecretStore.Item(k.first, k.second, v) })) {
            SecretStore.BatchResult.Saved -> Result(good.size, skipped, 0)
            SecretStore.BatchResult.CommitFailed -> Result(0, skipped, good.size, partial = true)
            else -> Result(0, skipped, good.size)
        }
    }

    private fun keyOf(e: Entry): Pair<String, String>? {
        val name = e.name?.takeIf { Card.SECRET_NAME.matches(it) } ?: return null
        val origin = e.origin?.let { Origins.canonical(it) } ?: return null
        return name to origin
    }

    private fun skippedOf(e: Entry) = Skipped(e.index, e.name?.takeIf { Card.SECRET_NAME.matches(it) }, e.origin?.let { Origins.canonical(it) })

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
                out += entry(out.size)
                ws()
                when (next()) { ','.code -> ws(); ']'.code -> break; else -> throw Bad() }
            }
            ws(); expect('}'); ws()
            if (p != b.size) throw Bad()
            return out
        }

        private fun entry(index: Int): Entry {
            expect('{'); ws()
            var name: String? = null; var origin: String? = null; var hasValue = false; var value: String? = null
            val seen = HashSet<String>()
            if (peekc() == '}'.code) { p++; return Entry(index, null, null, false, null) }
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
            return Entry(index, name, origin, hasValue, value)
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
