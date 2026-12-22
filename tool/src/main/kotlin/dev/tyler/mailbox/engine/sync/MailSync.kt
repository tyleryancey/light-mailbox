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
import dev.tyler.mailbox.engine.imap.StatusKind
import dev.tyler.mailbox.engine.imap.Targets
import dev.tyler.mailbox.engine.imap.Wire
import dev.tyler.mailbox.engine.imap.quoted
import dev.tyler.mailbox.engine.imap.words
import dev.tyler.mailbox.engine.mime.Attached
import dev.tyler.mailbox.engine.mime.BodyChoice
import dev.tyler.mailbox.engine.mime.BodyPlan
import dev.tyler.mailbox.engine.mime.TransferDecoder
import dev.tyler.mailbox.engine.mime.decodeWords
import dev.tyler.mailbox.engine.mime.isMostlyAddresses
import dev.tyler.mailbox.engine.mime.messageText
import dev.tyler.mailbox.engine.mime.planBody
import dev.tyler.mailbox.engine.mime.saysEnough
import dev.tyler.mailbox.engine.mime.shownAddress
import dev.tyler.mailbox.engine.mime.shownSender
import dev.tyler.mailbox.engine.net.Connection
import dev.tyler.mailbox.engine.net.Deadline
import java.io.IOException
import java.time.Clock
import java.util.Base64

