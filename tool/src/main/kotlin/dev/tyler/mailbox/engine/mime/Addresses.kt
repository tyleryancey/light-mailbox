package dev.tyler.mailbox.engine.mime

/** [text] with each long web address as the name of its site. Nothing can be opened here, so the rest is only noise. */
fun shortAddresses(text: String): String {
    val out = StringBuilder(text.length)
    var from = 0
    for (found in addressesIn(text)) {
        val site = if (found.last - found.first >= WHOLE) siteOf(text.substring(found)) else ""
        if (site.isEmpty()) continue
        out.append(text, from, found.first).append(site)
        from = found.last + 1
    }
    return out.append(text, from, text.length).toString()
}

/** Mail that is made for its page often has a plain text of little but tracking links. */
fun isMostlyAddresses(text: String): Boolean {
    val found = addressesIn(text)
    return found.size >= FEW && found.sumOf { it.last - it.first + 1 } * 2 > text.count { !it.isWhitespace() }
}

/** Letters and digits that are not part of a web address. */
internal fun lettersIn(text: String): Int = text.count(Char::isLetterOrDigit) - addressesIn(text).sumOf { found -> found.count { text[it].isLetterOrDigit() } }

private fun addressesIn(text: String): List<IntRange> {
    val found = ArrayList<IntRange>()
    var at = text.indexOf("http", ignoreCase = true)
    while (at >= 0) {
        val name = nameAt(text, at)
        val end = if (name < 0) at else addressEnd(text, name)
        if (end > name && name >= 0) found.add(at until end)
        at = text.indexOf("http", maxOf(end, at + 1), ignoreCase = true)
    }
    return found
}

/** Where the site's name begins if a web address begins at [at], or -1. */
private fun nameAt(text: String, at: Int): Int = SCHEMES.find { text.startsWith(it, at, ignoreCase = true) }?.let { at + it.length } ?: -1

/**
 * Not every language puts a space after an address, so it also ends at the first character that an address cannot hold,
 * at a bracket that was opened in front of it, and at a comma with another address behind it.
 */
private fun addressEnd(text: String, from: Int): Int {
    var round = 0
    var square = 0
    var end = from
    while (end < text.length) {
        when (val c = text[end]) {
            '<', '>', '"', '|' -> break
            '(' -> round += 1
            ')' -> if (round == 0) break else round -= 1
            '[' -> square += 1
            ']' -> if (square == 0) break else square -= 1
            ',', ';' -> if (nameAt(text, end + 1) >= 0) break
            else -> if (c !in '!'..'~') break
        }
        end += 1
    }
    // The end of a sentence is not part of it either.
    while (end > from && text[end - 1] in ".,;:!?'*") end -= 1
    return end
}

/** Where the address would really lead. A name to sign in with may stand before an "@", made to look like another site. */
private fun siteOf(address: String): String {
    val rest = address.substringAfter("://")
    val end = rest.indexOfAny(charArrayOf('/', '?', '#', '\\'))
    val site = (if (end < 0) rest else rest.substring(0, end)).substringAfterLast('@').lowercase()
    return site.removePrefix("www.").takeIf { '.' in it } ?: site
}

private val SCHEMES = listOf("https://", "http://")

/** An address of up to this many characters is shown as it is. */
private const val WHOLE = 40
private const val FEW = 3
