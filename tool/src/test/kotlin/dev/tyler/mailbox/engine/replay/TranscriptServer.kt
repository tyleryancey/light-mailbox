package dev.tyler.mailbox.engine.replay

import dev.tyler.mailbox.engine.ScriptedServer
import dev.tyler.mailbox.engine.net.Connection
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.test.assertTrue

/**
 * Plays the server's side of a recording to this tool's own session. A command gets the reply its like got when it was
 * recorded, with the tag changed. The probe that made the recordings did not ask for quite the same things, so a few
 * commands are matched to the nearest one, and each such case is kept in [stretched].
 */
class TranscriptServer(private val recording: Transcript) {
    val received = ArrayList<String>()
    val stretched = LinkedHashSet<String>()

    private val toClient = ArrayDeque<Byte>().apply { recording.greeting.forEach(::add) }
    private val used = HashSet<Exchange>()

    fun connection(): Connection = Connection(input, output) { }

    private val input = object : InputStream() {
        override fun read(): Int = if (toClient.isEmpty()) -1 else toClient.removeFirst().toInt() and 0xff
    }

    private val output = object : OutputStream() {
        private val line = ByteArrayOutputStream()
        override fun write(b: Int) {
            line.write(b)
            if (b != 10) return
            val text = line.toString("ISO-8859-1").trimEnd()
            line.reset()
            answer(text.substringBefore(' '), text.substringAfter(' '))
        }
    }

    private fun answer(tag: String, command: String) {
        received.add(command)
        assertTrue(ScriptedServer.allowed(command), "not a command this tool may send")
        val reply = recorded(command) ?: stretch(command) ?: error("nothing recorded is like: ${command.replace(Regex("\\d+"), "n")}")
        // A count names the command it answers.
        String(reply, Charsets.ISO_8859_1).replace(Regex("""\(TAG "[^"]*"\)"""), "(TAG \"$tag\")").toByteArray(Charsets.ISO_8859_1).forEach(toClient::add)
        // The reply's last line carries the recorded tag.
        toClient.addAll("$tag OK replayed\r\n".toByteArray().toList())
    }

    /** What came before the tagged line of the same command, or the whole line's code when it has one. */
    private fun recorded(command: String): ByteArray? {
        val wanted = alike(command)
        val exchange = recording.exchanges.find { alike(it.command) == wanted && it !in used } ?: return null
        used.add(exchange)
        return untagged(exchange)
    }

    private fun untagged(exchange: Exchange): ByteArray {
        val text = String(exchange.reply, Charsets.ISO_8859_1)
        val last = text.trimEnd().substringAfterLast("\r\n")
        check(last.startsWith("${exchange.tag} OK")) { "the recording has a refusal" }
        val before = text.trimEnd().dropLast(last.length)
        // A tagged code, such as COPYUID, is as good in an untagged OK.
        return (before + last.replaceFirst(exchange.tag, "*") + "\r\n").toByteArray(Charsets.ISO_8859_1)
    }

    /** Credentials were never recorded, and the numbers in a set may come in any order. */
    private fun alike(command: String): String = when {
        command.startsWith("AUTHENTICATE PLAIN ") -> "AUTHENTICATE PLAIN"
        command.startsWith("UID FETCH ") -> command.split(' ', limit = 4).let { (_, _, set, items) -> "UID FETCH ${set.split(',').map(String::toLong).sorted()} $items" }
        else -> command
    }

    private fun stretch(command: String): ByteArray? {
        fun from(what: String, pick: (Exchange) -> Boolean): ByteArray? = recording.exchanges.find(pick)?.let { stretched.add(what); untagged(it) }
        return when {
            // Gmail volunteers the new list on signing in, and the probe did not ask again.
            command == "CAPABILITY" -> from("CAPABILITY after sign-in: from the sign-in's own reply") { it.command.startsWith("AUTHENTICATE") }
            command.startsWith("FETCH ") -> {
                val range = command.split(' ')[1]
                from("rows: recorded with fewer items") { it.command.startsWith("FETCH $range ") }
            }
            "BODY.PEEK[" in command -> {
                stretched.add("texts: only one, of another section, was recorded")
                val section = command.substringAfter("BODY.PEEK").substringBefore('<')
                val uids = command.split(' ')[2].split(',')
                recording.exchanges.find { "BODY.PEEK[TEXT]" in it.command && it.command.split(' ')[2] in uids }
                    ?.let { String(untagged(it), Charsets.ISO_8859_1).replace("BODY[TEXT]", "BODY$section").toByteArray(Charsets.ISO_8859_1) } ?: ByteArray(0)
            }
            command.endsWith(" -FLAGS.SILENT (\\Deleted)") -> { stretched.add("taking a mark off before a copy: not recorded"); ByteArray(0) }
            else -> null
        }
    }
}
