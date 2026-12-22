package dev.tyler.mailbox.engine.mime

/** Marks that reorder the text around them. They can make "exe.pdf" out of "fdp.exe". */
internal fun turnsTextAround(c: Char): Boolean = c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

/** Takes no room on the screen and means nothing. Marketing mail pads its first line with these. */
internal fun isPadding(c: Char): Boolean = c == '\u200B' || c == '\uFEFF' || c == '\u034F' || c == '\u00AD' || c == '\u2060'

/** Joins or separates letters, and so is spelling after a letter and padding anywhere else. */
internal fun isJoiner(c: Char): Boolean = c in '\u200C'..'\u200F'

/** [text] on one line: every run of white space and control characters is one space, with none at the ends. */
internal fun oneLine(text: String): String {
    val out = StringBuilder(text.length)
    var gap = false
    for (c in text) {
        if (c.isWhitespace() || c.isISOControl()) {
            gap = true
        } else if (!turnsTextAround(c) && !isPadding(c)) {
            if (gap && out.isNotEmpty()) out.append(' ')
            gap = false
            out.append(c)
        }
    }
    return out.toString()
}
