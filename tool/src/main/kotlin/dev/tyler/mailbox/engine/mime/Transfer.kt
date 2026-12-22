package dev.tyler.mailbox.engine.mime

import java.io.ByteArrayOutputStream

/*
 * Transfer encodings, back to bytes. Only the start of a part is ever fetched, so input may stop anywhere:
 * what comes out is then the start of what the whole would have given.
 */

/** Null when nobody here can read [encoding], which is in lower case. */
fun decodeTransfer(encoding: String, bytes: ByteArray): ByteArray? = when (encoding.trim()) {
    "7bit", "8bit", "binary", "" -> bytes
    "quoted-printable" -> decodeQuotedPrintable(bytes)
    "base64" -> decodeBase64(bytes)
    else -> null
}

internal fun isReadableTransfer(encoding: String): Boolean = decodeTransfer(encoding, ByteArray(0)) != null

/** An "=" that means nothing stays as it is. Spaces at the end of a line are a mail server's doing, and go. */
fun decodeQuotedPrintable(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(bytes.size)
    var i = 0
    while (i < bytes.size) {
        val c = bytes[i].toInt()
        if (c == SPACE || c == TAB) {
            val next = afterBlanks(bytes, i)
            if (!endsLine(bytes, next)) out.write(bytes, i, next - i)
            i = next
        } else if (c != EQUALS) {
            out.write(c)
            i += 1
        } else {
            val next = afterBlanks(bytes, i + 1)
            val high = hexValue(bytes, i + 1)
            if (endsLine(bytes, next)) {
                i = next + lineEndLength(bytes, next)
            } else if (high >= 0 && i + 2 == bytes.size) {
                i = bytes.size
            } else if (high >= 0 && hexValue(bytes, i + 2) >= 0) {
                out.write(high * 16 + hexValue(bytes, i + 2))
                i += 3
            } else {
                out.write(c)
                i += 1
            }
        }
    }
    return out.toByteArray()
}

private fun afterBlanks(bytes: ByteArray, from: Int): Int {
    var i = from
    while (i < bytes.size && (bytes[i].toInt() == SPACE || bytes[i].toInt() == TAB)) i += 1
    return i
}

/** True at a line end, at the end of the input, and at a CR whose line feed may have been cut off. */
private fun endsLine(bytes: ByteArray, at: Int): Boolean =
    at == bytes.size || bytes[at].toInt() == LF || (bytes[at].toInt() == CR && (at + 1 == bytes.size || bytes[at + 1].toInt() == LF))

private fun lineEndLength(bytes: ByteArray, at: Int): Int = when {
    at == bytes.size -> 0
    bytes[at].toInt() == CR && at + 1 < bytes.size -> 2
    else -> 1
}

internal fun hexValue(bytes: ByteArray, at: Int): Int = if (at < bytes.size) Character.digit(bytes[at].toInt().toChar(), 16) else -1

fun decodeBase64(bytes: ByteArray): ByteArray = Base64Decoder().next(bytes)

/** One part that comes in pieces, cut anywhere. Together they give what the whole would have given. */
interface TransferDecoder {
    fun next(bytes: ByteArray): ByteArray

    /** What could not be read without knowing what follows, once nothing does. */
    fun rest(): ByteArray = ByteArray(0)

    companion object {
        /** Null when nobody here can read [encoding], which is in lower case. */
        fun of(encoding: String): TransferDecoder? = when (encoding.trim()) {
            "quoted-printable" -> QuotedPrintableDecoder()
            "base64" -> Base64Decoder()
            else -> if (isReadableTransfer(encoding)) PlainDecoder else null
        }
    }
}

private object PlainDecoder : TransferDecoder {
    override fun next(bytes: ByteArray): ByteArray = bytes
}

/** Anything outside the alphabet is skipped. Padding ends a group, and another may follow it. */
private class Base64Decoder : TransferDecoder {
    private var bits = 0
    private var held = 0

    override fun next(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size * 3 / 4 + 3)
        for (b in bytes) {
            val value = when (val c = b.toInt().toChar()) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '+' -> 62
                '/' -> 63
                '=' -> { held = 0; continue }
                else -> continue
            }
            bits = (bits shl 6) or value
            held += 6
            if (held >= 8) {
                held -= 8
                out.write(bits shr held)
            }
        }
        return out.toByteArray()
    }
}

private class QuotedPrintableDecoder : TransferDecoder {
    private var held = ByteArray(0)

    override fun next(bytes: ByteArray): ByteArray {
        val all = held + bytes
        val end = settledEnd(all)
        held = all.copyOfRange(end, all.size)
        return decodeQuotedPrintable(all.copyOf(end))
    }

    override fun rest(): ByteArray = decodeQuotedPrintable(held)

    /** Where the bytes end that mean the same whatever follows: not in blanks, a CR, or a sign that is not complete. */
    private fun settledEnd(bytes: ByteArray): Int {
        var end = bytes.size
        while (end > 0) {
            val last = bytes[end - 1].toInt()
            if (last == SPACE || last == TAB || last == CR || last == EQUALS) end -= 1
            else if (end > 1 && bytes[end - 2].toInt() == EQUALS) end -= 2
            else break
        }
        // No honest line has that many. Whatever it is, it is not kept until it ends.
        return if (bytes.size - end > MOST_HELD) bytes.size else end
    }

    private companion object {
        const val MOST_HELD = 4 * 1024
    }
}

private const val EQUALS = 61
private const val SPACE = 32
private const val TAB = 9
private const val CR = 13
private const val LF = 10
