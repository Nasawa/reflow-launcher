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
     * U+0000 to U+001F and U+007F (a line break in a header or a query value would split the request), and an unpaired
     * surrogate (it can't be written as UTF-8: it would be stored as `?`, not what was typed). Both are one status.
     */
    fun hasControl(s: CharSequence): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.code < 0x20 || c.code == 0x7f) return true
            if (Character.isHighSurrogate(c)) { if (i + 1 < s.length && Character.isLowSurrogate(s[i + 1])) i++ else return true }
            else if (Character.isLowSurrogate(c)) return true
            i++
        }
        return false
    }

    /** True when [s] is within [SECRET_VALUE_MAX_BYTES] UTF-8 bytes (inclusive). */
    fun fits(s: CharSequence): Boolean = utf8Length(s) <= SECRET_VALUE_MAX_BYTES

    /**
     * Leading and trailing whitespace is dropped (a paste often ends in a line break); spaces inside stay. After that
     * the value is refused, checking in this order so the sheet shows one error: empty, then over the cap in UTF-8
     * bytes (4096 passes), then a control character. A value that is both too long and has a control character is
     * [Status.TooLong].
     */
    fun normalize(typed: CharSequence): Normalized {
        val v = typed.toString().trim()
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
