package dev.tyler.mailbox.engine.mime

import dev.tyler.mailbox.engine.Limits

/**
 * HTML mail as text, in one pass and without a tree, with marks for bold and headings (see [readMarks]). [cut] means
 * the input stops short, so a tag or a reference left open at its end is a piece of one and not text.
 */
fun htmlToText(html: String, cut: Boolean = false): String {
    val isCut = cut || html.length > Limits.HTML_FETCH_BYTES
    val input = html.take(Limits.HTML_FETCH_BYTES)
    val shown = HtmlReader(input, isCut, dropHidden = true).read()
    // Everything hidden means the guess was wrong about this message.
    return shortAddresses(shown.ifEmpty { HtmlReader(input, isCut, dropHidden = false).read() })
}

private class HtmlReader(private val html: String, private val cut: Boolean, private val dropHidden: Boolean) {

    private class Open(val name: String, val unseen: Boolean, val sizeZero: Boolean, val pre: Boolean, val mark: Char, val cell: Cell?) {
        /** The last cell closed directly inside this one that had something in it. */
        var lastCell: Cell? = null
    }

    /**
     * A cell of a table, and the one [before] it in its row. A line break goes between the two as the second begins.
     * Once that is complete and both turn out to be short, the break becomes a dot, and they share a line.
     */
    private class Cell(val before: Cell?) {
        var start = -1
        var breakAt = -1
        var length = 0
        var isOneLine = false
    }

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

    /** The mark that the last character shown stands under. */
    private var mark = PLAIN

    /** Some of the open cells have nothing in them yet. */
    private var cellsWait = false

