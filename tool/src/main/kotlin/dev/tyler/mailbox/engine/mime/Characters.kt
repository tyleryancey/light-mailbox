package dev.tyler.mailbox.engine.mime

/** Marks that reorder the text around them. They can make "exe.pdf" out of "fdp.exe". */
internal fun turnsTextAround(c: Char): Boolean = c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

/** Takes no room on the screen and means nothing here. Marketing mail pads its first line with these. */
internal fun isPadding(c: Char): Boolean = c in PADDING

/** Joins or separates two letters, and so is spelling between them and padding anywhere else. */
internal fun isJoiner(c: Char): Boolean = c == '\u200C' || c == '\u200D'

/** White space, control characters, and letters that are drawn as nothing. */
internal fun isBlank(c: Char): Boolean = c.isWhitespace() || c.isISOControl() || c in BLANK_LETTERS

private const val PADDING = "\u200B\uFEFF\u034F\u00AD\u2060\u200E\u200F\u061C"
private const val BLANK_LETTERS = "\u3164\u115F\u1160\uFFA0\u2800"

/** [text] on one line: every run of white space and control characters is one space, with none at the ends. */
internal fun oneLine(text: String): String {
    val out = StringBuilder(text.length)
    var gap = false
    var joiner: Char? = null
    for (c in text) {
        when {
            isBlank(c) -> gap = true
            turnsTextAround(c) || isPadding(c) -> Unit
            isJoiner(c) -> joiner = c
            else -> {
                if (out.isNotEmpty()) if (gap) out.append(' ') else joiner?.let(out::append)
                gap = false
                joiner = null
                out.append(c)
            }
        }
    }
    return out.toString()
}
