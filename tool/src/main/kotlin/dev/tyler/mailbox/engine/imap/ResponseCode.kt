package dev.tyler.mailbox.engine.imap

/** The bracketed part of a status response, where a server puts facts that a program can use. */
sealed interface ResponseCode {
    data class UidValidity(val value: Long) : ResponseCode
    data class UidNext(val value: Long) : ResponseCode

    /** Names in upper case. */
    data class Capability(val names: Set<String>) : ResponseCode
    data object ReadOnly : ResponseCode
    data object ReadWrite : ResponseCode
    data object Alert : ResponseCode
    data object AuthenticationFailed : ResponseCode
    data object Unavailable : ResponseCode

    /** The mailbox to copy or move to does not exist. */
    data object TryCreate : ResponseCode

    /** A copy or a move happened. Which UIDs it gave out is of no use to this tool. */
    data object CopyUid : ResponseCode
    data class Other(val name: String) : ResponseCode

    companion object {
        /** Splits the text of a status response into its code, if it starts with one, and the rest. */
        fun split(text: String): Pair<ResponseCode?, String> {
            if (!text.startsWith("[")) return null to text
            val close = text.indexOf(']')
            if (close < 0) return null to text
            return parse(text.substring(1, close)) to text.substring(close + 1).trim(' ')
        }

        private fun parse(inside: String): ResponseCode {
            val words = inside.split(' ').filter { it.isNotEmpty() }
            val name = words.firstOrNull().orEmpty().uppercase()
            val number = words.getOrNull(1)?.let(::unsigned32)
            return when (name) {
                "UIDVALIDITY" -> number?.let(::UidValidity)
                "UIDNEXT" -> number?.let(::UidNext)
                "CAPABILITY" -> Capability(words.drop(1).map { it.uppercase() }.toSet())
                "READ-ONLY" -> ReadOnly
                "READ-WRITE" -> ReadWrite
                "ALERT" -> Alert
                "AUTHENTICATIONFAILED" -> AuthenticationFailed
                "UNAVAILABLE" -> Unavailable
                "COPYUID" -> CopyUid
                "TRYCREATE" -> TryCreate
                else -> null
            } ?: Other(name)
        }
    }
}

/** An IMAP number: digits only, at most 32 bits, unsigned. Null for anything else. */
internal fun unsigned32(text: String): Long? {
    if (text.isEmpty() || text.length > 10 || text.any { it !in '0'..'9' }) return null
    return text.toLong().takeIf { it <= 0xFFFF_FFFFL }
}
