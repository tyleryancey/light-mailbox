package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.MailFailure

/** What an untagged response says. Any of them can arrive inside any command. */
sealed interface Untagged {
    /** The mailbox now holds [count] messages. */
    class Exists(val count: Long) : Untagged

    /** Message number [seq] is gone, and every later one has moved down by one. */
    class Expunge(val seq: Long) : Untagged
    class Fetch(val row: FetchedRow) : Untagged
    class Search(val numbers: List<Long>) : Untagged
    class ExtendedSearch(val tag: String?, val count: Long?) : Untagged

    /** Names in upper case. */
    class Capabilities(val names: Set<String>) : Untagged
    class Mailbox(val listing: MailboxListing) : Untagged

    /** A response this tool knows by name and could not read, or one that passed a cap. */
    class Garbled(val keyword: String) : Untagged

    /** Anything else a server may say. */
    data object Ignored : Untagged
}

/** Never throws: a response that cannot be read costs what it described and nothing more. */
fun Response.untagged(): Untagged = when (this) {
    is Data -> readUntagged(this)
    is Oversize -> lostRow(prefix) ?: Untagged.Garbled(prefix.removePrefix("*").trim(' ').substringBefore(' ').uppercase())
    is Status, Continuation -> Untagged.Ignored
}

private fun readUntagged(data: Data): Untagged {
    val head = HEAD.find(data.text) ?: return Untagged.Ignored
    val number = head.groupValues[1].takeIf { it.isNotEmpty() }
    val keyword = head.groupValues[2].uppercase()
    return try {
        if (number != null) {
            val n = unsigned32(number) ?: return Untagged.Garbled(keyword)
            when (keyword) {
                "EXISTS" -> Untagged.Exists(n)
                "EXPUNGE" -> Untagged.Expunge(n)
                "FETCH" -> Untagged.Fetch(readRow(n, readValues(data, head.range.last + 1)))
                else -> Untagged.Ignored
            }
        } else {
            when (keyword) {
                "SEARCH" -> readSearch(readValues(data, head.range.last + 1))
                "ESEARCH" -> readExtendedSearch(readValues(data, head.range.last + 1))
                "CAPABILITY" -> Untagged.Capabilities(data.text.substring(head.range.last + 1).split(' ').filter { it.isNotEmpty() }.map { it.uppercase() }.toSet())
                "LIST" -> Untagged.Mailbox(readListing(readValues(data, head.range.last + 1)))
                else -> Untagged.Ignored
            }
        }
    } catch (unreadable: MailFailure.Unreadable) {
        lostRow(data.text) ?: Untagged.Garbled(keyword)
    }
}

/** A FETCH that could not be read, still named by its number and, when the UID came first, by its UID. */
private fun lostRow(text: String): Untagged? {
    val match = ROW_START.find(text) ?: return null
    val seq = unsigned32(match.groupValues[1]) ?: return null
    return Untagged.Fetch(FetchedRow(seq, uid = unsigned32(match.groupValues[2])))
}

private fun readSearch(values: List<Value>): Untagged =
    Untagged.Search(values.filter { it !is Value.Group }.map { it.asNumber() ?: throw MailFailure.Unreadable("a search answer") })

private fun readExtendedSearch(values: List<Value>): Untagged {
    val correlator = (values.firstOrNull() as? Value.Group)?.items.orEmpty()
    val tag = if (correlator.firstOrNull()?.asText().equals("TAG", ignoreCase = true)) correlator.getOrNull(1)?.asText() else null
    val at = values.indexOfFirst { it is Value.Word && it.text.equals("COUNT", ignoreCase = true) }
    return Untagged.ExtendedSearch(tag, if (at < 0) null else values.getOrNull(at + 1)?.asNumber())
}

private val HEAD = Regex("""^\* +(?:(\d+) +)?([A-Za-z][A-Za-z0-9.\-]*)(?= |$)""")
private val ROW_START = Regex("""^\* +(\d+) +FETCH +\((?:UID +(\d+)(?=[ )]))?""", RegexOption.IGNORE_CASE)
