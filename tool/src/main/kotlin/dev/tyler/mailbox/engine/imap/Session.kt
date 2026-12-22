package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.MailFailure
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.mime.decodeText
import dev.tyler.mailbox.engine.mime.oneLine
import java.util.Base64

/** [loginName] is the one that worked before, if any. Not a data class: nothing here may print [password]. */
class Credentials(val address: String, val password: String, val loginName: String? = null)

sealed interface SignIn {
    class In(val loginName: String) : SignIn
    class Refused(val status: Status) : SignIn
}

/**
 * One signed-in conversation, one method for each step. A step the server refuses gives a result where the
 * session can go on without it, and throws [MailFailure.Refused] where it cannot.
 *
 * INBOX is the only mailbox ever opened. EXPUNGE without a UID and CLOSE are never sent: both would erase
 * whatever any other mail program had marked.
 */
class Session(private val wire: Wire, private val provider: Provider) {
    /** In upper case. */
    var capabilities: Set<String> = emptySet()
        private set

    /** The last thing the server asked to have shown to the user. */
    var alert: Status? = null
        private set

    /** Messages in the inbox, kept up to date by whatever the server says along the way. */
    var exists = 0L
        private set
    var uidValidity = 0L
        private set

    /** Goes up whenever a message comes or goes. */
    private var changes = 0

    /** Gmail's greeting does not say what the server can do, so there it is asked before signing in. */
    fun greet() {
        val greeting = wire.read() as? Status
        if (greeting?.kind == StatusKind.BYE) throw MailFailure.ServerBye(greeting)
        if (greeting?.kind != StatusKind.OK || greeting.tag != null) throw MailFailure.Unreadable("a greeting")
        if (greeting.code == ResponseCode.Alert) alert = greeting
        val told = greeting.code as? ResponseCode.Capability
        if (told != null) capabilities = told.names else askCapabilities()
    }

    /**
     * Apple gives the part before the "@" as the name to sign in with, and the whole address as the other thing to
     * try. A second try follows only on a refusal that is about the name and password.
     */
    fun signIn(credentials: Credentials): SignIn {
        val address = credentials.address
        val names = when {
            credentials.loginName != null -> listOf(credentials.loginName)
            provider == Provider.ICLOUD -> listOf(address.substringBefore('@'), address)
            else -> listOf(address)
        }
        lateinit var refusal: Status
        for (name in names) {
            val reply = authenticate(name, credentials.password)
            if (reply is Reply.Done) {
                // The list changes on signing in, whatever the server volunteered.
                askCapabilities()
                return SignIn.In(name)
            }
            refusal = reply.status
            if (refusal.code != ResponseCode.AuthenticationFailed) break
        }
        return SignIn.Refused(refusal)
    }

    private fun authenticate(name: String, password: String): Reply {
        if ("AUTH=PLAIN" in capabilities && "SASL-IR" in capabilities) {
            val token = Base64.getEncoder().encodeToString("\u0000$name\u0000$password".toByteArray())
            return run("AUTHENTICATE PLAIN $token", shownAs = "AUTHENTICATE PLAIN <credentials>")
        }
        if ("LOGINDISABLED" in capabilities) throw MailFailure.Unreadable("no way to sign in")
        val quotedName = quoted(name)
        val quotedPassword = quoted(password)
        if (quotedName == null || quotedPassword == null) throw MailFailure.Unreadable("credentials outside ASCII")
        return run("LOGIN $quotedName $quotedPassword", shownAs = "LOGIN <credentials>")
    }

    private fun askCapabilities() {
        val reply = needed(run("CAPABILITY"))
        val listed = reply.responses.map { it.untagged() }.filterIsInstance<Untagged.Capabilities>().flatMap { it.names }
        val coded = (reply.responses + reply.status).mapNotNull { (it as? Status)?.code as? ResponseCode.Capability }.flatMap { it.names }
        capabilities = (listed + coded).toSet()
        // Taken as "can do nothing", it would drop queued moves.
        if (capabilities.isEmpty()) throw MailFailure.Unreadable("no capabilities")
    }

    private val canMoveInOneStep: Boolean get() = "MOVE" in capabilities

    /**
     * Without MOVE a message is copied and then expunged by its UID. Not on Gmail: what an expunge does there
     * depends on a setting of the account, and one choice is to delete for ever.
     */
    val canMove: Boolean get() = canMoveInOneStep || ("UIDPLUS" in capabilities && provider != Provider.GMAIL)

    /** Null when the server will not say. */
    fun findTargets(): Targets? {
        val reply = run("LIST \"\" \"*\"")
        if (reply is Reply.Refused) return null
        val listings = reply.responses.map { it.untagged() }.filterIsInstance<Untagged.Mailbox>()
        return findTargets(provider, listings.map { it.listing })
    }

    /** Read-only unless there is something to change. */
    fun open(writable: Boolean) {
        exists = -1
        val reply = needed(run(if (writable) "SELECT INBOX" else "EXAMINE INBOX"))
        val codes = (reply.responses + reply.status).filterIsInstance<Status>().map { it.code }
        uidValidity = codes.filterIsInstance<ResponseCode.UidValidity>().lastOrNull()?.value ?: throw MailFailure.Unreadable("a mailbox without UIDVALIDITY")
        if (exists < 0) throw MailFailure.Unreadable("a mailbox without a count")
    }

    /** The newest messages, newest first. One whose row could not be read has a UID and nothing else. */
    fun newestRows(): List<FetchedRow> =
        if (exists == 0L) emptyList() else Commands.firstOfNewest(exists).let { first -> rows(Commands.newestRows(exists), first..Long.MAX_VALUE) }

    fun rows(block: LongRange): List<FetchedRow> = rows(Commands.rows(block), block)