    /** The last thing shown was the end of a line that cells share. */
    private var afterSharedLine = false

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
        while (open.isNotEmpty()) close()
        if (mark != PLAIN) out.append(PLAIN)
        return out.toString()
    }

    // Text

    private fun text(c: Char) {
        val inside = open.lastOrNull()
        if (inside != null && (inside.unseen || inside.sizeZero)) {
            // Text where only tags belong: the head was never closed.
            if (inside.name != "head" || c.isWhitespace()) return
            close()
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
        val wanted = open.lastOrNull()?.mark ?: PLAIN
        if (mark != PLAIN && wanted != mark) out.append(PLAIN)
        val next = if (cellsWait) open.find { it.cell?.start == -1 && it.cell.before != null }?.cell else null
        if (next != null) {
            // After a tall one there is a blank line, or two columns would read as one list.
            breaks = maxOf(breaks, if (next.before?.isOneLine == true) 1 else 2)
            next.breakAt = out.length
        }
        if (out.isNotEmpty()) {
            if (breaks > 0) repeat(breaks) { out.append('\n') } else if (gap) out.append(' ')
        }
        // Between two letters it is spelling. Anywhere else it is padding.
        if (joiner != NONE && out.isNotEmpty() && breaks == 0 && !gap) out.append(joiner)
        joiner = NONE
        if (cellsWait) {
            for (one in open) if (one.cell?.start == -1) one.cell.start = out.length
            cellsWait = false
        }
        if (bullet) out.append("- ")
        if (wanted != PLAIN && wanted != mark) out.append(wanted)
        mark = wanted
        breaks = 0
        gap = false
        bullet = false
        afterSharedLine = false
        out.append(c)
    }

    private fun lineBreaks(count: Int) {
        breaks = maxOf(breaks, if (cellsWait && afterSharedLine) 1 else count)
    }

    private fun reference() {
        val end = referenceEnd(html, at)
        if (end == html.length && cut) {
            at = end
            return
        }
        val code = codeOf(html, at, end)
        if (code == null) {
            text('&')
            at += 1
        } else {
            for (c in Character.toChars(code)) text(c)
            at = if (html.getOrNull(end) == ';') end + 1 else end
        }
    }

    /** Where the name that follows the "&" at [from] ends. */
    private fun referenceEnd(source: String, from: Int): Int {
        var end = from + 1
        while (end < source.length && end - from <= MAX_REFERENCE && (source[end].isLetterOrDigit() || (source[end] == '#' && end == from + 1))) end += 1
        return end
    }

    /** The code point it stands for, or null when it is only an "&". */
    private fun codeOf(source: String, from: Int, end: Int): Int? {
        val name = source.substring(from + 1, end)
        return if (name.startsWith("#")) numbered(name) else HTML_ENTITIES[name]?.takeIf { source.getOrNull(end) == ';' || (it <= LAST_OLD_NAME && source.getOrNull(end) != '=') }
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
        if (name == "img") picture(attributes)
        if (name == "li") bullet = !isUnseen()
        if (name in VOID || ':' in name) return
        if (open.size >= MAX_OPEN) {
            uncounted += 1
            return
        }
        val parent = open.lastOrNull()
        val style = Style.of(attributes)
        val cell = if (name == "td" || name == "th") Cell(parent?.lastCell) else null
        if (cell != null) cellsWait = true
        open.add(Open(
            name,
            unseen = parent?.unseen == true || (dropHidden && style.isHidden) || name == "head",
            sizeZero = dropHidden && (style.sizeZero ?: (parent?.sizeZero == true)),
            pre = parent?.pre == true || name == "pre",
            mark = markOf(name, style, parent?.mark ?: PLAIN),
            cell = cell,
        ))
    }

    private fun markOf(name: String, style: Style, around: Char): Char = when {
        around == HEADING || name in HEADINGS -> HEADING
        style.isBold != null -> if (style.isBold) BOLD else PLAIN
        name == "b" || name == "strong" || name == "th" -> BOLD
        else -> around
    }

    /** What is said of a picture, in brackets. An emoji is often sent as one, and is shown as itself. */
    private fun picture(attributes: String) {
        // The text size does not matter to a picture, and is often 0 around one.
        if (open.lastOrNull()?.unseen == true || (dropHidden && Style.of(attributes).isHidden)) return
        val said = attributesOf(attributes)
        if (said["width"].isDot() || said["height"].isDot()) return
        val words = oneLine(withoutReferences(said["alt"].orEmpty())).filterNot { turnsTextAround(it) || isPadding(it) }
        when {
            words.none { it.isLetterOrDigit() } -> if (words.any { it.isSurrogate() || Character.getType(it) == Character.OTHER_SYMBOL.toInt() }) words.forEach(::show)
            words.lowercase() in SAYS_NOTHING || FILE_NAME.matches(words) || "://" in words -> Unit
            else -> {
                gap = true
                val shown = if (words.length <= MAX_WORDS) words else words.take(MAX_WORDS).trimEnd { it.isHighSurrogate() } + "\u2026"
                for (c in "[$shown]") if (c == ' ') gap = true else show(c)
                gap = true
            }
        }
    }

    /** A picture of one or two pixels is there to be fetched, not seen. */
    private fun String?.isDot(): Boolean = this?.removeSuffix("px")?.trim()?.toIntOrNull()?.let { it <= 2 } == true

    private fun withoutReferences(value: String): String {
        val words = StringBuilder()
        var i = 0
        while (i < value.length && words.length <= MAX_WORDS * 2) {
            val end = if (value[i] == '&') referenceEnd(value, i) else i
            val code = if (value[i] == '&') codeOf(value, i, end) else null
            if (code == null) words.append(value[i]) else words.appendCodePoint(code)
            i = if (code == null) i + 1 else if (value.getOrNull(end) == ';') end + 1 else end
        }
        return words.toString()
    }

    /** The first of each name counts. */
    private fun attributesOf(source: String): Map<String, String> {
        val found = HashMap<String, String>()
        var i = 0
        while (i < source.length) {
            while (i < source.length && (source[i].isWhitespace() || source[i] == '/')) i += 1
            val from = i
            while (i < source.length && !source[i].isWhitespace() && source[i] != '/' && (source[i] != '=' || i == from)) i += 1
            val name = source.substring(from, i).lowercase()
            while (i < source.length && source[i].isWhitespace()) i += 1
            if (source.getOrNull(i) != '=') continue
            i += 1
            while (i < source.length && source[i].isWhitespace()) i += 1
            val quote = source.getOrNull(i).takeIf { it == '"' || it == '\'' }
            if (quote != null) i += 1
            val start = i
            while (i < source.length && (if (quote != null) source[i] != quote else !source[i].isWhitespace())) i += 1
            val value = source.substring(start, i)
            found.putIfAbsent(name, if (quote == null && i == source.length) value.removeSuffix("/") else value)
            i += 1
        }
        return found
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
                while (open.size > i) close()
                return true
            }
            if (open[i].name in within) return false
        }
        return false
    }

    /** Closes the innermost element. */
    private fun close() {
        val cell = open.removeAt(open.lastIndex).cell ?: return
        // An empty cell only makes room between two others.
        if (cell.start < 0) return
        cell.length = out.length - cell.start
        cell.isOneLine = out.indexOf("\n", cell.start) < 0
        val before = cell.before
        val fits = before != null && before.isOneLine && cell.isOneLine &&
            (cell.length <= PRICE || (cell.length <= SHORT_CELL && before.length <= SHORT_CELL))
        if (fits) {
            out.replace(cell.breakAt, cell.start, " \u00b7 ")
            // Rows such as those of a receipt stay together, whatever the paragraphs in them ask for.
            breaks = minOf(breaks, 1)
            afterSharedLine = true
        }
        open.lastOrNull()?.lastCell = cell
    }

    /** What an inline style says about being seen and being bold. [sizeZero] and [isBold] are null when it does not say. */
    private class Style(val isHidden: Boolean, val sizeZero: Boolean?, val isBold: Boolean?) {
        companion object {
            val NONE = Style(isHidden = false, sizeZero = null, isBold = null)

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
                    isBold = when (val weight = rules["font-weight"]) {
                        null -> null
                        "bold", "bolder" -> true
                        "normal", "lighter" -> false
                        else -> weight.toIntOrNull()?.let { it >= 600 }
                    },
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

        /** Characters of a cell that shares a line with another short one, and of one that shares it with any. */
        const val SHORT_CELL = 60
        const val PRICE = 20

        /** Characters of what is said of a picture. */
        const val MAX_WORDS = 200
        val FILE_NAME = Regex("""\S+\.(?:png|jpe?g|gif|webp|svg|bmp)""", RegexOption.IGNORE_CASE)
        val SAYS_NOTHING = setOf(
            "image", "img", "picture", "photo", "logo", "icon", "banner", "header", "footer", "hero", "spacer", "divider", "line", "blank",
            "alt", "alt text", "alternate text", "alternative text", "image alt text", "null", "undefined",
        )
        val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")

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
