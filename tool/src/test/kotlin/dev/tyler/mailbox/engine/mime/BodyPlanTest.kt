package dev.tyler.mailbox.engine.mime

import dev.tyler.mailbox.engine.imap.Data
import dev.tyler.mailbox.engine.imap.Part
import dev.tyler.mailbox.engine.imap.Untagged
import dev.tyler.mailbox.engine.imap.untagged
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BodyPlanTest {

    private fun plan(structure: String): BodyPlan {
        val row = assertIs<Untagged.Fetch>(Data("* 1 FETCH (BODYSTRUCTURE $structure)", emptyList()).untagged()).row
        return planBody(assertNotNull<Part>(row.structure, structure))
    }

    private fun text(subtype: String, size: Int, encoding: String = "7BIT", tail: String = "", parameters: String = "(\"CHARSET\" \"utf-8\")") =
        "(\"TEXT\" \"$subtype\" $parameters NIL NIL \"$encoding\" $size 9$tail)"

    private val pdf = "(\"APPLICATION\" \"PDF\" (\"NAME\" \"a.pdf\") NIL NIL \"BASE64\" 90000 NIL (\"ATTACHMENT\" (\"FILENAME\" \"a.pdf\")) NIL)"
    private val attached = " NIL (\"ATTACHMENT\" (\"FILENAME\" \"a.txt\")) NIL"

    private fun chosen(structure: String): String = plan(structure).let { "${it.choice?.section} ${if (it.choice?.isHtml == true) "html" else "plain"} +${it.attachments}" }

    @Test
    fun alternativesPreferPlain() {
        assertEquals("1 plain +0", chosen("(${text("PLAIN", 900)}${text("HTML", 30_000)} \"ALTERNATIVE\")"), "plain first")
        assertEquals("2 plain +0", chosen("(${text("HTML", 30_000)}${text("PLAIN", 900)} \"ALTERNATIVE\")"), "in either order")
        assertEquals("1 html +0", chosen("(${text("HTML", 30_000)} \"ALTERNATIVE\")"), "no plain")
    }

    @Test
    fun aStubOfAPlainPartGivesWayToHtml() {
        assertEquals("2 html +0", chosen("(${text("PLAIN", 40)}${text("HTML", 30_000)} \"ALTERNATIVE\")"), "40 bytes beside 30 KB")
        assertEquals("2 html +0", chosen("(${text("PLAIN", 0)}${text("HTML", 5)} \"ALTERNATIVE\")"), "empty")
        assertEquals("1 plain +0", chosen("(${text("PLAIN", 40)}${text("HTML", 400)} \"ALTERNATIVE\")"), "short beside short")
        assertEquals("1 plain +0", chosen("(${text("PLAIN", 200)}${text("HTML", 90_000)} \"ALTERNATIVE\")"), "200 bytes is a text")
        assertEquals("1 plain +0", chosen("(${text("PLAIN", 0)} \"ALTERNATIVE\")"), "empty and alone")
    }

    /** Whether the plain text is any good shows only once it is here. */
    @Test
    fun knowsTheHtmlBesideAPlainText() {
        fun other(structure: String) = plan(structure).instead?.section
        val both = "(${text("PLAIN", 900)}${text("HTML", 30_000)} \"ALTERNATIVE\")"
        assertEquals("2", other(both), "two of the same")
        assertEquals("1.2", other("($both$pdf \"MIXED\")"), "deeper")
        assertEquals("2.1", other("(${text("PLAIN", 900)}(${text("HTML", 30_000)}$pdf \"RELATED\") \"ALTERNATIVE\")"), "with its pictures")
        assertEquals("1.2", other("($both(\"TEXT\" \"CALENDAR\" NIL NIL NIL \"7BIT\" 5 1) \"ALTERNATIVE\")"), "in a choice within a choice")
        assertNull(other("(${text("PLAIN", 900)}${text("HTML", 30_000)} \"MIXED\")"), "one after the other are two texts")
        assertNull(other("(${text("PLAIN", 900)}(${text("HTML", 30_000)} \"ALTERNATIVE\") \"MIXED\")"), "also when the second stands in a choice of its own")
        assertNull(other("(${text("PLAIN", 40)}${text("HTML", 30_000)} \"ALTERNATIVE\")"), "HTML was chosen already")
        assertNull(other(text("PLAIN", 900)), "there is none")
    }

    @Test
    fun textInsideContainers() {
        val both = "(${text("PLAIN", 900)}${text("HTML", 30_000)} \"ALTERNATIVE\")"
        val image = "(\"IMAGE\" \"PNG\" NIL \"<a>\" NIL \"BASE64\" 5 NIL NIL NIL)"
        assertEquals("1.1 plain +1", chosen("($both$pdf \"MIXED\")"), "beside a PDF")
        assertEquals("2.1 plain +1", chosen("($pdf$both \"MIXED\")"), "after one")
        assertEquals("2.1 html +0", chosen("(${text("PLAIN", 40)}(${text("HTML", 30_000)}$image \"RELATED\") \"ALTERNATIVE\")"), "HTML with its images")
        assertEquals("1 plain +1", chosen("(${text("PLAIN", 900)}(\"APPLICATION\" \"PGP-SIGNATURE\" (\"NAME\" \"signature.asc\") NIL NIL \"7BIT\" 300) \"SIGNED\")"), "signed")
        assertEquals("1 plain +0", chosen("(${text("PLAIN", 900)}(\"MESSAGE\" \"DELIVERY-STATUS\" NIL NIL NIL \"7BIT\" 300) \"REPORT\")"), "a report")
        assertEquals("2 plain +0", chosen("(${text("PLAIN", 0)}${text("PLAIN", 50)} \"MIXED\")"), "an empty first part is passed over")
    }

    /** Mail that starts with a photo often has a first part of nothing but line ends. */
    @Test
    fun aPartOfNothingButLineEndsIsPassedOver() {
        fun plain(size: Int, lines: Int) = "(\"TEXT\" \"PLAIN\" NIL NIL NIL \"7BIT\" $size $lines)"
        val photo = "(\"IMAGE\" \"JPEG\" NIL NIL NIL \"BASE64\" 9000)"
        assertEquals("3 plain +0", chosen("(${plain(4, 2)}$photo${plain(700, 9)} \"MIXED\")"), "two empty lines")
        assertEquals("1 plain +0", chosen("(${plain(4, 1)}$photo${plain(700, 9)} \"MIXED\")"), "\"ok\" is a message")
        assertEquals("1 plain +0", chosen("(${plain(4, 2)}$photo \"MIXED\")"), "when it is all there is")
        assertEquals("2 html +0", chosen("(${plain(6, 3)}${text("HTML", 40)} \"ALTERNATIVE\")"), "beside HTML")
    }

    @Test
    fun messagesWithoutText() {
        val envelope = "(NIL NIL NIL NIL NIL NIL NIL NIL NIL NIL)"
        for (structure in listOf(
            "(\"IMAGE\" \"PNG\" NIL NIL NIL \"BASE64\" 5)",
            "(\"MESSAGE\" \"RFC822\" NIL NIL NIL \"7BIT\" 5 $envelope ${text("PLAIN", 900)} 3)",
            "((\"APPLICATION\" \"PGP-ENCRYPTED\" NIL NIL NIL \"7BIT\" 5)${text("PLAIN", 900)} \"ENCRYPTED\")",
            "(\"TEXT\" \"CALENDAR\" NIL NIL NIL \"7BIT\" 5 1)",
            text("PLAIN", 900, tail = attached),
            text("PLAIN", 900, encoding = "X-UUENCODE"),
        )) assertNull(plan(structure).choice, structure)
        assertEquals("2 html +0", chosen("(${text("PLAIN", 900, encoding = "X-UUENCODE")}${text("HTML", 900)} \"ALTERNATIVE\")"), "a part that cannot be decoded is not a text")
    }

    @Test
    fun attachmentsAreCountedAndNeverChosen() {
        assertEquals("2 plain +2", chosen("(${text("PLAIN", 900, tail = attached)}${text("PLAIN", 50)}$pdf \"MIXED\")"), "a text file is an attachment")
        val named = text("PLAIN", 900, parameters = "(\"NAME\" \"body.txt\")")
        assertEquals("1 plain +0", chosen("($named \"MIXED\")"), "the text shown is not also an attachment")
        val forwarded = "(\"MESSAGE\" \"RFC822\" (\"NAME\" \"old.eml\") NIL NIL \"7BIT\" 5 (NIL NIL NIL NIL NIL NIL NIL NIL NIL NIL) ($pdf$pdf \"MIXED\") 3)"
        assertEquals("1 plain +1", chosen("(${text("PLAIN", 900)}$forwarded \"MIXED\")"), "a forwarded message is one thing")
    }

    /** A page's own pictures come in the same "related" group as the page. A photo sent from a phone does not, though it too says "inline". */
    @Test
    fun picturesOfThePageAreNotAttachments() {
        fun picture(disposition: String) = "(\"IMAGE\" \"PNG\" (\"NAME\" \"logo.png\") \"<a@example.com>\" NIL \"BASE64\" 4000 NIL $disposition NIL NIL)"
        val inline = picture("(\"INLINE\" (\"FILENAME\" \"logo.png\"))")
        val page = text("HTML", 9000)
        assertEquals("1 html +0", chosen("($page$inline${picture("NIL")} \"RELATED\")"), "a logo and a banner")
        assertEquals("1.1.1 html +1", chosen("((($page \"ALTERNATIVE\")$inline \"RELATED\")$pdf \"MIXED\")"), "the PDF only")
        assertEquals("1 html +1", chosen("($page${picture("(\"ATTACHMENT\" NIL)")} \"RELATED\")"), "one that says it is attached")
        assertEquals("1 html +1", chosen("($page$pdf \"RELATED\")"), "a file that is no picture")
        assertEquals("1 plain +2", chosen("(${text("PLAIN", 900)}$inline$inline \"MIXED\")"), "two photos from a phone")
    }

    @Test
    fun whatTheDecoderNeedsToKnow() {
        val plain = assertNotNull(plan(text("PLAIN", 2222, "BASE64", parameters = "(\"CHARSET\" \"UTF-8\" \"DELSP\" \"yes\" \"FORMAT\" \"Flowed\")")).choice)
        assertEquals(listOf("UTF-8", "base64", "1"), listOf(plain.charset, plain.encoding, plain.section), "as declared")
        assertTrue(plain.flowed && plain.delSp, "flowed, any case")
        assertEquals(12 * 1024, plain.fetchBytes, "plain text")
        val html = assertNotNull(plan(text("HTML", 2222, parameters = "NIL")).choice)
        assertNull(html.charset, "no character set")
        assertFalse(html.flowed, "not flowed")
        assertEquals(96 * 1024, html.fetchBytes, "HTML")
    }
}
