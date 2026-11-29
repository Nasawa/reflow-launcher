package dev.nasawa.configlauncher.secrets

/**
 * A secret value in memory (reflow-widgets.md §6.2). It never prints: [toString] is a fixed mask, so an accidental
 * string template, log line or exception message can't carry the value. The only way to the text is [reveal], which
 * is meant to be called at request time, by the HTTP client, and nowhere else. [equals] is identity, so a value is
 * never compared (or put in a set) by content.
 */
class SecretValue(value: CharSequence) {
    private val chars: CharArray = CharArray(value.length) { value[it] }

    /** The text, for the one place that sends it. Never log, show, store in a URL or copy to the clipboard. */
    fun reveal(): String = String(chars)

    val length: Int get() = chars.size

    /** Best effort: overwrites the copy this object holds. Strings already made by [reveal] are not affected. */
    fun wipe() { chars.fill('\u0000') }

    override fun toString(): String = MASK
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = 0

    companion object { const val MASK = "[secret]" }
}
