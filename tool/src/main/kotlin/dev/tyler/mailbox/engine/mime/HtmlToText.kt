package dev.tyler.mailbox.engine.mime

import dev.tyler.mailbox.engine.Limits

/**
 * HTML mail as plain text, in one pass and without a tree. Good for letters, notices and receipts; rough on
 * heavy marketing mail. [cut] means the input stops short, so a tag or a reference left open at its end is
 * a piece of one and not text.
 */
fun htmlToText(html: String, cut: Boolean = false): String {
    val isCut = cut || html.length > Limits.HTML_FETCH_BYTES
    val input = html.take(Limits.HTML_FETCH_BYTES)
    val shown = HtmlReader(input, isCut, dropHidden = true).read()
    // Everything hidden means the guess was wrong about this message.
    return shown.ifEmpty { HtmlReader(input, isCut, dropHidden = false).read() }
}

private class HtmlReader(private val html: String, private val cut: Boolean, private val dropHidden: Boolean) {

    private class Open(val name: String, val unseen: Boolean, val sizeZero: Boolean, val pre: Boolean)

    private val out = StringBuilder()
    private val open = ArrayList<Open>()

    /** Elements open beyond [MAX_OPEN]. They are counted, not kept, and take after the last one kept. */
    private var uncounted = 0
    private val neverClosed = HashSet<String>()

    // White space waiting for the next character that shows. None of it is written before the first or after the last.
    private var breaks = 0
    private var gap = false
    private var bullet = false
    private var joiner = NONE

    private var at = 0

    /** The first ">" at or after the last tag looked at, or -1 when there are no more. */
    private var nextClose = html.indexOf('>')
    private var longLooks = 0

    fun read(): String {
        while (at < html.length) {
            when (val c = html[at]) {
                '<' -> markup()
                '&' -> reference()
                else -> { text(c); at += 1 }
            }
        }
        return out.toString()
    }

    // Text

    private fun text(c: Char) {
        val inside = open.lastOrNull()
        if (inside != null && (inside.unseen || inside.sizeZero)) {
            // Text where only tags belong: the head was never closed.
            if (inside.name != "head" || c.isWhitespace()) return
            open.removeAt(open.lastIndex)
        }
        when {
            c == '\n' && inside?.pre == true -> breaks = minOf(breaks + 1, 2)
            isBlank(c) -> gap = true
            turnsTextAround(c) || isPadding(c) -> Unit
            isJoiner(c) -> joiner = c
            else -> show(c)
        }
    }

    private fun show(c: Char) {
        if (out.isNotEmpty()) {
            if (breaks > 0) repeat(breaks) { out.append('\n') } else if (gap) out.append(' ')
        }
        // Between two letters it is spelling. Anywhere else it is padding.
        if (joiner != NONE && out.isNotEmpty() && breaks == 0 && !gap) out.append(joiner)
        joiner = NONE
        if (bullet) out.append("- ")
        breaks = 0
        gap = false
        bullet = false
        out.append(c)
    }

    private fun lineBreaks(count: Int) {
        breaks = maxOf(breaks, count)
    }

    private fun reference() {
        var end = at + 1
        while (end < html.length && end - at <= MAX_REFERENCE && (html[end].isLetterOrDigit() || (html[end] == '#' && end == at + 1))) end += 1
        if (end == html.length && cut) {
            at = end
            return
        }
        val name = html.substring(at + 1, end)
        val isClosed = end < html.length && html[end] == ';'
        val code = if (name.startsWith("#")) numbered(name) else HTML_ENTITIES[name]?.takeIf { isClosed || (it <= LAST_OLD_NAME && html.getOrNull(end) != '=') }
        if (code == null) {
            text('&')
            at += 1
        } else {
            for (c in Character.toChars(code)) text(c)
            at = if (isClosed) end + 1 else end
        }
    }

    /** "#8217" or "#x2019" as a code point. 128 to 159 are what windows-1252 has there. Null when it is no number. */
    private fun numbered(name: String): Int? {
        val isHex = name.startsWith("#x", ignoreCase = true)
        val digits = name.substring(if (isHex) 2 else 1)
        if (digits.isEmpty() || digits.any { Character.digit(it, if (isHex) 16 else 10) < 0 }) return null
        val code = digits.toIntOrNull(if (isHex) 16 else 10) ?: return REPLACEMENT
        return when (code) {
            in 128..159 -> decodeText(byteArrayOf(code.toByte()), "windows-1252")[0].code
            0, in 0xD800..0xDFFF -> REPLACEMENT
            else -> if (code <= Character.MAX_CODE_POINT) code else REPLACEMENT
        }
    }

