package dev.tyler.mailbox.engine.sync

import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.imap.Credentials
import dev.tyler.mailbox.engine.imap.Targets
import dev.tyler.mailbox.engine.mime.Attached
import java.time.Instant

/** What is stored about one account when a session starts. */
class AccountState(
    val provider: Provider,
    val credentials: Credentials,
    val targets: Targets = Targets(null, null),
    /** Null before the first check. */
    val uidValidity: Long? = null,
    val listed: List<Long> = emptyList(),
    /** Messages whose text need not be fetched again. */
    val haveText: Set<Long> = emptySet(),
    val queue: List<PendingOp> = emptyList(),
)

/** What to store about the account itself. */
class SignedIn(val loginName: String, val targets: Targets, private val canMove: Boolean, val alert: String?) {
    val canArchive: Boolean get() = canMove && targets.archive != null
    val canTrash: Boolean get() = canMove && targets.trash != null
}

/** One line of the list. When not [readable], only [uid] is certain. */
class MessageRow(
    val uid: Long,
    val sender: String,
    val address: String,
    val subject: String,
    val receivedAt: Instant?,
    val seen: Boolean,
    val flagged: Boolean,
    val size: Long,
    val readable: Boolean,
)

/** NONE: the message has nothing to show as text. UNREADABLE: it did not come, or could not be read. */
enum class BodyState { READY, NONE, UNREADABLE }

class MessageBody(val state: BodyState, val text: String, val cut: Boolean, val files: List<Attached>)

/** A queued change that need not be sent again. [refusal] is null if it was made, or what the server said, maybe nothing. */
class Settled(val op: PendingOp, val refusal: String?)

/**
 * The outcome of a check, or of loading more. With [reset], the server has rebuilt the mailbox: every row, text and
 * queued change stored before must go, and so must the time of the last check, before anything here is stored.
 */
class Listing(
    val signedIn: SignedIn,
    val uidValidity: Long,
    val reset: Boolean,
    val inboxCount: Long,
    /** Newest first. */
    val rows: List<MessageRow>,
    val bodies: Map<Long, MessageBody>,
    /** Nothing older than the last row is left. */
    val isEnd: Boolean,
    val settled: List<Settled>,
)

class Flushed(val signedIn: SignedIn, val uidValidity: Long, val reset: Boolean, val settled: List<Settled>)

/** GONE: the message is no longer there. TOO_LARGE: it went on past [dev.tyler.mailbox.engine.Limits.FILE_BYTES]. */
enum class Fetched { WHOLE, GONE, TOO_LARGE }

/** All there is to store, or why there is nothing. A failure still says which changes the server had taken. */
sealed interface Outcome<out T> {
    class Done<T>(val value: T) : Outcome<T>

    /** No connection was made, because there was nothing to make one for. */
    data object NothingToDo : Outcome<Nothing>
    class Failed(val trouble: Trouble, val settled: List<Settled>) : Outcome<Nothing>
}

/** One for each sentence the tool has. */
sealed interface Trouble {
    data object NoConnection : Trouble
    data object NotSecure : Trouble
    data object PasswordRefused : Trouble
    data object NoAnswer : Trouble
    data object Unreadable : Trouble

    /** In the server's own words. */
    data class Said(val words: String) : Trouble
}
