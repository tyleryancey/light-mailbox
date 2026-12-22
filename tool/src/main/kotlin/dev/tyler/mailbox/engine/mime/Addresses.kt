package dev.tyler.mailbox.engine.mime

/** [text] with each long web address as the name of its site. Nothing can be opened here, so the rest is only noise. */
fun shortAddresses(text: String): String = ADDRESS.replace(text) { found ->
    val address = withoutMarksAfter(found.value)
    val site = if (address.length > WHOLE) siteOf(address) else ""
    if (site.isEmpty()) found.value else site + found.value.substring(address.length)
}

/** Mail that is made for its page often has a plain text of little but tracking links. */
fun isMostlyAddresses(text: String): Boolean {
    val lengths = ADDRESS.findAll(text).map { it.value.length }.toList()
    return lengths.size >= FEW && lengths.sum() * 2 > text.count { !it.isWhitespace() }
}

/** Where the address would really lead. A name to sign in with may stand before an "@", made to look like another site. */
private fun siteOf(address: String): String {
    val rest = address.substringAfter("://")
    val end = rest.indexOfAny(charArrayOf('/', '?', '#', '\\'))
    return (if (end < 0) rest else rest.substring(0, end)).substringAfterLast('@').lowercase().removePrefix("www.")
}

/** The end of a sentence, or the bracket around the address, is not part of it. */
private fun withoutMarksAfter(found: String): String {
    var end = found.length
    var unopened = found.count { it == ')' } - found.count { it == '(' }
    while (end > 0) {
        val c = found[end - 1]
        if (c == ')' && unopened > 0) unopened -= 1 else if (c !in ".,;:!?'*]") break
        end -= 1
    }
    return found.substring(0, end)
}

private val ADDRESS = Regex("""https?://[^\s<>"\p{Cntrl}]+""", RegexOption.IGNORE_CASE)

/** An address of up to this many characters is shown as it is. */
private const val WHOLE = 40
private const val FEW = 3
