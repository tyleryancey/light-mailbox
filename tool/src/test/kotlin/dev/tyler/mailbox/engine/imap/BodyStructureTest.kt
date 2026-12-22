package dev.tyler.mailbox.engine.imap

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class BodyStructureTest {

    private fun structure(body: String): Part? =
        assertIs<Untagged.Fetch>(Wire(ByteArrayInputStream("* 1 FETCH (BODYSTRUCTURE $body)\r\n".toByteArray(Charsets.ISO_8859_1)), ByteArrayOutputStream()).read().untagged()).row.structure

    private fun parts(part: Part?): List<Part> = when (part) {
        null -> emptyList()
        is Part.Multi -> listOf(part) + part.children.flatMap(::parts)
        is Part.Message -> listOf(part) + parts(part.body)
        is Part.Leaf, is Part.Unknown -> listOf(part)
    }

    private fun sections(body: String): List<String> = parts(structure(body)).map { "${it.section} ${it.type}/${it.subtype}" }

    private fun leaf(type: String, subtype: String) =
        if (type == "TEXT") "(\"$type\" \"$subtype\" NIL NIL NIL \"7BIT\" 10 1)" else "(\"$type\" \"$subtype\" NIL NIL NIL \"BASE64\" 10)"

    private val envelope = "(NIL NIL NIL NIL NIL NIL NIL NIL NIL NIL)"

    /** The example of RFC 3501, section 6.4.5. */
    @Test
    fun theStandardsOwnExampleIsNumberedAsItSays() {
        val inner = "(${leaf("TEXT", "PLAIN")}${leaf("APPLICATION", "OCTET-STREAM")} \"MIXED\")"
        val deep = "(${leaf("TEXT", "PLAIN")}(${leaf("TEXT", "PLAIN")}${leaf("TEXT", "RICHTEXT")} \"ALTERNATIVE\") \"MIXED\")"
        fun message(body: String) = "(\"MESSAGE\" \"RFC822\" NIL NIL NIL \"7BIT\" 10 $envelope $body 3)"
        val whole = "(${leaf("TEXT", "PLAIN")}${leaf("APPLICATION", "OCTET-STREAM")}${message(inner)}(${leaf("IMAGE", "GIF")}${message(deep)} \"MIXED\") \"MIXED\")"
        assertEquals(
            listOf(
                " multipart/mixed", "1 text/plain", "2 application/octet-stream",
                "3 message/rfc822", "3 multipart/mixed", "3.1 text/plain", "3.2 application/octet-stream",
                "4 multipart/mixed", "4.1 image/gif",
                "4.2 message/rfc822", "4.2 multipart/mixed", "4.2.1 text/plain",
                "4.2.2 multipart/alternative", "4.2.2.1 text/plain", "4.2.2.2 text/richtext",
            ),
            sections(whole),
            "section numbers",
        )
    }

    @Test
    fun aSinglePartIsOneAndSoIsTheOneInsideAMessage() {
        assertEquals(listOf("1 text/plain"), sections(leaf("TEXT", "PLAIN")), "a message with one part")
        assertEquals(
            listOf("1 message/rfc822", "1.1 text/plain"),
            sections("(\"message\" \"rfc822\" NIL NIL NIL \"7bit\" 10 $envelope ${leaf("TEXT", "PLAIN")} 3)"),
            "a forwarded message on its own",
        )
    }

    @Test
    fun everythingTheToolReadsFromAPart() {
        val part = assertIs<Part.Leaf>(
            structure("(\"TEXT\" \"PLAIN\" (\"CHARSET\" \"UTF-8\" \"FORMAT\" \"flowed\") \"<id>\" \"a note\" \"QUOTED-PRINTABLE\" 777 33 NIL (\"INLINE\" (\"FILENAME\" \"a.txt\")) NIL)"),
        )
        assertEquals(mapOf("charset" to "UTF-8", "format" to "flowed"), part.parameters, "parameters by lower-case name")
        assertEquals("quoted-printable", part.encoding, "encoding")
        assertEquals(777, part.size, "size")
        assertEquals("inline", part.disposition, "disposition")
        assertEquals(true, part.hasFileName, "file name")
    }

    /** Gmail ends a part with three extension fields and iCloud with four; either may leave some out. */
    @Test
    fun extensionFieldsInAnyNumber() {
        for (tail in listOf("", " NIL", " NIL (\"attachment\" NIL)", " NIL (\"attachment\" NIL) NIL", " NIL (\"attachment\" NIL) NIL NIL", " NIL (\"attachment\" NIL) (\"en\" \"de\") NIL \"x\" (1 (2))")) {
            val wanted = if (tail.contains("attachment")) "attachment" else null
            assertEquals(wanted, structure("(\"IMAGE\" \"PNG\" NIL NIL NIL \"BASE64\" 5$tail)")?.disposition, "image, '$tail'")
            assertEquals(wanted, structure("(\"text\" \"plain\" NIL NIL NIL \"7BIT\" 5 1$tail)")?.disposition, "text, '$tail'")
            assertEquals(wanted, structure("(\"message\" \"rfc822\" NIL NIL NIL \"7BIT\" 5 $envelope ${leaf("TEXT", "PLAIN")} 1$tail)")?.disposition, "message, '$tail'")
        }
        val multi = structure("(${leaf("TEXT", "PLAIN")} \"MIXED\" (\"BOUNDARY\" \"x\") (\"attachment\" (\"filename\" \"a\")) NIL)")
        assertEquals("attachment", multi?.disposition, "multipart")
        assertEquals(1, assertIs<Part.Multi>(multi).children.size, "extension lists are not children")
    }

    @Test
    fun fileNamesInEveryForm() {
        fun named(parameters: String, disposition: String) = structure("(\"IMAGE\" \"PNG\" $parameters NIL NIL \"BASE64\" 5 NIL $disposition NIL)")?.hasFileName
        assertEquals(true, named("(\"NAME\" \"a.png\")", "NIL"), "name")
        assertEquals(true, named("(\"NAME*0*\" \"utf-8''a\")", "NIL"), "split and encoded name")
        assertEquals(true, named("NIL", "(\"INLINE\" (\"FILENAME*\" \"utf-8''a\"))"), "encoded file name")
        assertEquals(false, named("(\"X-NAME\" \"a\")", "(\"INLINE\" (\"SIZE\" \"5\"))"), "neither")
    }

    @Test
    fun missingAndOddFieldsAreForgiven() {
        val part = assertIs<Part.Leaf>(structure("(\"TEXT\" \"PLAIN\" NIL NIL NIL NIL NIL)"), "no encoding, size or line count")
        assertEquals("7bit", part.encoding, "the default encoding")
        assertEquals(0, part.size, "no size")
        val noEnvelope = assertIs<Part.Message>(structure("(\"MESSAGE\" \"RFC822\" (\"NAME\" \"a.eml\") NIL NIL \"7BIT\" 5)"), "a message without its inside")
        assertNull(noEnvelope.body, "nothing inside")
        assertEquals(true, noEnvelope.hasFileName, "but a name")
        assertNull(structure("(\"MIXED\" (\"BOUNDARY\" \"x\") NIL NIL)"), "an empty multipart, as Gmail is known to send it")
        for (bad in listOf("NIL", "()", "(\"TEXT\")", "\"TEXT\"", "(${leaf("TEXT", "PLAIN")})")) assertNull(structure(bad), bad)
    }

    @Test
    fun partsStopAtTheCap() {
        fun flat(count: Int) = "(${leaf("IMAGE", "PNG").repeat(count)} \"MIXED\")"
        assertEquals(100, parts(assertNotNull(structure(flat(99)), "99 and their container")).size, "one hundred parts")
        assertNull(structure(flat(100)), "one hundred and one")
    }

    @Test
    fun onePartThatCannotBeReadDoesNotCostTheOthers() {
        val empty = "(\"MIXED\" (\"BOUNDARY\" \"x\") NIL NIL)"
        val root = assertIs<Part.Multi>(structure("(${leaf("TEXT", "PLAIN")}$empty(\"TEXT\" \"HTML\")${leaf("IMAGE", "PNG")} \"MIXED\")"), "the whole")
        assertEquals(listOf("1", "2", "3", "4"), root.children.map { it.section }, "numbers hold")
        assertEquals(listOf("text", "", "", "image"), root.children.map { it.type }, "what could be read")
        val message = "(\"MESSAGE\" \"RFC822\" NIL NIL NIL \"7BIT\" 5 $envelope $empty 3)"
        assertNull(assertIs<Part.Message>(structure(message), "a forwarded one").body, "with an unreadable inside")
    }
}
