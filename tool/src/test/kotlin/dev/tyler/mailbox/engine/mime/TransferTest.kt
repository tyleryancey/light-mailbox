package dev.tyler.mailbox.engine.mime

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransferTest {

    private fun bytes(text: String) = text.toByteArray(Charsets.ISO_8859_1)
    private fun qp(text: String) = String(decodeQuotedPrintable(bytes(text)), Charsets.ISO_8859_1)
    private fun b64(text: String) = String(decodeBase64(bytes(text)), Charsets.ISO_8859_1)

    @Test
    fun quotedPrintable() {
        assertEquals("caf\u00c3\u00a9 = 1", qp("caf=C3=a9 =3D 1"), "either case of hex")
        assertEquals("one line\r\nnext", qp("one =\r\nline\r\nnext"), "a soft line break")
        assertEquals("onetwothree", qp("one=\ntwo= \t\r\nthree"), "bare line feed, and spaces after the =")
        assertEquals("a\r\nb\nc", qp("a  \t\r\nb \nc"), "spaces a mail server left at a line's end")
        assertEquals("a b", qp("a b"), "other spaces stay")
        assertEquals("a \r\n", qp("a=20\r\n"), "an encoded space stays")
    }

    @Test
    fun quotedPrintableThatIsWrongStaysAsText() {
        assertEquals("1=2 =ZZ =4g.", qp("1=2 =ZZ =4g."), "not hex")
        assertEquals("a= b", qp("a= b"), "an equals sign and a space")
        assertEquals("x==y", qp("x==y"), "two")
    }

    @Test
    fun quotedPrintableCutInsideACharacter() {
        assertEquals("ab", qp("ab=C"), "half a byte is dropped")
        assertEquals("ab", qp("ab="), "and so is a lone sign")
        assertEquals("ab", qp("ab=\r"), "and half a soft break")
    }

    @Test
    fun base64() {
        assertEquals("Hello, world", b64("SGVsbG8s\r\nIHdvcmxk"), "line breaks")
        assertEquals("Hello", b64("SGVs*b G8=\r\n"), "stray characters and padding")
        assertEquals("Hello", b64("SGVsbG8"), "no padding")
        assertEquals("HiHo", b64("SGk=SG8="), "two pieces joined with padding between")
        assertEquals("Hel", b64("SGVsb"), "a lone last character is dropped")
        assertEquals("", b64(""), "nothing")
    }

    @Test
    fun whatIsCutIsAlwaysTheStartOfTheWhole() {
        val quoted = bytes("Caf=C3=A9 =\r\nau lait  \r\nx=ZZ= y=3D=\n=20 \t=\r\n end = ")
        val encoded = bytes("Q2Fmw6kg\r\nYXUgbGFpdA==\r\nIGFuZCBtb3Jl!!Lg=")
        for ((source, decode) in listOf(quoted to ::decodeQuotedPrintable, encoded to ::decodeBase64)) {
            val whole = decode(source)
            for (cut in 0..source.size) {
                val part = decode(source.copyOf(cut))
                assertTrue(part.size <= whole.size, "cut at $cut is no longer")
                assertContentEquals(whole.copyOf(part.size), part, "cut at $cut")
            }
        }
    }

    @Test
    fun theEncodingIsChosenByName() {
        for (same in listOf("7bit", "8bit", "binary")) assertContentEquals(bytes("=41"), decodeTransfer(same, bytes("=41")), same)
        assertContentEquals(bytes("A"), decodeTransfer("quoted-printable", bytes("=41")), "quoted-printable")
        assertContentEquals(bytes("A"), decodeTransfer("base64", bytes("QQ==")), "base64")
        assertNull(decodeTransfer("x-uuencode", bytes("A")), "an encoding nobody here can read")
    }

    /** What waits for its end is in memory, so nobody may make it wait for ever. */
    @Test
    fun littleIsHeldBack() {
        for (sign in listOf(" ", "=", "\r", "=A", "= \t")) {
            val decoder = assertNotNull(TransferDecoder.of("quoted-printable"), "a decoder")
            repeat(40) { decoder.next(sign.repeat(30_000).toByteArray()) }
            assertTrue(decoder.rest().size <= 4_096, "of ${sign.toByteArray().toList()}")
        }
    }

    /** A file comes in pieces, cut anywhere. */
    @Test
    fun piecesGiveTheSameAsTheWhole() {
        val bytes = ByteArray(500) { (it * 7).toByte() }
        val sources = listOf(
            "base64" to java.util.Base64.getMimeEncoder().encode(bytes),
            "quoted-printable" to "Caf=C3=A9 =\r\nau lait  \r\n=3D= \r\n end=\r\n.  ".repeat(9).toByteArray(),
            "8bit" to bytes,
        )
        for ((encoding, source) in sources) for (size in listOf(1, 2, 3, 7, 64, 10_000)) {
            val decoder = assertNotNull(TransferDecoder.of(encoding), encoding)
            val out = java.io.ByteArrayOutputStream()
            for (from in source.indices step size) out.write(decoder.next(source.copyOfRange(from, minOf(source.size, from + size))))
            out.write(decoder.rest())
            assertEquals(decodeTransfer(encoding, source)!!.toList(), out.toByteArray().toList(), "$encoding in pieces of $size")
        }
        assertNull(TransferDecoder.of("x-uuencode"), "one that nobody here can read")
    }
}
