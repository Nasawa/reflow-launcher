package dev.nasawa.configlauncher.fetch

/**
 * The code part of source lines, for the "this file never uses X" scan tests: a `//` that sits **inside a string literal** (a URL such as `"https://example.com"`, a raw string, an
 * escaped quote, a `'"'` character literal) does not start a comment, so a banned word later on the same line is still seen. One instance per file (a raw string can run over
 * several lines); feed it the lines in order. Block comments are the caller's.
 */
class CodeScan {
    private var inRaw = false

    fun code(line: String): String {
        var i = 0; var inStr = false
        while (i < line.length) {
            val c = line[i]
            when {
                inRaw -> if (line.startsWith("\"\"\"", i)) { inRaw = false; i += 3 } else i++
                inStr -> when (c) { '\\' -> i += 2; '"' -> { inStr = false; i++ }; else -> i++ }
                line.startsWith("\"\"\"", i) -> { inRaw = true; i += 3 }
                c == '"' -> { inStr = true; i++ }
                c == '\'' -> {
                    // 'x' or '\x' (or '\u0041'): a character literal, so a `"` or `/` in it is not a string start or a comment
                    val end = if (line.getOrNull(i + 1) == '\\') line.indexOf('\'', i + 2) else if (line.getOrNull(i + 2) == '\'') i + 2 else -1
                    i = if (end > 0) end + 1 else i + 1
                }
                line.startsWith("//", i) -> return line.substring(0, i)
                else -> i++
            }
        }
        return line
    }
}
