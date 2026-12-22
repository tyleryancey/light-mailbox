package dev.tyler.mailbox.engine.mime

import dev.tyler.mailbox.engine.imap.Data
import dev.tyler.mailbox.engine.imap.Untagged
import dev.tyler.mailbox.engine.imap.untagged
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AttachedTest {

    private fun files(structure: String): List<Attached> {
        val row = assertIs<Untagged.Fetch>(Data("* 1 FETCH (BODYSTRUCTURE $structure)", emptyList()).untagged()).row
        return planBody(assertNotNull(row.structure, structure)).files
    }

    private val text = "(\"TEXT\" \"PLAIN\" NIL NIL NIL \"7BIT\" 900 9)"
    private fun file(type: String, size: Int = 90_000, type2: String = "NIL", name: String = "NIL", encoding: String = "BASE64", id: String = "NIL") =
        "(${type.split('/').joinToString(" ") { "\"$it\"" }} $type2 $id NIL \"$encoding\" $size NIL $name NIL)"
    private fun attached(parameters: String) = "(\"ATTACHMENT\" ($parameters))"
    private fun named(parameters: String): String = files("($text${file("APPLICATION/PDF", name = attached(parameters))} \"MIXED\")").single().name

    @Test
    fun whatIsKnownOfAFile() {
        val found = files("($text${file("IMAGE/JPEG", 1_368_420, name = attached("\"FILENAME\" \"boat.jpg\""))}(\"TEXT\" \"CSV\" (\"CHARSET\" \"utf-8\" \"NAME\" \"a.csv\") NIL NIL \"QUOTED-PRINTABLE\" 500 9 NIL (\"ATTACHMENT\" NIL)) \"MIXED\")")
        assertEquals(listOf("2", "boat.jpg", "image/jpeg", "base64"), found[0].run { listOf(section, name, type, encoding) }, "a photo")
        assertEquals(1_000_000, found[0].bytes, "its size once decoded: 57 bytes to a line of 78")
        assertEquals(listOf("3", "a.csv", "text/csv", "utf-8", 500L), found[1].run { listOf(section, name, type, charset, bytes) }, "a table")
    }

    @Test
    fun namesInEveryForm() {
        assertEquals("a b.pdf", named("\"FILENAME\" \"a b.pdf\""), "plain")
        assertEquals("Caf\u00e9.pdf", named("\"FILENAME\" \"=?utf-8?Q?Caf=C3=A9.pdf?=\""), "an encoded word, which is not allowed and common")
        assertEquals("\u20ac rates.pdf", named("\"FILENAME*\" \"UTF-8''%E2%82%AC%20rates.pdf\""), "RFC 2231")
        assertEquals("\u20ac.pdf", named("\"FILENAME\" \"E.pdf\" \"FILENAME*\" \"UTF-8''%E2%82%AC.pdf\""), "which is preferred")
        assertEquals("a long name.pdf", named("\"FILENAME*0\" \"a long \" \"FILENAME*1\" \"name.pdf\""), "in pieces")
        assertEquals("\u20ac 100%.pdf", named("\"FILENAME*1\" \" 100%.pdf\" \"FILENAME*0*\" \"UTF-8''%E2%82%AC\""), "in pieces of both kinds, in any order")
        assertEquals("caf\u00e9", named("\"FILENAME*\" \"iso-8859-1'en'caf%E9\""), "another character set")
        assertEquals("\u043f", named("\"FILENAME*\" \"koi8-r''%D0\""), "and one that cannot be guessed")
        assertEquals("100%zz", named("\"FILENAME*\" \"''100%zz\""), "a sign that starts no number")
        assertEquals("exe.jpg", named("\"FILENAME*\" \"UTF-8''%E2%80%AEexe%0D%0A.jpg\"").replace(" ", ""), "nothing that turns text around, and one line")
        assertEquals("", named("\"FILENAME*5\" \"lost\""), "a piece of nothing is still a file")
        val long = named("\"FILENAME\" \"${"x".repeat(300)}.pdf\"")
        assertEquals(100 to true, long.length to long.endsWith(".pdf"), "a very long one keeps its end")
    }

    @Test
    fun whichPartsAreFiles() {
        fun sections(structure: String) = files(structure).joinToString(" ") { it.section + if (it.inPage) "p" else "" }
        val page = "(\"TEXT\" \"HTML\" NIL NIL NIL \"7BIT\" 9000 90)"
        assertEquals("2p 4", sections("($page${file("IMAGE/PNG", 60_000, id = "\"<a>\"")}${file("IMAGE/PNG", 4_000, id = "\"<b>\"")}${file("IMAGE/PNG", name = attached("\"FILENAME\" \"c.png\""))} \"RELATED\")"), "a picture of the page, unless it is only a logo")
        assertEquals("2 3", sections("($text${file("IMAGE/JPEG", type2 = "(\"NAME\" \"a.jpg\")")}(\"MESSAGE\" \"RFC822\" NIL NIL NIL \"7BIT\" 5 (NIL NIL NIL NIL NIL NIL NIL NIL NIL NIL) $text 3 NIL ${attached("\"FILENAME\" \"old.eml\"")} NIL) \"MIXED\")"), "a photo from a phone, and a message sent on")
        assertEquals("", sections(text), "none")
    }

    /** The list is the only way to a file, so one that says little about itself is on it too. */
    @Test
    fun nothingIsLeftOut() {
        fun rows(structure: String) = files(structure).map { "${it.section} ${it.name} ${it.type}".replace("  ", " ") }
        val notes = file("TEXT/PLAIN", name = attached("\"FILENAME\" \"notes.txt\"")).replace("\"BASE64\" 90000", "\"BASE64\" 90000 9")
        val double = "(${file("APPLICATION/APPLEFILE", name = attached("\"FILENAME\" \"notes.txt\""))}$notes \"APPLEDOUBLE\""
        assertEquals(listOf("2 a.pdf application/pdf"), rows("($text${file("APPLICATION/PDF", name = attached("\"FILENAME\" \"a.pdf\""))} \"MIXED\" (\"NAME\" \"letter\"))"), "a group with a name is no file")
        assertEquals(listOf("2.2 notes.txt text/plain"), rows("($text$double NIL (\"ATTACHMENT\" NIL)) \"MIXED\")"), "a file from a Mac comes in two halves, and one is of no use")
        assertEquals(listOf("2.2 notes.txt text/plain"), rows("($text$double) \"MIXED\")"), "with or without a word about it")
        assertEquals(listOf("2 image/jpeg", "3 application/pdf"), rows("($text${file("IMAGE/JPEG")}${file("APPLICATION/PDF", name = "(\"INLINE\" NIL)")} \"MIXED\")"), "without a name")
        assertEquals(listOf("1 image/jpeg"), rows(file("IMAGE/JPEG")), "all there is")
        assertEquals(listOf("2 message/rfc822"), rows("($text(\"MESSAGE\" \"RFC822\" NIL NIL NIL \"7BIT\" 5 (NIL NIL NIL NIL NIL NIL NIL NIL NIL NIL) $text 3 NIL (\"INLINE\" NIL) NIL) \"MIXED\")"), "a message sent on")
        assertEquals(emptyList(), rows("($text${file("APPLICATION/PKCS7-SIGNATURE")} \"SIGNED\")"), "a signature that says nothing is for programs")
        assertEquals(listOf("2 multipart/mixed"), rows("($text($text \"MIXED\" NIL (\"ATTACHMENT\" NIL)) \"MIXED\")"), "a group that was attached, and has nothing to list, is listed itself")
        val sly = files("($text(\"IMAGE\" \"JPEG\" (\"CHARSET\" \"${"x".repeat(9_000)}\") NIL NIL \"${"y".repeat(9_000)}\" 9 NIL NIL NIL) \"MIXED\")").single()
        assertTrue(sly.charset!!.length <= 100 && sly.encoding.length <= 100, "and nobody fills the phone with it")
    }

    @Test
    fun whatKindOfFileItIs() {
        fun kind(type: String, name: String = "") = Attached("1", name, type, "base64", 9).kind
        assertEquals(listOf(FileKind.PICTURE, FileKind.SOUND, FileKind.VIDEO, FileKind.PDF), listOf("image/heic", "audio/mp4", "video/quicktime", "application/pdf").map { kind(it) }, "by type")
        assertEquals(listOf(FileKind.TEXT, FileKind.TEXT, FileKind.TEXT), listOf("text/plain", "text/csv", "text/calendar").map { kind(it) }, "text")
        assertEquals(listOf(FileKind.PICTURE, FileKind.SOUND, FileKind.TEXT, FileKind.PDF, FileKind.OTHER), listOf("a.JPG", "a.m4a", "a.ics", "a.pdf", "a.docx").map { kind("application/octet-stream", it) }, "by name, when the type says nothing")
        assertEquals(listOf(FileKind.PICTURE, FileKind.OTHER, FileKind.OTHER), listOf(kind("image/svg+xml", "a.svg"), kind("text/html", "a.html"), kind("application/zip", "a.jpg")), "whatever it is called")
    }

    /** Each of these was tried on the phone. */
    @Test
    fun whatOpensHere() {
        fun opens(type: String, name: String = "", encoding: String = "base64") = Attached("1", name, type, encoding, 9).opens
        val shown = listOf("image/heic", "image/jpeg", "image/png", "image/gif", "image/webp", "audio/x-m4a", "audio/mpeg", "audio/amr", "audio/ogg", "text/csv")
        assertEquals(shown, shown.filter { opens(it) }, "these do")
        assertEquals(emptyList(), listOf("image/svg+xml", "image/tiff", "audio/aiff", "audio/x-caf", "audio/midi", "video/mp4", "application/pdf", "text/html", "message/rfc822").filter { opens(it) }, "these do not")
        assertEquals(listOf(true, false, false), listOf("a.HEIC", "a.caf", "a.mov").map { opens("application/octet-stream", it) }, "by name, when the type says nothing")
        assertEquals(false, opens("image/jpeg", encoding = "x-uuencode"), "nor what cannot be decoded")
    }

    /** One kind has many names, and mail programs use them all. */
    @Test
    fun everyNameOfAKindThatOpens() {
        fun opens(type: String) = Attached("1", "", type, "base64", 9).opens
        val pictures = "jpeg jpg pjpeg png x-png gif webp heic heif bmp x-ms-bmp".split(' ').map { "image/$it" }
        val sounds = "mp4 x-m4a m4a mpeg mp3 wav x-wav wave vnd.wave ogg opus flac x-flac 3gpp aac x-aac aacp amr".split(' ').map { "audio/$it" }
        val texts = listOf("text/plain", "text/csv", "text/calendar", "application/ics")
        assertEquals(emptyList(), (pictures + sounds + texts).filterNot { opens(it) }, "none is forgotten")
        val endings = "jpg jpeg png gif webp heic heif bmp m4a mp3 aac wav ogg opus flac amr 3gp txt csv ics".split(' ')
        assertEquals(emptyList(), endings.filterNot { Attached("1", "a.$it", "application/octet-stream", "base64", 9).opens }, "nor by ending")
    }
}
