package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.Limits

/**
 * Every command that names messages. Each asks for at most [Limits.LIST_STEP] of them, or for one count, so
 * that no answer can grow with the mailbox.
 */
internal object Commands {
    private const val ROW = "(UID FLAGS INTERNALDATE RFC822.SIZE ENVELOPE)"

    /** The largest UID there can be. "*" would not do: a range that ends in it always holds the newest message. */
    private const val MAX_UID = 4_294_967_295

    fun newestRows(exists: Long): String = "FETCH ${firstOfNewest(exists)}:* $ROW"

    fun firstOfNewest(exists: Long): Long = maxOf(1, exists - Limits.LIST_STEP + 1)

    fun rows(block: LongRange): String {
        require(block.first >= 1 && block.last - block.first < Limits.LIST_STEP) { "a block of rows" }
        return "FETCH ${block.first}:${block.last} $ROW"
    }

    fun structures(uids: List<Long>): String = "UID FETCH ${set(uids)} (BODYSTRUCTURE)"

    /** PEEK leaves the messages unread. */
    fun starts(uids: List<Long>, section: String, bytes: Int): String = "UID FETCH ${set(uids)} (BODY.PEEK[$section]<0.$bytes>)"

    fun piece(uid: Long, section: String, from: Long, bytes: Int): String = "UID FETCH $uid (BODY.PEEK[$section]<$from.$bytes>)"

    fun countFrom(uid: Long): String = "UID SEARCH RETURN (COUNT) UID $uid:$MAX_UID"

    fun listFrom(uid: Long): String = "UID SEARCH UID $uid:$MAX_UID"

    fun flag(uid: Long, flag: String, on: Boolean): String = "UID STORE $uid ${if (on) "+" else "-"}FLAGS.SILENT ($flag)"

    private fun set(uids: List<Long>): String {
        require(uids.size in 1..Limits.LIST_STEP) { "a set of messages" }
        return uids.joinToString(",")
    }
}
