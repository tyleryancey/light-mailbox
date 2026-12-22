package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.MailFailure
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

/**
 * IMAP over a pair of streams: lines, literals, tags and caps, and nothing about what the data means.
 *
 * A response that passes a cap is read to its end and dropped, so it costs whatever it described and not
 * the session. No length the server gives is trusted before it is checked.
 *
 * [trace] sees each command as it may be shown, never as it was sent.
 */
class Wire(
    private val input: InputStream,
    private val output: OutputStream,
    private val trace: (String) -> Unit = {},
) {
    private var lastTag = 0

    /** Reads one response. Blank lines between responses are skipped. */
    fun read(): Response = failing {
        var line = readLine()
        while (line.kept.isEmpty() && !line.over) line = readLine()
        if (line.kept.startsWith("+")) Continuation else status(line) ?: data(line)
    }

    /**
     * Sends one command and reads up to its tagged reply. [shownAs] stands for the command in the trace, so a
     * password never reaches it.
     */
    fun command(command: String, shownAs: String = command): Reply {
        if (command.any { it == '\r' || it == '\n' }) throw MailFailure.Unreadable("a command cannot hold a line break")
        val tag = "a${++lastTag}"
        trace("$tag $shownAs")
        send("$tag $command")
        val leaving = command.equals("LOGOUT", ignoreCase = true)
        val responses = ArrayList<Response>()
        var held = 0L
        var cancelled = false
        while (true) {
            val response = read()
            if (response is Continuation) {
                // Only AUTHENTICATE can be answered with "+" here. "*" cancels it and the tag is then refused.
                if (cancelled) throw MailFailure.Unreadable("the server keeps asking for input")
                cancelled = true
                send("*")
                continue
            }
            if (response is Status && response.tag != null) {
                if (response.tag != tag) throw MailFailure.Unreadable("a reply to another command")
                return if (response.kind == StatusKind.OK) Reply.Done(response, responses) else Reply.Refused(response, responses)
            }
            if (response is Status && response.kind == StatusKind.BYE && !leaving) throw MailFailure.ServerBye(response)
            held += weight(response)
            if (held > Limits.REPLY_BYTES) throw MailFailure.Unreadable("a reply without end")
            responses.add(response)
        }
    }

    private fun send(line: String) = failing {
        output.write("$line\r\n".toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    /** About what [response] costs to hold. The constant keeps very many very small ones from being free. */
    private fun weight(response: Response): Long = OBJECT_BYTES + when (response) {
        is Data -> response.text.length + response.literals.sumOf { it.size.toLong() + OBJECT_BYTES }
        is Status -> response.text.length.toLong()
        is Oversize -> response.prefix.length.toLong()
        Continuation -> 0L
    }

    /** [line] as a status response, or null if it is untagged data. Status text can end in "{5}" and mean nothing by it. */
    private fun status(line: Line): Status? {
        val first = line.kept.trimStart(' ')
        val tag = first.substringBefore(' ')
        val afterTag = first.substringAfter(' ', "").trimStart(' ')
        val word = afterTag.substringBefore(' ').uppercase()
        val kind = StatusKind.entries.find { it.name == word }
        if (kind == null) {
            if (tag != "*") throw MailFailure.Unreadable("neither data nor a status")
            return null
        }
        val (code, text) = ResponseCode.split(afterTag.substringAfter(' ', "").trim(' '))
        return Status(tag.takeIf { it != "*" }, kind, code, text)
    }

    private fun data(first: Line): Response {
        val text = StringBuilder(first.kept)
        val literals = ArrayList<ByteArray>()
        var line = first
        var total = first.kept.length.toLong()
        var over = first.over
        while (true) {
            val size = literalAtEnd(line.tail) ?: break
            total += size
            over = over || size > Limits.LITERAL_BYTES || total > Limits.RESPONSE_BYTES
            if (over) skip(size) else literals.add(readExactly(size.toInt()))
            line = readLine()
            total += line.kept.length
            over = over || line.over || total > Limits.RESPONSE_BYTES
            if (over) literals.clear() else text.append(line.kept)
        }
        return if (over) Oversize(text.take(PREFIX_CHARS).toString()) else Data(text.toString(), literals)
    }

    /** The size a line ends by announcing, as in "{12}" or "{12+}". */
    private fun literalAtEnd(tail: String): Long? {
        val digits = LITERAL_AT_END.find(tail)?.groupValues?.get(1) ?: return null
        // Longer than this and no reading would ever reach the end of it. Empty means its start is out of sight.
        if (digits.length !in 1..18) throw MailFailure.Unreadable("an impossible literal")
        return digits.toLong()
    }

    /**
     * One line without its line end. [kept] is all of it, or its first bytes when it is [over] the cap. [tail] is
     * its last bytes either way, because a line too long to keep can still announce a literal.
     */
    private class Line(val kept: String, val tail: String, val over: Boolean)

    private val buffer = ByteArray(Limits.LINE_BYTES + 1)
    private val last = ByteArray(TAIL_BYTES)

    private fun readLine(): Line {
        var length = 0L
        while (true) {
            val b = input.read()
            if (b < 0) throw MailFailure.StreamEnded()
            // Only both characters end a line. A line feed alone could be a server's slip inside a quoted subject,
            // and ending the line there would let a sender write the next one.
            if (b == LF && length > 0 && last[((length - 1) % TAIL_BYTES).toInt()].toInt() == CR) break
            if (length < buffer.size) buffer[length.toInt()] = b.toByte()
            last[(length % TAIL_BYTES).toInt()] = b.toByte()
            length += 1
        }
        length -= 1
        val over = length > Limits.LINE_BYTES
        val kept = String(buffer, 0, minOf(length, Limits.LINE_BYTES.toLong()).toInt(), Charsets.ISO_8859_1)
        if (!over) return Line(kept, kept.takeLast(TAIL_BYTES), over = false)
        val tail = StringBuilder()
        // One byte fewer than the ring holds, because the ring may also hold the CR just dropped.
        for (i in length - (TAIL_BYTES - 1) until length) tail.append((last[(i % TAIL_BYTES).toInt()].toInt() and 0xff).toChar())
        return Line(kept, tail.toString(), over = true)
    }

    private fun readExactly(count: Int): ByteArray {
        val bytes = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val n = input.read(bytes, filled, count - filled)
            if (n < 0) throw MailFailure.StreamEnded()
            filled += n
        }
        return bytes
    }

    private fun skip(count: Long) {
        val scratch = ByteArray(SKIP_BYTES)
        var left = count
        while (left > 0) {
            val n = input.read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
            if (n < 0) throw MailFailure.StreamEnded()
            left -= n
        }
    }

    /** Turns whatever the streams throw into the engine's own failures. */
    private inline fun <T> failing(block: () -> T): T = try {
        block()
    } catch (e: MailFailure) {
        throw e
    } catch (e: InterruptedIOException) {
        throw MailFailure.TimedOut(e)
    } catch (e: IOException) {
        throw MailFailure.StreamEnded(e)
    }

    private companion object {
        const val CR = 13
        const val LF = 10
        const val TAIL_BYTES = 64
        const val PREFIX_CHARS = 512
        const val SKIP_BYTES = 8 * 1024
        const val OBJECT_BYTES = 64L
        val LITERAL_AT_END = Regex("""(?:\{(\d+)|^\d{19,})\+?\}\z""")
    }
}

/** [value] as an IMAP quoted string, or null when it holds something a quoted string cannot. */
fun quoted(value: String): String? {
    if (value.any { it.code < 0x20 || it.code > 0x7e }) return null
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
