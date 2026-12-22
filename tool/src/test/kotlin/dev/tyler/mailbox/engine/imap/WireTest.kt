package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.MailFailure
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WireTest {

    private fun latin1(text: String): ByteArray = text.toByteArray(Charsets.ISO_8859_1)

    private fun wire(script: String, sent: ByteArrayOutputStream = ByteArrayOutputStream(), trace: (String) -> Unit = {}): Wire =
        Wire(ByteArrayInputStream(latin1(script)), sent, trace)

    /** [before], then [size] bytes of [fill], then [after], without holding the middle in memory. */
    private fun long(before: String, size: Long, after: String, fill: Char = 'x'): InputStream = object : InputStream() {
        private val head = latin1(before)
        private val tail = latin1(after)
        private var at = 0L
        override fun read(): Int {
            val i = at++
            return when {
                i < head.size -> head[i.toInt()].toInt() and 0xff
                i < head.size + size -> fill.code
                i < head.size + size + tail.size -> tail[(i - head.size - size).toInt()].toInt() and 0xff
                else -> -1
            }
        }
    }

    private fun done(reply: Reply): Reply.Done = assertIs<Reply.Done>(reply, "the command was accepted")

    // Rule 1: bytes, lines and literals

    @Test
    fun greetingThenCapability() {
        val sent = ByteArrayOutputStream()
        val wire = wire("* OK ready for requests\r\n* CAPABILITY IMAP4rev1 IDLE\r\na1 OK done\r\n", sent)
        val greeting = assertIs<Status>(wire.read(), "greeting")
        assertEquals(StatusKind.OK, greeting.kind, "greeting kind")
        assertEquals("ready for requests", greeting.text, "greeting text")
        assertNull(greeting.tag, "the greeting has no tag")

        val reply = done(wire.command("CAPABILITY"))
        assertEquals("* CAPABILITY IMAP4rev1 IDLE", assertIs<Data>(reply.responses.single(), "data").text, "data line")
        assertEquals("a1 CAPABILITY\r\n", sent.toString("ISO-8859-1"), "bytes sent")
    }

    @Test
    fun aLiteralIsReadAsBytesAndTheLineContinues() {
        val reply = done(wire("* 1 FETCH (UID 7 ENVELOPE (\"d\" {6}\r\nhe\"l\r\n NIL))\r\na1 OK done\r\n").command("X"))
        val data = assertIs<Data>(reply.responses.single(), "data")
        assertContentEquals(latin1("he\"l\r\n"), data.literals.single(), "literal bytes, line break included")
        assertEquals("* 1 FETCH (UID 7 ENVELOPE (\"d\" {6} NIL))", data.text, "text either side of the literal")
    }

    @Test
    fun severalLiteralsAnEmptyOneAndTheNonSynchronizingForm() {
        val reply = done(wire("* 1 FETCH (A {3}\r\none B {0}\r\n C {2+}\r\nhi)\r\na1 OK\r\n").command("X"))
        val data = assertIs<Data>(reply.responses.single(), "data")
        assertEquals(listOf("one", "", "hi"), data.literals.map { String(it, Charsets.ISO_8859_1) }, "in order")
        assertEquals("* 1 FETCH (A {3} B {0} C {2+})", data.text, "joined text")
    }

    @Test
    fun aBlankLineIsForgiven() {
        val reply = done(wire("\r\n* 3 EXISTS\r\n\r\na1 OK\r\n").command("X"))
        assertEquals("* 3 EXISTS", assertIs<Data>(reply.responses.single(), "data").text, "one data line")
    }

    // Rule 2: status text is text

    @Test
    fun statusTextEndingInBracesIsNotALiteral() {
        val wire = wire("* OK see ticket {12}\r\n* NO warning {5}\r\na1 OK also {3}\r\n* OK next\r\n")
        assertEquals("see ticket {12}", assertIs<Status>(wire.read(), "greeting").text, "greeting text")
        val reply = done(wire.command("NOOP"))
        assertEquals("also {3}", reply.status.text, "tagged text")
        assertEquals("next", assertIs<Status>(wire.read(), "after").text, "nothing was swallowed")
    }

    @Test
    fun statusWordsInAnyCaseAndWithDoubledSpaces() {
        assertEquals("fine", done(wire("a1  ok  fine\r\n").command("X")).status.text, "lenient status")
        assertEquals("", done(wire("a1 OK\r\n").command("X")).status.text, "no text at all")
    }

    @Test
    fun aTaggedLineThatIsNoStatusIsUnreadable() {
        assertFailsWith<MailFailure.Unreadable>("tagged nonsense") { wire("a1 HELLO\r\n").command("X") }
        assertFailsWith<MailFailure.Unreadable>("someone else's tag") { wire("a9 OK\r\n").command("X") }
    }

    // Rule 6 as far as the wire goes: refusals are results, and secrets stay hidden

    @Test
    fun aRefusalIsAResultAndHidesTheCommand() {
        val traced = ArrayList<String>()
        val wire = wire("a1 NO [AUTHENTICATIONFAILED] Invalid credentials\r\na2 BAD what\r\n", trace = { traced.add(it) })
        val refused = assertIs<Reply.Refused>(wire.command("LOGIN \"user@example.com\" \"not-a-real-password\"", "LOGIN <credentials>"))
        assertEquals(StatusKind.NO, refused.status.kind, "NO")
        assertEquals(ResponseCode.AuthenticationFailed, refused.status.code, "the server's reason")
        assertEquals(StatusKind.BAD, assertIs<Reply.Refused>(wire.command("X"), "BAD is a refusal too").status.kind, "BAD")
        assertEquals(listOf("a1 LOGIN <credentials>", "a2 X"), traced, "the trace shows the hidden form")
        assertFalse(refused.toString().contains("not-a-real"), "and so does the result")
    }

    @Test
    fun aLostConnectionDuringLoginDoesNotShowThePassword() {
        val error = assertFailsWith<MailFailure>("end of stream") { wire("").command("LOGIN u not-a-real-password", "LOGIN <credentials>") }
        assertFalse(error.toString().contains("not-a-real"), "the password is not in the error")
    }

    @Test
    fun aCommandCannotCarryASecondLine() {
        val sent = ByteArrayOutputStream()
        val error = assertFailsWith<MailFailure>("a line break in a command") { wire("a1 OK\r\n", sent).command("X\r\na2 DELETE INBOX") }
        assertFalse(error.toString().contains("DELETE"), "the command is not repeated in the error")
        assertEquals(0, sent.size(), "nothing was sent")
    }

    @Test
    fun aContinuationIsCancelledOnce() {
        val sent = ByteArrayOutputStream()
        val reply = wire("+ go on\r\na1 BAD cancelled\r\n", sent).command("AUTHENTICATE PLAIN xyz", "AUTHENTICATE PLAIN <credentials>")
        assertIs<Reply.Refused>(reply, "cancelled")
        assertEquals("a1 AUTHENTICATE PLAIN xyz\r\n*\r\n", sent.toString("ISO-8859-1"), "the cancel line")
        assertFailsWith<MailFailure.Unreadable>("a server that keeps asking") { wire("+\r\n+\r\n").command("X") }
    }

    // Rule 7: how sessions end

    @Test
    fun byeBeforeTheTaggedLineFails() {
        val error = assertFailsWith<MailFailure.ServerBye>("BYE") { wire("* BYE Session expired\r\na1 OK\r\n").command("NOOP") }
        assertEquals("Session expired", error.status.text, "the server's words are kept")
    }

    @Test
    fun byeDuringLogoutIsNormal() {
        assertEquals(1, done(wire("* BYE see you\r\na1 OK\r\n").command("LOGOUT")).responses.size, "BYE, then OK")
    }

    @Test
    fun endOfStreamFailsWhereverItFalls() {
        val whole = "* 1 FETCH (A {5}\r\nhello)\r\na1 OK done\r\n"
        for (cut in 0 until whole.length - 1) {
            assertFailsWith<MailFailure.StreamEnded>("cut after $cut bytes") { wire(whole.take(cut)).command("X") }
        }
        done(wire(whole).command("X"))
    }

    @Test
    fun aReadThatTimesOutSaysSo() {
        val stalled = object : InputStream() {
            override fun read(): Int = throw SocketTimeoutException("Read timed out")
        }
        assertFailsWith<MailFailure.TimedOut>("timeout") { Wire(stalled, ByteArrayOutputStream()).read() }
    }

    // Rule 8: caps cost a row, not the session

    @Test
    fun oneRowOfEightyKilobytesCostsThatRowOnly() {
        val script = StringBuilder()
        for (seq in 1..25) {
            val subject = if (seq == 12) "s".repeat(80 * 1024) else "s"
            script.append("* $seq FETCH (UID ${100 + seq} ENVELOPE (NIL \"$subject\"))\r\n")
        }
        val wire = wire("${script}a1 OK\r\n* OK still in step\r\n")
        val responses = done(wire.command("FETCH")).responses
        assertEquals(25, responses.size, "every response is accounted for")
        val lost = assertIs<Oversize>(responses[11], "the long one")
        assertTrue(lost.prefix.startsWith("* 12 FETCH (UID 112 ENVELOPE"), "its start is kept: ${lost.prefix.take(40)}")
        assertTrue(lost.prefix.length <= 1024, "and only its start")
        assertEquals(24, responses.count { it is Data }, "the rest are whole")
        assertEquals("still in step", assertIs<Status>(wire.read(), "next").text, "the session goes on")
    }

    @Test
    fun aLineAtTheCapPassesAndOneByteMoreDoesNot() {
        val start = "* X "
        val fits = "x".repeat(Limits.LINE_BYTES - start.length)
        assertIs<Data>(done(wire("$start$fits\r\na1 OK\r\n").command("X")).responses.single(), "exactly at the cap")
        assertIs<Oversize>(done(wire("$start${fits}x\r\na1 OK\r\n").command("X")).responses.single(), "one over")
    }

    @Test
    fun aLiteralOverTheCapIsSkippedAndTheSessionGoesOn() {
        val size = Limits.LITERAL_BYTES + 1L
        val wire = Wire(long("* 4 FETCH (UID 9 BODY[1] {$size}\r\n", size, " FLAGS ())\r\na1 OK\r\n"), ByteArrayOutputStream())
        val lost = assertIs<Oversize>(done(wire.command("X")).responses.single(), "skipped")
        assertTrue(lost.prefix.startsWith("* 4 FETCH (UID 9 "), "its start is kept")
        val exact = Limits.LITERAL_BYTES.toLong()
        val fits = Wire(long("* 4 FETCH (BODY[1] {$exact}\r\n", exact, ")\r\na1 OK\r\n"), ByteArrayOutputStream())
        assertEquals(Limits.LITERAL_BYTES, assertIs<Data>(done(fits.command("X")).responses.single(), "at the cap").literals.single().size, "whole")
    }

    @Test
    fun anAbsurdLiteralIsRefusedWithoutAllocating() {
        assertFailsWith<MailFailure.StreamEnded>("the bytes never come") { wire("* 1 FETCH (BODY[] {999999999}\r\n").read() }
        assertFailsWith<MailFailure.Unreadable>("no end can be found") { wire("* 1 FETCH (BODY[] {99999999999999999999}\r\n").read() }
    }

    @Test
    fun aLiteralAnnouncedByAnOverlongLineIsStillSkipped() {
        val fake = "a1 OK not this one\r\n"
        val line = "* 2 FETCH (ENVELOPE (\"" + "e".repeat(70 * 1024) + "\" {${fake.length}}\r\n"
        val reply = done(wire("$line$fake NIL))\r\na1 OK the real one\r\n").command("X"))
        assertEquals("the real one", reply.status.text, "mail content is not taken for the server's reply")
        assertIs<Oversize>(reply.responses.single(), "the long response")
    }

    @Test
    fun manyLiteralsAreCappedTogether() {
        val piece = Limits.LITERAL_BYTES
        val each = "x".repeat(piece)
        val script = "* 1 FETCH (A {$piece}\r\n$each B {$piece}\r\n$each C {$piece}\r\n$each)\r\na1 OK\r\n"
        assertIs<Oversize>(done(wire(script).command("X")).responses.single(), "over the response cap")
    }

    @Test
    fun anOverlongStatusLineIsStillAStatus() {
        val reply = done(wire("a1 OK " + "w".repeat(100 * 1024) + " {5}\r\n").command("X"))
        assertTrue(reply.status.text.length <= Limits.LINE_BYTES, "cut, not refused")
    }

    @Test
    fun aFloodOfSmallLinesEnds() {
        val line = latin1("* 1 FETCH (FLAGS ())\r\n")
        val endless = object : InputStream() {
            private var at = 0L
            override fun read(): Int = line[(at++ % line.size).toInt()].toInt()
        }
        assertFailsWith<MailFailure.Unreadable>("a reply without end") { Wire(endless, ByteArrayOutputStream()).command("X") }
    }

    // Quoted strings sent by the tool

    @Test
    fun quotedEscapesAndRefuses() {
        assertEquals("\"Deleted Messages\"", quoted("Deleted Messages"), "plain")
        assertEquals("\"a\\\\b\\\"c\"", quoted("a\\b\"c"), "backslash and quote are escaped")
        for (bad in listOf("a\r\nb", "caf\u00e9", "a\u0000b", "a\u007fb")) assertNull(quoted(bad), "cannot be quoted")
    }

    // Found in review

    @Test
    fun noOtherStatusHasALiteralEither() {
        val wire = wire("+ send {5}\r\n* PREAUTH in {5}\r\n* BYE off {5}\r\n* 1 EXISTS\r\n")
        assertIs<Continuation>(wire.read(), "a request for input")
        assertEquals("in {5}", assertIs<Status>(wire.read(), "preauth").text, "preauth")
        assertEquals("off {5}", assertIs<Status>(wire.read(), "bye").text, "bye")
        assertEquals("* 1 EXISTS", assertIs<Data>(wire.read(), "still in step").text, "still in step")
    }

    @Test
    fun whatArrivesInsideACommandIsKeptInOrderEvenWhenItIsRefused() {
        val news = "* 30 EXPUNGE\r\n* 29 EXISTS\r\n* 4 FETCH (FLAGS ())\r\n"
        val wire = wire(news + "a1 NO no room\r\n" + news + "a2 OK done\r\n")
        for (reply in listOf(wire.command("NOOP"), wire.command("NOOP"))) {
            assertEquals(listOf("* 30 EXPUNGE", "* 29 EXISTS", "* 4 FETCH (FLAGS ())"), reply.responses.map { assertIs<Data>(it).text }, "${reply.status.kind}")
        }
    }

    @Test
    fun onlyBothCharactersEndALine() {
        val wire = wire("* 1 FETCH (ENVELOPE (NIL \"hi\na1 OK forged\"))\r\na1 OK real\r\n")
        assertEquals("real", done(wire.command("NOOP")).status.text, "a line feed inside a subject is part of the subject")
        assertEquals("* X {5}\r", assertIs<Data>(wire("* X {5}\r\r\n* 1 EXISTS\r\n").read(), "a stray return").text, "announces nothing")
    }

    @Test
    fun aLiteralSizePaddedOutOfSightIsUnreadable() {
        assertFailsWith<MailFailure.Unreadable>("not taken for text") { wire("* X {${"0".repeat(80)}3}\r\nabc\r\n").read() }
        assertEquals("* X ${"0".repeat(80)}3", assertIs<Data>(wire("* X ${"0".repeat(80)}3\r\n").read(), "digits alone").text, "are only digits")
        assertEquals("* X {3}5}", assertIs<Data>(wire("* X {3}\r\nabc5}\r\n").read(), "a brace after a literal").text, "announces nothing")
    }

    @Test
    fun manyLinesOfOneResponseCountTogether() {
        val wire = wire("* X " + ("y".repeat(60_000) + "{0}\r\n").repeat(9) + "\r\n* 1 EXISTS\r\n")
        assertIs<Oversize>(wire.read(), "540 KB in lines, each allowed")
        assertEquals("* 1 EXISTS", assertIs<Data>(wire.read(), "still in step").text, "still in step")
    }

    @Test
    fun aLiteralThatWouldPassTheResponseCapIsNeverHeld() {
        var largest = 0
        val size = Limits.LITERAL_BYTES
        val piece = "{$size}\r\n" + "z".repeat(size)
        val input = object : java.io.FilterInputStream(ByteArrayInputStream(latin1("* X $piece$piece$piece\r\n"))) {
            var literals = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (++literals > 1) largest = maxOf(largest, len) }
        }
        assertIs<Oversize>(Wire(input, ByteArrayOutputStream()).read(), "768 KB")
        assertTrue(largest < size, "the second and third are read in small pieces: $largest")
    }
}
