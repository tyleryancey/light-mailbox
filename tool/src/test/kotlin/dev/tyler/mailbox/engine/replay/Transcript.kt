package dev.tyler.mailbox.engine.replay

import java.io.ByteArrayOutputStream

/** One command of a recorded session, without its tag, and every byte the server sent before the next one. */
class Exchange(val tag: String, val command: String, val reply: ByteArray)

/**
 * A recorded session. The file is text: "#" starts a note, "C: " a line the client sent, "S: " a line from the server.
 * In a server line \r, \n, \\ and \xHH stand for one byte each, and \c at its end says that no line end followed.
 */
class Transcript(val greeting: ByteArray, val exchanges: List<Exchange>) {

    fun everything(): ByteArray = exchanges.fold(greeting) { all, next -> all + next.reply }

    companion object {
        fun parse(text: String): Transcript {
            val greeting = ByteArrayOutputStream()
            val commands = ArrayList<String>()
            val replies = ArrayList<ByteArrayOutputStream>()
            for (line in text.lines()) {
                when {
                    line.isEmpty() || line.startsWith("#") -> Unit
                    line.startsWith("C: ") -> {
                        commands.add(String(unescaped(line.substring(3)).first, Charsets.ISO_8859_1))
                        replies.add(ByteArrayOutputStream())
                    }
                    line == "S:" || line.startsWith("S: ") -> {
                        val (bytes, ended) = unescaped(line.drop(3))
                        val to = replies.lastOrNull() ?: greeting
                        to.write(bytes)
                        if (ended) to.write("\r\n".toByteArray())
                    }
                    else -> error("not a line of a transcript")
                }
            }
            return Transcript(greeting.toByteArray(), commands.mapIndexed { i, c -> Exchange(c.substringBefore(' '), c.substringAfter(' '), replies[i].toByteArray()) })
        }

        private fun unescaped(content: String): Pair<ByteArray, Boolean> {
            val out = ByteArrayOutputStream(content.length)
            var i = 0
            while (i < content.length) {
                if (content[i] != '\\') {
                    out.write(content[i++].code)
                    continue
                }
                when (content[i + 1]) {
                    'r' -> out.write(13)
                    'n' -> out.write(10)
                    '\\' -> out.write('\\'.code)
                    'x' -> { out.write(content.substring(i + 2, i + 4).toInt(16)); i += 2 }
                    'c' -> { check(i + 2 == content.length) { "an end before the end" }; return out.toByteArray() to false }
                    else -> error("an unknown escape")
                }
                i += 2
            }
            return out.toByteArray() to true
        }
    }
}