    // Markup

    private fun markup() {
        val next = html.getOrNull(at + 1)
        when {
            html.startsWith("<!--", at) -> skipPast("-->", from = at + 2)
            next == '!' || next == '?' -> skipPast(">", from = at + 2)
            next == null && cut -> at = html.length
            next != null && (next in 'a'..'z' || next in 'A'..'Z') -> tag(nameFrom = at + 1, isEnd = false)
            next == '/' && html.getOrNull(at + 2).let { it == null || it.isLetter() } -> tag(nameFrom = at + 2, isEnd = true)
            else -> { text('<'); at += 1 }
        }
    }

    /** What is never closed runs to the end. */
    private fun skipPast(mark: String, from: Int) {
        val found = html.indexOf(mark, from)
        at = if (found < 0) html.length else found + mark.length
    }

    private fun tag(nameFrom: Int, isEnd: Boolean) {
        val end = tagEnd(nameFrom)
        if (end < 0) {
            if (html.length - at <= MAX_TAG || (cut && nextClose < 0)) {
                at = html.length
            } else {
                text('<')
                at += 1
            }
            return
        }
        var nameEnd = nameFrom
        while (nameEnd < end && !html[nameEnd].isWhitespace() && html[nameEnd] != '/') nameEnd += 1
        val name = html.substring(nameFrom, nameEnd).lowercase()
        val attributes = html.substring(nameEnd, end)
        at = end + 1
        if (isEnd) ended(name) else started(name, attributes)
    }

    /**
     * Where the tag closes, or -1. A ">" inside quotes does not count, unless the quote itself is never closed. A tag
     * can be very long when a picture is written into it, but one that is must have its quotes in order.
     */
    private fun tagEnd(from: Int): Int {
        val near = tagEnd(from, minOf(html.length, at + MAX_TAG), needQuotes = false)
        if (near >= 0 || nextClose < 0 || longLooks == LONG_LOOKS) return near
        longLooks += 1
        return tagEnd(from, html.length, needQuotes = true)
    }

    private fun tagEnd(from: Int, limit: Int, needQuotes: Boolean): Int {
        // Looked up once for all the tags in front of it, or many unfinished ones would each read to the limit.
        if (nextClose in 0 until from) nextClose = html.indexOf('>', from)
        if (nextClose < 0 || nextClose >= limit) return -1
        var quote = ' '
        var first = -1
        for (i in from until limit) {
            val c = html[i]
            if (c == '>') {
                if (quote == ' ') return i
                if (first < 0) first = i
            } else if (c == quote) {
                quote = ' '
            } else if (quote == ' ' && (c == '"' || c == '\'') && html[i - 1].let { it == '=' || it.isWhitespace() }) {
                quote = c
            }
        }
        return if (needQuotes) -1 else first
    }

    private fun started(name: String, attributes: String) {
        if (name in RAW_TEXT) {
            val close = if (name in neverClosed) -1 else html.indexOf("</$name", at, ignoreCase = true)
            if (close >= 0) at = close else if (name == "title") neverClosed.add(name) else at = html.length
            return
        }
        if (name !in HEAD_ONLY) closeThrough("head", within = emptySet())
        when (name) {
            "p" -> closeThrough("p", within = CELLS)
            "li" -> closeThrough("li", within = LISTS)
            "td", "th" -> { closeThrough("td", within = TABLE); closeThrough("th", within = TABLE) }
            "tr" -> closeThrough("tr", within = TABLE)
            else -> if (name in SPACED || name in LINES) closeThrough("p", within = CELLS)
        }
        layout(name)
        if (name == "li") bullet = !isUnseen()
        if (name in VOID || ':' in name) return
        if (open.size >= MAX_OPEN) {
            uncounted += 1
            return
        }
        val parent = open.lastOrNull()
        val style = if (dropHidden) Style.of(attributes) else Style.NONE
        open.add(Open(name, parent?.unseen == true || style.isHidden || name == "head", style.sizeZero ?: (parent?.sizeZero == true), parent?.pre == true || name == "pre"))
    }