/**
 * The five things that connect: a check, loading older mail, sending queued changes, trying a sign-in, and fetching a
 * file. Each is one session on one connection, and gives either everything to store or a reason. Nothing is stored
 * from here.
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
        val rows = work.session.newestRows()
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

    /**
     * Gives the content of [file] to [onPiece], decoded and in order. Nothing is changed on the server, and queued
     * changes stay queued: looking at a file is no reason to send them.
     */
    fun fetch(account: AccountState, uid: Long, file: Attached, deadline: Deadline, onPiece: (ByteArray) -> Unit): Outcome<Fetched> {
        val decoder = TransferDecoder.of(file.encoding) ?: return Outcome.Failed(Trouble.Unreadable, emptyList())
        val reader = AccountState(account.provider, account.credentials, account.targets, account.uidValidity)
        return session(reader, deadline) { work ->
            work.open()
            if (work.isReset) return@session Fetched.GONE
            var from = 0L
            var kept = 0L
            var wasShort = false
            fun keep(bytes: ByteArray): Boolean {
                kept += bytes.size
                if (kept > Limits.FILE_BYTES) return false
                if (bytes.isNotEmpty()) onPiece(bytes)
                return true
            }
            while (true) {
                val piece = work.session.piece(uid, file.section, from, Limits.PIECE_BYTES)
                // The size it was said to have can be wrong either way. A message that is gone does not give a short piece first.
                if (piece == null && (from == 0L || (from < file.encodedSize && !wasShort))) return@session Fetched.GONE
                if (piece == null || piece.isEmpty()) break
                if (!keep(decoder.next(piece))) return@session Fetched.TOO_LARGE
                from += piece.size
                wasShort = piece.size < Limits.PIECE_BYTES
                if (wasShort && from >= file.encodedSize) break
                // What decodes to nothing would go on until the time is up.
                if (from > Limits.FILE_BYTES * MOST_ENCODED) return@session Fetched.TOO_LARGE
            }
            if (keep(decoder.rest())) Fetched.WHOLE else Fetched.TOO_LARGE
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

    /**
     * What to send is settled before dialing. A move that falls due while the session is being set up could have been
     * taken back by then, and [account] would not know.
     */
    private fun <T> session(account: AccountState, deadline: Deadline, block: (Work) -> T): Outcome<T> {
        val due = dueOps(account.queue, clock.instant())
        val settled = ArrayList<Settled>()
        var connection: Connection? = null
        return try {
            connection = dial(account.provider, deadline)
            val session = Session(Wire(connection.input, connection.output, trace), account.provider)
            session.greet()
            when (val signIn = session.signIn(account.credentials)) {
                is SignIn.Refused -> Outcome.Failed(refusedSignIn(signIn.status, account.credentials), settled)
                is SignIn.In -> {
                    val value = block(Work(account, due, session, signIn.loginName, settled))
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

    /** BAD is about the command as it was written, and that one held the password. */
    private fun refusedSignIn(status: Status, credentials: Credentials): Trouble = when {
        status.code == ResponseCode.AuthenticationFailed -> Trouble.PasswordRefused
        status.kind == StatusKind.BAD -> Trouble.NoAnswer
        else -> said(status, credentials)
    }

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
    private inner class Work(private val account: AccountState, private val due: List<PendingOp>, val session: Session, private val loginName: String, val settled: MutableList<Settled>) {
        var isReset = false
            private set

        private var targets: Targets = account.targets

        /** Whether [targets] is what the server said in this session. */
        private var isListed = false

        init {
            if (session.canMove && (targets.archive == null || targets.trash == null)) lookForTargets()
        }

        /** When the server will not say, what was known still holds. */
        private fun lookForTargets() {
            session.findTargets()?.let {
                targets = it
                isListed = true
            }
        }

        fun signedIn() = SignedIn(loginName, targets, session.canMove, session.alert?.let { safeWords(it, account.credentials) }?.ifEmpty { null })

        /** Opens the inbox and sends what is due. After a reset, the queued changes are about messages that no longer have those numbers. */
        fun open() {
            session.open(writable = due.isNotEmpty())
            isReset = account.uidValidity != null && account.uidValidity != session.uidValidity
            if (!isReset) due.mapNotNullTo(settled, ::send)
        }

        /** Null means that the change stays queued. */
        private fun send(op: PendingOp): Settled? {
            if (op.uidValidity != session.uidValidity) return Settled(op, "")
            val refusal = when (op.change) {
                Change.MARK_READ -> session.setFlag(op.uid, "\\Seen", on = true)
                Change.MARK_UNREAD -> session.setFlag(op.uid, "\\Seen", on = false)
                Change.FLAG -> session.setFlag(op.uid, "\\Flagged", on = true)
                Change.UNFLAG -> session.setFlag(op.uid, "\\Flagged", on = false)
                Change.ARCHIVE, Change.TRASH -> {
                    if (!session.canMove) return Settled(op, "")
                    // Without a list from the server, a missing target may still turn up.
                    val target = targetOf(op.change) ?: return if (isListed) Settled(op, "") else null
                    move(op, target)
                }
            }
            return Settled(op, refusal?.let { safeWords(it, account.credentials) })
        }

        private fun targetOf(change: Change): String? = if (change == Change.ARCHIVE) targets.archive else targets.trash

        /** A target that is gone may only have another name now. */
        private fun move(op: PendingOp, target: String): Status? {
            val refusal = session.move(op.uid, target)
            if (refusal?.code != ResponseCode.TryCreate || isListed) return refusal
            lookForTargets()
            val renamed = targetOf(op.change)
            return if (renamed == null || renamed == target) refusal else session.move(op.uid, renamed)
        }

        fun listing(rows: List<FetchedRow>, isEnd: Boolean): Listing {
            val wanted = rows.map { it.uid!! }.filter { isReset || it !in account.haveText }
            val bodies = bodies(wanted)
            return Listing(signedIn(), session.uidValidity, isReset, session.exists, rows.map(::shown), bodies, isEnd, settled)
        }

        /** The structures first, then one command for all the messages that need the same part and size, then the pages wanted instead. */
        private fun bodies(uids: List<Long>): Map<Long, MessageBody> {
            if (uids.isEmpty()) return emptyMap()
            val plans = session.structures(uids).mapValues { (_, root: Part?) -> root?.let(::planBody) }
            val texts = starts(uids.associateWith { plans[it]?.choice })
            val pages = starts(uids.associateWith { uid -> plans[uid]?.let { plan -> plan.instead?.takeIf { texts[uid]?.let { isMostlyAddresses(it, plan.choice!!) } == true } } })
            return uids.associateWith { body(plans[it], texts[it], pages[it]) }
        }

        private fun starts(choices: Map<Long, BodyChoice?>): Map<Long, ByteArray> {
            val found = HashMap<Long, ByteArray>()
            val groups = choices.keys.filter { choices[it] != null }.groupBy { choices[it]!!.run { section to fetchBytes } }
            for ((part, group) in groups) found.putAll(session.starts(group, part.first, part.second))
            return found
        }

        /** [page] is there when it was asked for instead. If it says less, or did not come, the plain text will do. */
        private fun body(plan: BodyPlan?, bytes: ByteArray?, page: ByteArray?): MessageBody {
            val files = plan?.files.orEmpty()
            val choice = plan?.choice
            if (plan == null || (choice != null && bytes == null)) return MessageBody(BodyState.UNREADABLE, "", cut = false, files)
            val text = page?.let { messageText(it, plan.instead!!) }?.takeIf { saysEnough(it, bytes!!, choice!!) } ?: choice?.let { messageText(bytes!!, it) }
            // A page of nothing but pictures, or a message that is all subject.
            return if (text == null || text.text.isBlank()) MessageBody(BodyState.NONE, "", cut = false, files) else MessageBody(BodyState.READY, text.text, text.cut, files)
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

/** Bytes sent for one byte of a file, at most: "=41" is one letter. */
private const val MOST_ENCODED = 4L

/** What the server said, or nothing if any piece of the password is in it, in one of the forms it is sent in. */
private fun safeWords(status: Status, credentials: Credentials): String {
    val words = status.words()
    val password = credentials.password
    val tokens = listOfNotNull(credentials.address.substringBefore('@'), credentials.address, credentials.loginName)
        .map { Base64.getEncoder().encodeToString("\u0000$it\u0000$password".toByteArray()) }
    val pieces = (tokens + password + quoted(password).orEmpty()).filter { it.isNotEmpty() }.flatMap { it.windowed(PIECE, partialWindows = false).ifEmpty { listOf(it) } }
    return if (pieces.any { words.contains(it, ignoreCase = true) }) "" else words
}

/** Any fewer characters give nothing away, and could be in the server's words by chance. */
private const val PIECE = 6
