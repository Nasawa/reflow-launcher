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

    /** U+0000 to U+001F and U+007F. A line break in a header or a query value would split the request. */
    fun hasControl(s: CharSequence): Boolean = s.any { it.code < 0x20 || it.code == 0x7f }

    /** True when [s] is within [SECRET_VALUE_MAX_BYTES] UTF-8 bytes (inclusive). */
    fun fits(s: CharSequence): Boolean = utf8Length(s) <= SECRET_VALUE_MAX_BYTES

    /**
     * Leading and trailing whitespace is dropped (a paste often ends in a line break); spaces inside stay. After that
     * the value is refused when empty, when it holds a control character, or when it is over the cap in UTF-8 bytes.
     */
    fun normalize(typed: CharSequence): Normalized {
        val v = typed.toString().trim()
        return when {
            v.isEmpty() -> Normalized(Status.Empty, null)
            hasControl(v) -> Normalized(Status.ControlCharacter, null)
            !fits(v) -> Normalized(Status.TooLong, null)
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
