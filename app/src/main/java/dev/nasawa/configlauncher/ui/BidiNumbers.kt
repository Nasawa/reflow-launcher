package dev.nasawa.configlauncher.ui

/**
 * #421: in an RTL paragraph a leading ASCII hyphen-minus is a European separator, so "-53.6" is drawn "53.6-".
 * A leading LRM (U+200E) makes the sign and the number one left-to-right run, so the minus stays on the left of the
 * digits. LRM is one of the two marks the displayed-text rules keep (reflow-widgets.md §4.3); the isolates
 * U+2066–U+2069 are removed there, so a mark is used rather than an isolate. Only a value that starts with "-"
 * followed by a digit or a decimal point is marked, and only when it is drawn: the stored and spoken text is unchanged.
 */
internal object BidiNumbers {
    const val LRM = '\u200E'

    fun forDisplay(text: String): String {
        if (text.length < 2 || text[0] != '-') return text
        val next = text[1]
        if (!next.isDigit() && next != '.') return text
        return LRM + text
    }
}
