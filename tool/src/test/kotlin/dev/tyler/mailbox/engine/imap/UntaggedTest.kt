package dev.tyler.mailbox.engine.imap

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What each untagged response means once it is read. */
class UntaggedTest {

    private fun parse(script: String): Untagged =
        Wire(ByteArrayInputStream("$script\r\n".toByteArray(Charsets.ISO_8859_1)), ByteArrayOutputStream()).read().untagged()

    private fun row(script: String): FetchedRow = assertIs<Untagged.Fetch>(parse(script), script).row

    private fun text(bytes: ByteArray?): String? = bytes?.let { String(it, Charsets.ISO_8859_1) }

    private val envelope = "(\"Mon, 02 Feb 2026 10:00:00 +0000\" \"Lunch\" ((\"Ada L\" NIL \"ada\" \"example.com\")) " +
        "((\"Ada L\" NIL \"ada\" \"example.com\")) NIL ((NIL NIL \"user\" \"example.com\")) NIL NIL NIL \"<m1@example.com>\")"

    // Counts

    @Test
    fun countsThatArriveUnasked() {
        assertEquals(26, assertIs<Untagged.Exists>(parse("* 26 EXISTS")).count, "exists")
        assertEquals(3, assertIs<Untagged.Expunge>(parse("* 3 expunge")).seq, "expunge, any case")
        assertEquals(4294967295, assertIs<Untagged.Exists>(parse("* 4294967295 EXISTS")).count, "32 bits, unsigned")
    }

    @Test
    fun whatIsNotKnownIsIgnored() {
        for (line in listOf("* 0 RECENT", "* FLAGS (\\Seen)", "* XAPPLE \"x\" (1 2", "* VANISHED (EARLIER) 1:5", "*", "* 5")) {
            assertIs<Untagged.Ignored>(parse(line), line)
        }
        assertIs<Untagged.Ignored>(parse("* XTHING {5}\r\na) (b more"), "an unknown one with a literal")
    }

    // Fetch data, in either server's order

    @Test
    fun aListRowWhateverTheOrder() {
        val gmail = row("* 41 FETCH (UID 900 RFC822.SIZE 5150 INTERNALDATE \"02-Feb-2026 10:00:05 +0000\" FLAGS (\\Seen \$Work) ENVELOPE $envelope)")
        val icloud = row("* 41 fetch (uid 900 flags (\\SEEN \$Work) internaldate \"02-Feb-2026 04:00:05 -0600\" rfc822.size 5150 envelope $envelope)")
        for (row in listOf(gmail, icloud)) {
            assertEquals(41, row.seq, "sequence number")
            assertEquals(900, row.uid, "uid")
            assertEquals(5150, row.size, "size")
            assertEquals(Instant.parse("2026-02-02T10:00:05Z"), row.arrived, "arrival")
            assertEquals(true, row.seen, "seen")
            assertEquals(false, row.flagged, "flagged")
            assertEquals("Lunch", text(row.envelope?.subject), "subject")
        }
    }

    @Test
    fun flagsAloneAreAFetchToo() {
        val row = row("* 7 FETCH (UID 12 FLAGS ())")
        assertEquals(false, row.seen, "an empty list means unread")
        assertNull(row.envelope, "nothing else was said")
        assertNull(row("* 7 FETCH (UID 12)").seen, "no flags sent is not the same as none set")
    }

    @Test
    fun sectionsAsLiteralStringOrNil() {
        assertEquals("hi)\r\n", text(row("* 7 FETCH (UID 12 BODY[1.2]<0> {5}\r\nhi)\r\n FLAGS ())").sections["1.2"]), "literal, origin dropped")
        assertEquals("hi", text(row("* 7 FETCH (body[text] \"hi\")").sections["TEXT"]), "quoted string")
        assertContentEquals(ByteArray(0), row("* 7 FETCH (BODY[1] NIL)").sections["1"], "NIL is an empty part")
        assertContentEquals(ByteArray(0), row("* 7 FETCH (BODY[1] {0}\r\n)").sections["1"], "{0} too")
        assertTrue(row("* 7 FETCH (UID 1)").sections.isEmpty(), "none")
    }

    @Test
    fun aBrokenPartCostsThatPartOnly() {
        val row = row("* 7 FETCH (UID 12 INTERNALDATE \"yesterday\" RFC822.SIZE big ENVELOPE (NIL) FLAGS (\\Flagged) BODYSTRUCTURE (1 2))")
        assertEquals(12, row.uid, "the rest is read")
        assertEquals(true, row.flagged, "flags")
        assertNull(row.arrived, "date")
        assertNull(row.size, "size")
        assertNull(row.envelope, "envelope")
        assertNull(row.structure, "structure")
    }

