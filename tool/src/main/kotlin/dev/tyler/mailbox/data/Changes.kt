package dev.tyler.mailbox.data

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.mime.TEXT_READER
import dev.tyler.mailbox.engine.sync.BodyState
import dev.tyler.mailbox.engine.sync.Change
import dev.tyler.mailbox.engine.sync.Flushed
import dev.tyler.mailbox.engine.sync.Listing
import dev.tyler.mailbox.engine.sync.MessageRow
import dev.tyler.mailbox.engine.sync.PendingOp
import dev.tyler.mailbox.engine.sync.Settled
import dev.tyler.mailbox.engine.sync.SignedIn
import dev.tyler.mailbox.engine.sync.Trouble
import dev.tyler.mailbox.engine.sync.enqueue
import dev.tyler.mailbox.engine.sync.releaseHeld
import dev.tyler.mailbox.engine.sync.undo
import java.time.Instant

/*
 * What to store after a tap or a session. Each is applied to the mailbox as it is at that moment, in one transaction,
 * so that a tap made while a session was running is not lost under its result.
 */

/** A mailbox to store, with the texts that came for it. A text already stored stays for as long as its message does. */
class Write(val mailbox: Mailbox, val texts: Map<Long, String> = emptyMap())

/**
 * The row changes at once, and the change waits to be sent. Gives this same mailbox when there is nothing to do: the
 * message is on its way out, or the screen still shows a mailbox that has since been rebuilt, where [uid] was another.
 */
fun Mailbox.afterTap(uidValidity: Long, uid: Long, change: Change, now: Instant): Mailbox {
    if (account.uidValidity != uidValidity || visible.none { it.uid == uid }) return this
    return copy(messages = messages.map { if (it.uid == uid) it.with(change) else it }, queue = enqueue(queue, uid, uidValidity, change, now))
}

/** [sending] are the changes a running session has picked up. It is too late for those, whatever the clock says. */
fun Mailbox.afterUndo(uid: Long, sending: Set<PendingOp>, now: Instant): Mailbox =
    if (queue.any { it.uid == uid && it.change.isMove && it in sending }) this else copy(queue = undo(queue, uid, now))

/** Ends the hold of the moves in [these]. */
fun Mailbox.afterHold(these: Collection<PendingOp>, now: Instant): Mailbox =
    copy(queue = queue.map { if (it in these) releaseHeld(listOf(it), now).single() else it })

fun Mailbox.afterCheck(result: Listing, now: Instant): Write {
    val before = (if (result.reset) forgotten() else settled(result.settled)).of(result.uidValidity)
    val rows = result.rows.take(Limits.LIST_STEP)
    val after = before.copy(
        messages = before.merged(rows, result),
        account = before.account.signedIn(result.signedIn).copy(
            depth = Limits.LIST_STEP, isEnd = result.isEnd, lastCheckedAt = now, problem = null, words = result.signedIn.alert,
            changeRefused = result.settled.any { it.refusal != null },
        ),
    )
    return Write(after, result.texts())
}

/** After a reset there is nothing to add to: the list is empty, and due to be checked. */
fun Mailbox.afterLoad(result: Listing): Write {
    val account = account.signedIn(result.signedIn)
    if (result.reset) return Write(copy(account = account).forgotten().of(result.uidValidity))
    val before = copy(account = account).settled(result.settled)
    val known = before.messages.map { it.uid }.toSet()
    val messages = (before.messages + before.merged(result.rows.filterNot { it.uid in known }, result)).sortedByDescending { it.uid }.take(Limits.LIST_MAX)
    return Write(
        before.copy(messages = messages, account = before.account.copy(depth = minOf(Limits.LIST_MAX, before.account.depth + Limits.LIST_STEP), isEnd = result.isEnd)),
        result.texts(),
    )
}

fun Mailbox.afterFlush(result: Flushed): Mailbox {
    val after = copy(account = account.signedIn(result.signedIn))
    return if (result.reset) after.forgotten().of(result.uidValidity) else after.settled(result.settled)
}

/** Only a check is said to have failed. Anything else is only tried again later, unless the password is what is wrong. */
fun Mailbox.afterFailure(problem: Problem, words: String?, settled: List<Settled>, wasCheck: Boolean): Mailbox {
    val after = settled(settled)
    return if (wasCheck || problem.isAboutPassword) after.copy(account = after.account.copy(problem = problem, words = words)) else after
}

