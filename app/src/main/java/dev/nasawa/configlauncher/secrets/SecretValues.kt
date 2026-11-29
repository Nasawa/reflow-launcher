package dev.nasawa.configlauncher.secrets

/** The most a secret value may hold: 4096 UTF-8 bytes, inclusive. RW-7b import reuses it. */
const val SECRET_VALUE_MAX_BYTES = 4096

/**
 * The one rule for what a typed or imported secret value may be (reflow-widgets.md §6.1). The entry sheet and
 * RW-7b import both go through [normalize]; [SecretStore.put] applies the same limits again, so nothing else can
 * store a value this refuses.
 */
object SecretValues {
    enum class Status { Ok, Empty, ControlCharacter, TooLong }

    /**
     * The result of [normalize]. [value] is the text to store, only when [status] is [Status.Ok]. It prints as its
     * status, never as the text, so a log line or a failed assertion can't leak it.
     */
    class Normalized internal constructor(val status: Status, val value: String?) {
        override fun toString() = "Normalized($status)"
    }

    /**
     * The characters trimmed from both ends, one explicit set that the Kotlin and any Python checker must both spell
     * out (Kotlin `trim()` and Python `strip()` differ): Unicode `White_Space` (U+0009 to U+000D, U+0020, U+0085,
     * U+00A0, U+1680, U+2000 to U+200A, U+2028, U+2029, U+202F, U+205F, U+3000) plus U+200B and U+FEFF. U+001C to
     * U+001F are not in it: they are control characters and are refused, not trimmed.
     */
    const val TRIM_SET = "\u0009\u000A\u000B\u000C\u000D\u0020\u0085\u00A0\u1680" +
        "\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200A\u2028\u2029\u202F\u205F\u3000" +
        "\u200B\uFEFF"

    /** [s] without leading and trailing characters of [TRIM_SET]. */
    fun trim(s: CharSequence): String {
        var a = 0
        var b = s.length
        while (a < b && s[a] in TRIM_SET) a++
        while (b > a && s[b - 1] in TRIM_SET) b--
        return s.subSequence(a, b).toString()
    }

    /**
     * Refused anywhere in a (trimmed) value: U+0000 to U+001F, U+007F, U+0080 to U+009F, U+2028 and U+2029 (a line
     * break in a header or a query value would split the request; U+0085, U+2028 and U+2029 are trimmed at the ends
     * but refused inside), and an unpaired surrogate (it can't be written as UTF-8: it would be stored as `?`, not
     * what was typed). All one status.
     */
    fun hasControl(s: CharSequence): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val n = c.code
            if (n < 0x20 || n in 0x7f..0x9f || n == 0x2028 || n == 0x2029) return true
            if (Character.isHighSurrogate(c)) { if (i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) i++ else return true }
            else if (Character.isLowSurrogate(c)) return true
            i++
        }
        return false
    }

    /** True when [s] is within [SECRET_VALUE_MAX_BYTES] UTF-8 bytes (inclusive). */
    fun fits(s: CharSequence): Boolean = utf8Length(s) <= SECRET_VALUE_MAX_BYTES

    /**
     * Leading and trailing characters of [TRIM_SET] are dropped (a paste often ends in a line break); spaces inside stay. After that
     * the value is refused, checking in this order so the sheet shows one error: empty, then over the cap in UTF-8
     * bytes (4096 passes), then a control character. A value that is both too long and has a control character is
     * [Status.TooLong].
     */
    fun normalize(typed: CharSequence): Normalized {
        val v = trim(typed)
        return when {
            v.isEmpty() -> Normalized(Status.Empty, null)
            !fits(v) -> Normalized(Status.TooLong, null)
            hasControl(v) -> Normalized(Status.ControlCharacter, null)
            else -> Normalized(Status.Ok, v)
        }
    }

    private fun utf8Length(s: CharSequence): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            n += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { i++; 4 }
                else -> 3
            }
            i++
        }
        return n
    }
}
