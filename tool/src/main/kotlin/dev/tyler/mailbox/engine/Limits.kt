package dev.tyler.mailbox.engine

/** Every bound the tool keeps to, in one place. */
object Limits {
    /** Rows after a check, and rows added by one Load 25 more. */
    const val LIST_STEP = 25

    /** Rows an inbox can ever hold. Nothing can ask for one more. */
    const val LIST_MAX = 100

    /** Characters of text kept per message. */
    const val TEXT_CHARS = 8_000

    /** Characters shown of a text file. */
    const val FILE_CHARS = 20_000

    /** Bytes asked for of a plain part, and of an HTML part. */
    const val PLAIN_FETCH_BYTES = 12 * 1024
    const val HTML_FETCH_BYTES = 96 * 1024

    /** Guards against hostile or broken replies. */
    const val LINE_BYTES = 64 * 1024
    const val LITERAL_BYTES = 256 * 1024
    const val RESPONSE_BYTES = 512 * 1024

    /** All the responses to one command. The largest real one is 25 HTML parts, about 2.4 MB. */
    const val REPLY_BYTES = 4 * 1024 * 1024
    const val NESTING = 32
    const val BODY_PARTS = 100

    /** One attached file, decoded, and what is asked for of it at a time. */
    const val FILE_BYTES = 10 * 1024 * 1024
    const val PIECE_BYTES = 128 * 1024

    /** Fetching one file, from dialing to the end. */
    const val FILE_SESSION_MS = 10 * 60 * 1_000L

    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 15_000

    /** One check, load or flush of one account, from dialing to the end. */
    const val SESSION_MS = 30_000L

    /** Between checks of one account, counted from a successful one. */
    const val CHECK_INTERVAL_MS = 15 * 60 * 1_000L

    /** How long an archive or a move to Trash waits, and UNDO is offered. */
    const val HOLD_MS = 8_000L

    /** Characters in a scanned account code. */
    const val ACCOUNT_CODE_CHARS = 512
}