val Problem.isAboutPassword: Boolean get() = this == Problem.PASSWORD_REFUSED || this == Problem.PASSWORD_LOST

fun problem(trouble: Trouble): Pair<Problem, String?> = when (trouble) {
    Trouble.NoConnection -> Problem.NO_CONNECTION to null
    Trouble.NotSecure -> Problem.NOT_SECURE to null
    Trouble.PasswordRefused -> Problem.PASSWORD_REFUSED to null
    Trouble.NoAnswer -> Problem.NO_ANSWER to null
    Trouble.Unreadable -> Problem.UNREADABLE to null
    is Trouble.Said -> Problem.SAID to trouble.words
}

/** Takes what the server has answered out of the queue. A message that was moved goes; one whose change was refused is put back as it was. */
private fun Mailbox.settled(settled: List<Settled>): Mailbox = settled.fold(this) { box, one ->
    val op = one.op
    val queue = box.queue - op
    when {
        one.refusal == null && op.change.isMove -> box.copy(queue = queue, messages = box.messages.filterNot { it.uid == op.uid })
        one.refusal == null -> box.copy(queue = queue)
        else -> {
            // A later tap about the same thing stands, whichever way it went.
            val isLast = queue.none { it.uid == op.uid && (it.change == op.change || it.change == op.change.opposite) }
            val back = op.change.opposite?.takeIf { isLast }
            box.copy(
                queue = queue,
                messages = if (back == null) box.messages else box.messages.map { if (it.uid == op.uid) it.with(back) else it },
                account = box.account.copy(changeRefused = true),
            )
        }
    }
}

/** The server gave its messages new numbers, so nothing stored here is about any of them. */
private fun Mailbox.forgotten(): Mailbox =
    Mailbox(account.copy(depth = Limits.LIST_STEP, isEnd = false, lastCheckedAt = null, problem = null, words = null), emptyList(), emptyList())

private fun Mailbox.of(uidValidity: Long): Mailbox =
    copy(account = account.copy(uidValidity = uidValidity), queue = queue.filter { it.uidValidity == uidValidity })

private fun Account.signedIn(now: SignedIn): Account = copy(
    loginName = now.loginName, archive = now.targets.archive, trash = now.targets.trash, canArchive = now.canArchive, canTrash = now.canTrash,
)

/** The server's rows, with what is stored about their texts, and with every change that it has not been told yet. */
private fun Mailbox.merged(rows: List<MessageRow>, result: Listing): List<Message> {
    val stored = messages.associateBy { it.uid }
    return rows.map { row ->
        val old = stored[row.uid]
        val new = result.bodies[row.uid]
        // One that cannot be read now, or comes back empty, is no reason to lose what was read before.
        val body = new?.takeUnless { (it.state == BodyState.UNREADABLE && old != null) || (it.state == BodyState.NONE && old?.body == BodyState.READY) }
        val isRead = new != null && new.state != BodyState.UNREADABLE
        val message = Message(
            row.uid, row.sender, row.address, row.subject, row.receivedAt, row.seen, row.flagged, row.readable,
            body = body?.state ?: old?.body ?: BodyState.UNREADABLE,
            cut = body?.cut ?: old?.cut ?: false,
            attachments = if (isRead) 0 else old?.attachments ?: 0,
            // An empty answer is an answer, and need not be asked for at every check.
            reader = if (isRead) TEXT_READER else old?.reader ?: 0,
            files = if (isRead || old == null) new?.files.orEmpty() else old.files,
        )
        queue.filter { it.uid == row.uid }.fold(message) { m, op -> m.with(op.change) }
    }
}

private fun Listing.texts(): Map<Long, String> = bodies.filterValues { it.state == BodyState.READY }.mapValues { it.value.text }

private fun Message.with(change: Change): Message = when (change) {
    Change.MARK_READ -> copy(seen = true)
    Change.MARK_UNREAD -> copy(seen = false)
    Change.FLAG -> copy(flagged = true)
    Change.UNFLAG -> copy(flagged = false)
    Change.ARCHIVE, Change.TRASH -> this
}

private val Change.opposite: Change? get() = when (this) {
    Change.MARK_READ -> Change.MARK_UNREAD
    Change.MARK_UNREAD -> Change.MARK_READ
    Change.FLAG -> Change.UNFLAG
    Change.UNFLAG -> Change.FLAG
    Change.ARCHIVE, Change.TRASH -> null
}
