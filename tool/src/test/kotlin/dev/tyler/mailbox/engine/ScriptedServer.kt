package dev.tyler.mailbox.engine

import dev.tyler.mailbox.engine.net.Connection
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The server's side of a session, in memory. It answers each expected command in turn and fails the test on
 * any other. Whatever the test, every command must also be one of the few [allowed], which name at most 25
 * messages. ("FETCH n:*" is one: that n is close to the end is for the tests of the range to show.)
 *
 * In a reply, TAG first or in quotes stands for the command's tag, and "TAG OK done" is added when the reply has no line that
 * starts with it. A line DROP ends the connection there.
 */
class ScriptedServer(vararg greeting: String) {
    private class Step(val command: String, val reply: List<String>)

    private val steps = ArrayDeque<Step>()
    private val toClient = ArrayDeque<Byte>()
    private val line = ByteArrayOutputStream()
    private var dropped = false
    var closed = false
        private set

    /** Commands as received, without their tags. */
    val received = ArrayList<String>()

    init {
        say(greeting.toList(), "*")
    }

    fun on(command: String, vararg reply: String): ScriptedServer {
        val ends = reply.any { it.startsWith("TAG ") || it == "DROP" }
        steps.add(Step(command, if (ends) reply.toList() else reply.toList() + "TAG OK done"))
        return this
    }

    fun connection(): Connection = Connection(input, output) { closed = true }

    /** Everything expected was asked for, and the line was closed. */
    fun finish() {
        assertEquals(emptyList(), steps.map { it.command }, "commands never sent")
        assertTrue(closed, "the connection is closed")
    }

    private fun say(lines: List<String>, tag: String) {
        for (text in lines) {
            if (text == "DROP") dropped = true else (text.replace(Regex("^TAG(?= )|(?<=\")TAG(?=\")"), tag) + "\r\n").toByteArray(Charsets.ISO_8859_1).forEach(toClient::add)
        }
    }

    private val input = object : InputStream() {
        override fun read(): Int = if (toClient.isEmpty()) -1 else toClient.removeFirst().toInt() and 0xff
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (toClient.isEmpty()) return -1
            val n = minOf(len, toClient.size)
            for (i in 0 until n) b[off + i] = toClient.removeFirst()
            return n
        }
    }

    private val output = object : OutputStream() {
        override fun write(b: Int) {
            if (dropped) throw java.net.SocketException("connection reset")
            line.write(b)
            if (b != '\n'.code) return
            val text = line.toString("ISO-8859-1").removeSuffix("\r\n")
            line.reset()
            val tag = text.substringBefore(' ')
            val command = text.substringAfter(' ')
            received.add(command)
            assertTrue(allowed(command), "not a command this tool may send: $command")
            val step = steps.removeFirstOrNull()
            assertEquals(step?.command, command, "the next command")
            say(step!!.reply, tag)
        }
    }

    companion object {
        private const val SET = """\d+(?:,\d+){0,24}"""
        fun allowed(command: String): Boolean = FORMS.any { it.matches(command) } &&
            (Regex("""FETCH (\d+):(\d+) .*""").matchEntire(command)?.destructured?.let { (from, to) -> to.toLong() - from.toLong() < 25 } ?: true)

        private val FORMS = listOf(
            """CAPABILITY""", """LOGOUT""", """AUTHENTICATE PLAIN [A-Za-z0-9+/=]+""", """LOGIN "[^"]+" "[^"]+"""", """LIST "" "\*"""",
            """(?:SELECT|EXAMINE) INBOX""",
            """FETCH \d+:(?:\*|\d+) \(UID FLAGS INTERNALDATE RFC822\.SIZE ENVELOPE\)""",
            """UID FETCH $SET \(BODYSTRUCTURE\)""",
            """UID FETCH $SET \(BODY\.PEEK\[\d+(?:\.\d+)*]<0\.(?:12288|98304)>\)""",
            """UID FETCH \d+ \(BODY\.PEEK\[\d+(?:\.\d+)*]<\d+\.131072>\)""",
            """UID SEARCH (?:RETURN \(COUNT\) )?UID \d+:4294967295""",
            """UID STORE \d+ [+-]FLAGS\.SILENT \(\\(?:Seen|Flagged|Deleted)\)""",
            """UID (?:MOVE|COPY) \d+ "[^"]+"""", """UID EXPUNGE \d+""",
        ).map(::Regex)
    }
}