    /**
     * News about other messages can come along; [asked] tells them apart. A server may say NO because of one message
     * and still send the others.
     */
    private fun rows(command: String, asked: LongRange): List<FetchedRow> {
        val reply = run(command)
        val rows = byUid(reply).values.filter { it.seq in asked }.sortedByDescending { it.uid }.take(Limits.LIST_STEP)
        if (rows.isEmpty()) needed(reply)
        return rows
    }

    /** Every message in [uids] is in the result. Null means its structure did not come or could not be read. */
    fun structures(uids: List<Long>): Map<Long, Part?> {
        val rows = byUid(run(Commands.structures(uids)))
        return uids.associateWith { rows[it]?.structure }
    }

    /** The first [bytes] of [section] of each message in [uids], without those that did not come. */
    fun starts(uids: List<Long>, section: String, bytes: Int): Map<Long, ByteArray> {
        val rows = byUid(run(Commands.starts(uids, section, bytes)))
        return uids.mapNotNull { uid -> rows[uid]?.sections?.get(section.uppercase())?.let { uid to it } }.toMap()
    }

    /** Up to [bytes] of [section], beginning at [from]. Null when there is no such message, or no more of it. */
    fun piece(uid: Long, section: String, from: Long, bytes: Int): ByteArray? {
        val reply = run(Commands.piece(uid, section, from, bytes))
        val row = byUid(reply)[uid]
        val piece = row?.sections?.get(section.uppercase())
        if (piece == null) {
            needed(reply)
            return null
        }
        if (row.origins[section.uppercase()] != from || piece.size > bytes) throw MailFailure.Unreadable("a piece that was not asked for")
        return piece
    }

    /**
     * How many messages have a UID of [uid] or more. Asked again if a message came or went meanwhile, so that the
     * count and [exists] are of the same moment.
     */
    fun countFrom(uid: Long): Long {
        repeat(COUNT_TRIES) {
            val before = changes
            val count = countOnce(uid)
            if (changes == before) return count
        }
        throw MailFailure.Unreadable("a mailbox that does not hold still")
    }

    private fun countOnce(uid: Long): Long {
        if ("ESEARCH" in capabilities) {
            val reply = needed(run(Commands.countFrom(uid)))
            val answers = reply.responses.map { it.untagged() }.filterIsInstance<Untagged.ExtendedSearch>()
            return answers.find { it.tag.equals(reply.status.tag, ignoreCase = true) }?.count ?: throw MailFailure.Unreadable("no count")
        }
        val answers = needed(run(Commands.listFrom(uid))).responses.map { it.untagged() }
        if (answers.any { it is Untagged.Garbled }) throw MailFailure.Unreadable("a search answer")
        return answers.filterIsInstance<Untagged.Search>().sumOf { it.numbers.size }.toLong()
    }

    /** Null when done, or the server's refusal. A message that is already gone counts as done. */
    fun setFlag(uid: Long, flag: String, on: Boolean): Status? = refusal(run(Commands.flag(uid, flag, on)))

    /**
     * Moves one message. Null when done, or the server's refusal. Only a reply that says which copy was made is
     * taken as proof of one: a server also says OK when the message was already gone.
     */
    fun move(uid: Long, target: String): Status? {
        val name = quoted(target) ?: throw MailFailure.Unreadable("a mailbox name outside ASCII")
        if (canMoveInOneStep) return refusal(run("UID MOVE $uid $name"))
        // A session that was lost half way can have left it marked, and a copy keeps its marks.
        setFlag(uid, DELETED, on = false)?.let { return it }
        val copy = run("UID COPY $uid $name")
        refusal(copy)?.let { return it }
        if ((copy.responses + copy.status).none { it is Status && it.code == ResponseCode.CopyUid }) return null
        val refused = setFlag(uid, DELETED, on = true) ?: refusal(run("UID EXPUNGE $uid"))
        // Left marked, it would vanish the next time any mail program expunges the inbox.
        if (refused != null) setFlag(uid, DELETED, on = false)
        return refused
    }

    /** Whatever happens here, the work is done. */
    fun logout() {
        try {
            run("LOGOUT")
        } catch (alreadyGone: MailFailure) {
            // The line is closed next in any case.
        }
    }

    private fun byUid(reply: Reply): Map<Long, FetchedRow> {
        val rows = LinkedHashMap<Long, FetchedRow>()
        for (response in reply.responses) {
            val row = (response.untagged() as? Untagged.Fetch)?.row ?: continue
            val uid = row.uid ?: continue
            rows[uid] = rows[uid]?.with(row) ?: row
        }
        return rows
    }

    private fun refusal(reply: Reply): Status? = (reply as? Reply.Refused)?.status

    private fun needed(reply: Reply): Reply = refusal(reply)?.let { throw MailFailure.Refused(it) } ?: reply

    private fun run(command: String, shownAs: String = command): Reply {
        val reply = wire.command(command, shownAs)
        for (response in reply.responses + reply.status) {
            if (response is Status) {
                if (response.code == ResponseCode.Alert) alert = response
                continue
            }
            when (val news = response.untagged()) {
                is Untagged.Exists -> {
                    if (news.count != exists) changes += 1
                    exists = news.count
                }
                is Untagged.Expunge -> {
                    changes += 1
                    exists = maxOf(0, exists - 1)
                }
                else -> Unit
            }
        }
        return reply
    }

    private companion object {
        const val DELETED = "\\Deleted"
        const val COUNT_TRIES = 5
    }
}

/** What the server said, on one line and short enough to show. */
fun Status.words(): String = oneLine(decodeText(text.toByteArray(Charsets.ISO_8859_1), null)).take(MAX_WORDS)

private const val MAX_WORDS = 300
