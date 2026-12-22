package dev.tyler.mailbox.engine.sync

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.MailFailure
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.imap.Credentials
import dev.tyler.mailbox.engine.imap.FetchedRow
import dev.tyler.mailbox.engine.imap.Part
import dev.tyler.mailbox.engine.imap.ResponseCode
import dev.tyler.mailbox.engine.imap.Session
import dev.tyler.mailbox.engine.imap.SignIn
import dev.tyler.mailbox.engine.imap.Status
import dev.tyler.mailbox.engine.imap.Targets
import dev.tyler.mailbox.engine.imap.Wire
import dev.tyler.mailbox.engine.imap.words
import dev.tyler.mailbox.engine.mime.BodyPlan
import dev.tyler.mailbox.engine.mime.decodeWords
import dev.tyler.mailbox.engine.mime.messageText
import dev.tyler.mailbox.engine.mime.planBody
import dev.tyler.mailbox.engine.mime.shownAddress
import dev.tyler.mailbox.engine.mime.shownSender
import dev.tyler.mailbox.engine.net.Connection
import dev.tyler.mailbox.engine.net.Deadline
import java.io.IOException
import java.time.Clock
import java.util.Base64

/**
 * The four things that connect: a check, loading older mail, sending queued changes, and trying a sign-in. Each is
 * one session on one connection, and gives either everything to store or a reason. Nothing is stored from here.
 */