    @Test
    fun aRowThatCannotBeReadStillSaysWhichItWas() {
        val broken = row("* 7 FETCH (UID 12 ENVELOPE (\"a\"")
        assertEquals(7, broken.seq, "sequence number")
        assertEquals(12, broken.uid, "uid, when it came first")
        assertNull(broken.envelope, "nothing else")
        assertNull(row("* 7 FETCH (ENVELOPE (NIL \"(UID 99 \"").uid, "a UID inside a subject is not believed")
        val long = row("* 8 FETCH (UID 13 ENVELOPE (NIL \"${"s".repeat(70_000)}\"))")
        assertEquals(8L to 13L, long.seq to long.uid, "an over-long row")
        assertIs<Untagged.Garbled>(parse("* SEARCH ${"1 ".repeat(40_000)}"), "an over-long answer that is no row")
    }

    // Envelope

    @Test
    fun envelopeSubjectAndFirstSender() {
        val e = assertNotNull(row("* 1 FETCH (ENVELOPE $envelope)").envelope, "envelope")
        assertEquals(listOf("Ada L", "ada", "example.com"), listOf(e.from?.name, e.from?.mailbox, e.from?.host).map(::text), "sender")
    }

    @Test
    fun envelopeWithNilsLiteralsAndGroups() {
        fun envelope(subject: String, from: String) =
            assertNotNull(row("* 1 FETCH (ENVELOPE (NIL $subject $from NIL NIL NIL NIL NIL NIL NIL) UID 5)").envelope, "$subject $from")
        val bare = envelope("NIL", "NIL")
        assertNull(bare.subject, "no subject")
        assertNull(bare.from, "no sender")
        assertEquals("a) \r\n\"b", text(envelope("{8}\r\na) \r\n\"b ", "NIL").subject)?.trimEnd(), "a literal subject with ) and a line break")
        val group = envelope("NIL", "((NIL NIL \"friends\" NIL)(\"Bo\" NIL \"bo\" \"example.com\")(NIL NIL NIL NIL))")
        assertEquals("bo", text(group.from?.mailbox), "the first real address in a group")
        assertNull(envelope("NIL", "((NIL NIL \"undisclosed\" NIL)(NIL NIL NIL NIL))").from, "a group with no one in it")
        assertNull(row("* 1 FETCH (ENVELOPE (NIL \"nine\" NIL NIL NIL NIL NIL NIL NIL))").envelope, "nine fields are not an envelope")
    }

    // Dates

    @Test
    fun internalDates() {
        fun date(text: String) = parseInternalDate(text)
        assertEquals(Instant.parse("2026-02-03T00:30:00Z"), date("02-Feb-2026 18:30:00 -0600"), "zone")
        assertEquals(Instant.parse("2026-02-02T18:30:00Z"), date(" 2-feb-2026 18:30:00 +0000"), "space-padded day, any case")
        assertEquals(Instant.parse("2026-02-02T13:00:00Z"), date("02-Feb-2026 18:30:00 +0530"), "half-hour zone")
        for (bad in listOf("", "02-Feb-2026", "31-Feb-2026 10:00:00 +0000", "02-Foo-2026 10:00:00 +0000", "02-Feb-2026 25:00:00 +0000", "02-Feb-2026 10:00:00 +9999")) {
            assertNull(date(bad), bad)
        }
    }

    // Searches and capabilities

    @Test
    fun searchAnswers() {
        assertEquals(listOf(2L, 84L, 4294967295L), assertIs<Untagged.Search>(parse("* SEARCH 2 84 4294967295")).numbers, "numbers")
        assertEquals(emptyList(), assertIs<Untagged.Search>(parse("* SEARCH")).numbers, "none")
        assertEquals(emptyList(), assertIs<Untagged.Search>(parse("* SEARCH ")).numbers, "none, with a space")
        assertEquals(listOf(2L), assertIs<Untagged.Search>(parse("* SEARCH 2 (MODSEQ 917)")).numbers, "an extension after them")
        assertIs<Untagged.Garbled>(parse("* SEARCH 2 x"), "not a number")
    }

    @Test
    fun countAnswers() {
        val answer = assertIs<Untagged.ExtendedSearch>(parse("* ESEARCH (TAG \"a5\") UID COUNT 28"))
        assertEquals("a5" to 28L, answer.tag to answer.count, "tag and count")
        val more = assertIs<Untagged.ExtendedSearch>(parse("* ESEARCH (TAG a5) UID MIN 7 COUNT 28 MAX 90"))
        assertEquals("a5" to 28L, more.tag to more.count, "other results beside it, and a bare tag")
        val noTag = assertIs<Untagged.ExtendedSearch>(parse("* ESEARCH COUNT 0"))
        assertEquals(null to 0L, noTag.tag to noTag.count, "no tag")
        assertNull(assertIs<Untagged.ExtendedSearch>(parse("* ESEARCH (TAG \"a5\") UID")).count, "no count")
    }

    @Test
    fun capabilities() {
        assertEquals(setOf("IMAP4REV1", "MOVE", "AUTH=PLAIN"), assertIs<Untagged.Capabilities>(parse("* CAPABILITY IMAP4rev1 move  AUTH=PLAIN ")).names, "upper case")
    }
}
