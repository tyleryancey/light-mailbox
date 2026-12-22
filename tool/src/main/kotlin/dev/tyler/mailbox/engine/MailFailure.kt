package dev.tyler.mailbox.engine

import dev.tyler.mailbox.engine.imap.Status
import java.io.IOException

/**
 * Everything that can end a session. The engine throws nothing else. No message ever holds a command or
 * anything the user typed, so a failure can be logged or shown as it is.
 */
sealed class MailFailure(message: String, cause: Throwable? = null) : IOException(message, cause) {
    /** The server could not be reached at all. */
    class NoConnection(cause: Throwable?) : MailFailure("no connection", cause)

    /** The connection is not provably to the right server. Nothing was sent. */
    class TlsRefused(reason: String, cause: Throwable? = null) : MailFailure("no secure connection: $reason", cause)

    /** The server took too long, or the session's time ran out. */
    class TimedOut(cause: Throwable? = null) : MailFailure("timed out", cause)

    /** The connection ended in the middle of something. */
    class StreamEnded(cause: Throwable? = null) : MailFailure("the connection ended", cause)

    /** The server said goodbye before it had answered. */
    class ServerBye(val status: Status) : MailFailure("the server ended the session")

    /** The server said NO to a step that the rest depends on. */
    class Refused(val status: Status) : MailFailure("the server refused")

    /** The server sent something that does not follow the protocol. */
    class Unreadable(what: String) : MailFailure("unreadable reply: $what")
}