    private fun ended(name: String) {
        if (uncounted > 0) {
            uncounted -= 1
        } else if (!closeThrough(name, within = if (name in TABLE_PARTS) TABLE else CELLS)) {
            return
        }
        if (name == "li") bullet = false
        layout(name)
    }

    private fun isUnseen(): Boolean = open.lastOrNull()?.let { it.unseen || it.sizeZero } == true

    private fun layout(name: String) {
        if (isUnseen()) return
        when (name) {
            "br" -> breaks = minOf(breaks + 1, 2)
            "td", "th" -> gap = true
            // A paragraph that only wraps the words of a list item.
            "p" -> lineBreaks(if (open.lastOrNull()?.name == "li") 1 else 2)
            in SPACED -> lineBreaks(2)
            in LINES -> lineBreaks(1)
        }
    }

    /** Closes the innermost [name] and all inside it. False when none is open, or one of [within] stands between. */
    private fun closeThrough(name: String, within: Set<String>): Boolean {
        for (i in open.indices.reversed()) {
            if (open[i].name == name) {
                while (open.size > i) open.removeAt(open.lastIndex)
                return true
            }
            if (open[i].name in within) return false
        }
        return false
    }

    /** What an inline style says about being seen. [sizeZero] is null when it does not set a font size. */
    private class Style(val isHidden: Boolean, val sizeZero: Boolean?) {
        companion object {
            val NONE = Style(isHidden = false, sizeZero = null)

            fun of(attributes: String): Style {
                val match = STYLE.find(attributes) ?: return NONE
                val css = match.groupValues.drop(1).first { it.isNotEmpty() }
                val rules = css.lowercase().split(';').associate { rule ->
                    rule.substringBefore(':').trim() to rule.substringAfter(':', "").substringBefore('!').trim()
                }
                val noHeight = isZero(rules["height"]) || isZero(rules["max-height"])
                val size = rules["font-size"] ?: rules["font"]?.let(::sizeIn)
                return Style(
                    isHidden = rules["display"] == "none" || (noHeight && rules["overflow"] == "hidden"),
                    // A share of nothing is still nothing.
                    sizeZero = if (isZero(size)) true else if (size == null || RELATIVE.containsMatchIn(size)) null else false,
                )
            }

            /** The size in the short form, "bold 14px/20px Arial". A number with no unit is a weight, unless it is 0. */
            private fun sizeIn(font: String): String? = font.split(' ', '/').find { SIZE.matches(it) }

            private fun isZero(value: String?): Boolean = value != null && ZERO.matches(value)

            private val STYLE = Regex("""(?:^|\s|["'])style\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s"'>]+))""", RegexOption.IGNORE_CASE)
            private val ZERO = Regex("""(?:0+(?:\.0*)?|\.0+)\s*(?:[a-z]+|%)?""")
            private val RELATIVE = Regex("""%|(?<!r)em$|inherit""")
            private val SIZE = Regex("""[\d.]+(?:[a-z]+|%)|0""")
        }
    }

    private companion object {
        const val MAX_OPEN = 256
        const val MAX_TAG = 8 * 1024

        /** The longest name has eight characters; the rest is room for zeros in front of a number. */
        const val MAX_REFERENCE = 16
        const val REPLACEMENT = 0xFFFD

        /** Names up to here are older than the rule that a semicolon must follow, and are still written without. */
        const val LAST_OLD_NAME = 255

        /** Looks past [MAX_TAG] for the end of a tag. Each may read all the rest, so there are only so many. */
        const val LONG_LOOKS = 16
        const val NONE = '\u0000'

        val RAW_TEXT = setOf("style", "script", "title")
        val HEAD_ONLY = setOf("head", "meta", "link", "base", "noscript", "template")
        val VOID = setOf("br", "hr", "img", "input", "meta", "link", "base", "col", "area", "wbr", "source", "embed", "param", "track", "html", "body")

        /** With a blank line around them. */
        val SPACED = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "hr", "ul", "ol", "dl", "pre")
        val LINES = setOf(
            "div", "table", "tr", "li", "dt", "dd", "center", "section", "article", "header", "footer", "main", "nav",
            "aside", "address", "form", "fieldset", "figure", "figcaption", "caption", "option",
        )
        val TABLE = setOf("table")
        val TABLE_PARTS = setOf("table", "tr", "td", "th", "tbody", "thead", "tfoot")
        val CELLS = setOf("table", "td", "th")
        val LISTS = setOf("ul", "ol", "table")
    }
}
