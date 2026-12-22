package dev.tyler.mailbox.data

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.mime.Attached
import dev.tyler.mailbox.engine.mime.TEXT_READER
import dev.tyler.mailbox.engine.sync.BodyState
import dev.tyler.mailbox.engine.sync.PendingOp
import dev.tyler.mailbox.engine.sync.canLoadMore
import dev.tyler.mailbox.engine.sync.canUndo
import dev.tyler.mailbox.engine.sync.dueAccounts
import dev.tyler.mailbox.engine.sync.nextCheckAt
import java.time.Instant

/** Why the last check brought nothing. With SAID, the words are the server's. */
enum class Problem { NO_CONNECTION, NOT_SECURE, PASSWORD_REFUSED, PASSWORD_LOST, NO_ANSWER, UNREADABLE, SAID }

/** What is known about an account, without its password. */
data class Account(
    val id: Long = 0,
    val provider: Provider,
    val address: String,
    val loginName: String?,
    val archive: String?,
    val trash: String?,
    val canArchive: Boolean,
    val canTrash: Boolean,
    val uidValidity: Long? = null,
    /** How many messages were asked for: 25 after a check, and 25 more with each load. */
    val depth: Int = Limits.LIST_STEP,
    /** Nothing older than the last row is on the server. */
    val isEnd: Boolean = false,
    /** The last check that worked. */
    val lastCheckedAt: Instant? = null,
    val problem: Problem? = null,
    /** From the server, to be shown: with SAID the reason, and without a problem a notice. */
    val words: String? = null,
    val changeRefused: Boolean = false,
)

/** One row. Its text is stored beside it and read only when the message is opened. */
data class Message(
    val uid: Long,
    val sender: String,
    val address: String,
    val subject: String,
    val receivedAt: Instant?,
    val seen: Boolean,
    val flagged: Boolean,
    val readable: Boolean,
    val body: BodyState,
    val cut: Boolean,
    /** How many files an older [reader] counted, without keeping what they were. */
    val attachments: Int,
    /** The [TEXT_READER] that read the text. */
    val reader: Int,
    val files: List<Attached> = emptyList(),
)

/** The messages whose text need not be asked for. One that did not come, could not be read, or was read by an older version is. */
val Mailbox.haveText: Set<Long> get() = messages.filter { it.body != BodyState.UNREADABLE && it.reader == TEXT_READER }.map { it.uid }.toSet()

/** Those that CHECK would connect to now. A check that failed starts no wait, but a refused password is not tried again. */
fun List<Mailbox>.dueNow(now: Instant): List<Mailbox> = filterNot { it.isRefused }.let { all -> dueAccounts(all.map { it.lastGoodCheck }, now).map(all::get) }

/** When CHECK is next worth pressing, or null if it is now, or if it never is. */
fun List<Mailbox>.nextCheckAt(now: Instant): Instant? = nextCheckAt(filterNot { it.isRefused }.map { it.lastGoodCheck }, now)

/** Nothing connects for such an account until it has a new password: enough refusals can lock it. */
val Mailbox.isRefused: Boolean get() = account.problem == Problem.PASSWORD_REFUSED

val Mailbox.canLoadMore: Boolean get() = messages.isNotEmpty() && !isRefused && canLoadMore(account.depth, account.isEnd)

private val Mailbox.lastGoodCheck: Instant? get() = account.lastCheckedAt.takeIf { account.problem == null }

/**
 * The numbers say when a message came into this mailbox, and one that was archived and put back came twice. What people
 * go by is the time beside it. One without a time stays below the message that came after it.
 */
private fun List<Message>.byTime(): List<Message> {
    var time = Instant.MAX
    return map { message -> message to (message.receivedAt ?: time).also { time = it } }.sortedByDescending { it.second }.map { it.first }
}

/** Everything stored for one account but the password and the texts. [messages] are newest first. */
data class Mailbox(val account: Account, val messages: List<Message>, val queue: List<PendingOp>) {

    /**
     * The list as it is shown, by time. A message is hidden for as long as its move is queued. If the move is taken back
     * or refused, it is simply there again.
     */
    val visible: List<Message> get() {
        val leaving = queue.filter { it.change.isMove }.map { it.uid }.toSet()
        return messages.filterNot { it.uid in leaving }.byTime()
    }

    val unread: Int get() = visible.count { !it.seen }

    /** The move that UNDO would take back: the latest one still held. */
    fun undoable(now: Instant): PendingOp? = queue.lastOrNull { it.change.isMove && canUndo(listOf(it), it.uid, now) }
}
