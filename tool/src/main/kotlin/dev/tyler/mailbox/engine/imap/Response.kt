package dev.tyler.mailbox.engine.imap

/** One thing the server said. */
sealed interface Response

enum class StatusKind { OK, NO, BAD, BYE, PREAUTH }

/** OK, NO, BAD, BYE or PREAUTH. [tag] is null for an untagged one. [text] is the server's free text. */
class Status(val tag: String?, val kind: StatusKind, val code: ResponseCode?, val text: String) : Response

/**
 * Untagged data. Where the server sent a literal, the lines either side of it are joined: [text] keeps each
 * "{n}" marker and the literal's bytes are in [literals], in order. Characters in [text] stand for bytes.
 */
class Data(val text: String, val literals: List<ByteArray>) : Response

/** The server asks for more input. */
data object Continuation : Response

/** Untagged data that passed a cap. It was read to its end and dropped; [prefix] is how it began. */
class Oversize(val prefix: String) : Response

/** What came back for one command. */
sealed interface Reply {
    val status: Status

    /** The server said OK. [responses] is everything untagged that came before it. */
    class Done(override val status: Status, val responses: List<Response>) : Reply

    /** The server said NO or BAD. The stream is still in step, so the session can go on. */
    class Refused(override val status: Status) : Reply
}