class MailSync(
    private val dial: (Provider, Deadline) -> Connection,
    private val clock: Clock,
    private val trace: (String) -> Unit = {},
) {
    fun checkSignIn(provider: Provider, credentials: Credentials, deadline: Deadline): Outcome<SignedIn> =
        session(AccountState(provider, credentials), deadline) { it.signedIn() }

    /** Sends what is due, then lists the newest messages and fetches the texts that are missing. */
    fun check(account: AccountState, deadline: Deadline): Outcome<Listing> = session(account, deadline) { work ->
        work.open()
        val rows = work.session.newestRows().take(Limits.LIST_STEP)
        work.listing(rows, isEnd = work.session.exists <= Limits.LIST_STEP)
    }

    /** Lists the next messages older than the oldest one listed. Never newer ones: those come only with a check. */
    fun loadMore(account: AccountState, deadline: Deadline): Outcome<Listing> {
        val oldest = account.listed.minOrNull()
        if (oldest == null || !canLoadMore(account.listed.size, isEnd = false)) return Outcome.NothingToDo
        return session(account, deadline) { work ->
            work.open()
            if (work.isReset) return@session work.listing(emptyList(), isEnd = false)
            val atOrAbove = work.session.countFrom(oldest)
            val block = olderBlock(work.session.exists, atOrAbove, account.listed.size)
            val rows = if (block == null) emptyList() else work.session.rows(block).filter { it.uid!! < oldest }
            work.listing(rows, isEnd = block == null || block.first == 1L)
        }
    }

    /** Sends the queued changes that are due. Connects to nothing when none are. */
    fun flush(account: AccountState, deadline: Deadline): Outcome<Flushed> {
        if (dueOps(account.queue, clock.instant()).isEmpty()) return Outcome.NothingToDo
        return session(account, deadline) { work ->
            work.open()
            Flushed(work.signedIn(), work.session.uidValidity, work.isReset, work.settled)
        }
    }

    private fun <T> session(account: AccountState, deadline: Deadline, block: (Work) -> T): Outcome<T> {
        val settled = ArrayList<Settled>()
        var connection: Connection? = null
        return try {
            connection = dial(account.provider, deadline)
            val session = Session(Wire(connection.input, connection.output, trace), account.provider)
            session.greet()
            when (val signIn = session.signIn(account.credentials)) {
                is SignIn.Refused -> Outcome.Failed(refusedSignIn(signIn.status, account.credentials), settled)
                is SignIn.In -> {
                    val value = block(Work(account, session, signIn.loginName, settled))
                    session.logout()
                    Outcome.Done(value)
                }
            }
        } catch (failure: MailFailure) {
            Outcome.Failed(if (deadline.expired) Trouble.NoAnswer else trouble(failure, account.credentials), settled)
        } finally {
            try {
                connection?.close()
            } catch (ignored: IOException) {
                // Nothing more is wanted from it.
            }
        }
    }

    private fun refusedSignIn(status: Status, credentials: Credentials): Trouble =
        if (status.code == ResponseCode.AuthenticationFailed) Trouble.PasswordRefused else said(status, credentials)

    private fun trouble(failure: MailFailure, credentials: Credentials): Trouble = when (failure) {
        is MailFailure.NoConnection -> Trouble.NoConnection
        is MailFailure.TlsRefused -> Trouble.NotSecure
        is MailFailure.TimedOut, is MailFailure.StreamEnded -> Trouble.NoAnswer
        is MailFailure.ServerBye -> if (failure.status.code == ResponseCode.Alert) said(failure.status, credentials) else Trouble.NoAnswer
        is MailFailure.Refused -> said(failure.status, credentials)
        is MailFailure.Unreadable -> Trouble.Unreadable
    }

    private fun said(status: Status, credentials: Credentials): Trouble = safeWords(status, credentials).let { if (it.isEmpty()) Trouble.NoAnswer else Trouble.Said(it) }

    /** One account's session, once signed in. */
    private inner class Work(private val account: AccountState, val session: Session, private val loginName: String, val settled: MutableList<Settled>) {
        var isReset = false
            private set

        /** Looked for again only while one is missing. */
        private val targets: Targets = account.targets.let { known ->
            if (!session.canMove || (known.archive != null && known.trash != null)) known else session.findTargets()
        }

        fun signedIn() = SignedIn(loginName, targets, session.canMove, session.alert?.let { safeWords(it, account.credentials) }?.ifEmpty { null })

        /** Opens the inbox and sends what is due. After a reset, the queued changes are about messages that no longer have those numbers. */
        fun open() {
            val due = dueOps(account.queue, clock.instant())
            session.open(writable = due.isNotEmpty())
            isReset = account.uidValidity != null && account.uidValidity != session.uidValidity
            if (!isReset) for (op in due) settled.add(Settled(op, send(op)))
        }

        private fun send(op: PendingOp): String? {
            if (op.uidValidity != session.uidValidity) return ""
            val refusal = when (op.change) {
                Change.MARK_READ -> session.setFlag(op.uid, "\\Seen", on = true)
                Change.MARK_UNREAD -> session.setFlag(op.uid, "\\Seen", on = false)
                Change.FLAG -> session.setFlag(op.uid, "\\Flagged", on = true)
                Change.UNFLAG -> session.setFlag(op.uid, "\\Flagged", on = false)
                Change.ARCHIVE, Change.TRASH -> {
                    val target = if (op.change == Change.ARCHIVE) targets.archive else targets.trash
                    if (target == null || !session.canMove) return ""
                    session.move(op.uid, target)
                }
            }
            return refusal?.let { safeWords(it, account.credentials) }
        }

        fun listing(rows: List<FetchedRow>, isEnd: Boolean): Listing {
            val wanted = rows.map { it.uid!! }.filter { isReset || it !in account.haveText }
            val bodies = bodies(wanted)
            return Listing(signedIn(), session.uidValidity, isReset, session.exists, rows.map(::shown), bodies, isEnd, settled)
        }

        /** The structures first, then one command for all the messages that need the same part and size. */
        private fun bodies(uids: List<Long>): Map<Long, MessageBody> {
            if (uids.isEmpty()) return emptyMap()
            val plans = session.structures(uids).mapValues { (_, root: Part?) -> root?.let(::planBody) }
            val texts = HashMap<Long, ByteArray>()
            val groups = uids.filter { plans[it]?.choice != null }.groupBy { plans[it]!!.choice!!.run { section to fetchBytes } }
            for ((part, group) in groups) texts.putAll(session.starts(group, part.first, part.second))
            return uids.associateWith { body(plans[it], texts[it]) }
        }

        private fun body(plan: BodyPlan?, bytes: ByteArray?): MessageBody {
            val attachments = plan?.attachments ?: 0
            val choice = plan?.choice
            return when {
                plan == null || (choice != null && bytes == null) -> MessageBody(BodyState.UNREADABLE, "", cut = false, attachments)
                choice == null -> MessageBody(BodyState.NONE, "", cut = false, attachments)
                else -> messageText(bytes!!, choice).let { MessageBody(BodyState.READY, it.text, it.cut, attachments) }
            }
        }

        private fun shown(row: FetchedRow) = MessageRow(
            uid = row.uid!!,
            sender = shownSender(row.envelope?.from),
            address = shownAddress(row.envelope?.from),
            subject = row.envelope?.subject?.let(::decodeWords).orEmpty(),
            receivedAt = row.arrived,
            // One that cannot be read is not counted as waiting to be read.
            seen = row.seen ?: true,
            flagged = row.flagged ?: false,
            size = row.size ?: 0,
            readable = row.envelope != null,
        )
    }
}

/** What the server said, or nothing if it repeats the password in any form it was sent in. */
private fun safeWords(status: Status, credentials: Credentials): String {
    val sent = listOf(credentials.address.substringBefore('@'), credentials.address, credentials.loginName).filterNotNull()
        .map { Base64.getEncoder().encodeToString("\u0000$it\u0000${credentials.password}".toByteArray()) } + credentials.password
    return if (sent.any { it in status.text }) "" else status.words()
}
