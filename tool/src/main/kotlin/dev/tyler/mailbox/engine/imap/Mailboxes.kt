package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.MailFailure
import dev.tyler.mailbox.engine.Provider

/** One mailbox of a LIST. [flags] are in lower case. [name] is exactly as sent, modified UTF-7 and all. */
class MailboxListing(val flags: Set<String>, val name: String)

/** Where an archive and a move to Trash go. Null means that action is not offered. */
data class Targets(val archive: String?, val trash: String?)

internal fun readListing(values: List<Value>): MailboxListing {
    val flags = values.getOrNull(0) as? Value.Group
    val name = values.getOrNull(2)
    if (flags == null || name == null || name is Value.Group) throw MailFailure.Unreadable("a mailbox name")
    return MailboxListing(flags.items.mapNotNull { it.asText()?.lowercase() }.toSet(), name.asText() ?: "NIL")
}

/**
 * Finds the two targets, by flag before name. Gmail goes by flag alone: a user's own labels can have the
 * very names one would look for, and the real ones are translated.
 */
fun findTargets(provider: Provider, listings: List<MailboxListing>): Targets {
    val usable = listings.filter { "\\noselect" !in it.flags && "\\nonexistent" !in it.flags && quoted(it.name) != null }
    fun flagged(flag: String) = usable.find { flag in it.flags }?.name
    fun named(name: String) = usable.find { it.name == name }?.name
    return when (provider) {
        Provider.GMAIL -> Targets(flagged("\\all"), flagged("\\trash"))
        Provider.ICLOUD -> Targets(flagged("\\archive") ?: named("Archive"), flagged("\\trash") ?: named("Deleted Messages"))
    }
}
