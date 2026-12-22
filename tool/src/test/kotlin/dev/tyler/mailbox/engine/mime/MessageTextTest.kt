package dev.tyler.mailbox.engine.mime

import dev.tyler.mailbox.engine.Limits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MessageTextTest {

    private fun choice(isHtml: Boolean = false, charset: String? = "utf-8", encoding: String = "7bit", size: Long = 0, flowed: Boolean = false) =
        BodyChoice(section = "1", isHtml = isHtml, charset = charset, encoding = encoding, size = size, flowed = flowed, delSp = false)

    private fun of(text: String, choice: BodyChoice = choice()) = text.toByteArray().let { messageText(it, choice) }

    @Test
    fun everyStepInOrder() {
        assertEquals("Caf\u00e9 au lait", of("Caf=C3=A9 au=\r\n lait\r\n", choice(encoding = "quoted-printable")).text, "encoding, then characters")
        assertEquals("one two\nthree", of("one \r\ntwo\r\nthree", choice(flowed = true)).text, "flowed")
        assertEquals("one \ntwo", of("one \r\ntwo").text, "not flowed")
        assertEquals("a\u00e9", of("<p>a&eacute;</p>", choice(isHtml = true)).text, "HTML")
        assertEquals("<p>a</p>", of("<p>a</p>").text, "plain text is not HTML")
    }

    @Test
    fun oddCharactersInPlainText() {
        assertEquals("a\nb\nc", of("a\rb\r\nc\n\n").text, "every kind of line end")
        assertEquals("a\tb c", of("\u0000a\tb\u001b\u202e c\u0007").text, "control characters go, tabs stay")
    }

    @Test
    fun longLinesOfSignsAndLongAddressesInPlainText() {
        assertEquals("---\nHi\n---\n--\nb", of("${"*".repeat(40)}\nHi\n  ${"-".repeat(20)}  \n--\nb").text, "a rule fits the screen")
        assertEquals("Go (example.com)", of("Go (https://example.com/${"a".repeat(9_000)})").text, "and an address leaves room for the words")
        assertFalse(of("Go https://example.com/${"a".repeat(9_000)}").cut, "nothing was left out")
    }

    @Test
    fun keepsEightThousandCharacters() {
        val exact = of("x".repeat(Limits.TEXT_CHARS))
        assertEquals(Limits.TEXT_CHARS, exact.text.length, "exactly the limit")
        assertFalse(exact.cut, "nothing was left out")
        val over = of("x".repeat(Limits.TEXT_CHARS + 1))
        assertEquals(Limits.TEXT_CHARS, over.text.length, "one more")
        assertTrue(over.cut, "something was")
        val pair = of("x".repeat(Limits.TEXT_CHARS - 1) + "\ud83d\ude00")
        assertEquals("x".repeat(Limits.TEXT_CHARS - 1), pair.text, "no half of an emoji")
        assertTrue(pair.cut, "and it says so")
    }

    @Test
    fun knowsWhenTheFetchWasCut() {
        val full = ByteArray(Limits.PLAIN_FETCH_BYTES) { if (it % 100 == 99) 10 else ' '.code.toByte() }
        assertTrue(messageText(full, choice(size = 20_000)).cut, "as much as was asked for, of more")
        assertFalse(messageText(full, choice(size = full.size.toLong())).cut, "all there was")
        assertFalse(messageText(full.copyOf(500), choice(size = 20_000)).cut, "less than was asked for is all of it, whatever was declared")
    }

    @Test
    fun aFetchCutAnywhereNeverShowsABrokenCharacter() {
        val source = "Caf=C3=A9 =E2=82=AC5 =F0=9F=98=80 =\r\nend".toByteArray()
        val whole = messageText(source, choice(encoding = "quoted-printable")).text
        for (n in 0..source.size) {
            val padded = ByteArray(Limits.PLAIN_FETCH_BYTES - n) { 10 } + source.copyOf(n)
            val text = messageText(padded, choice(encoding = "quoted-printable", size = 99_999)).text
            assertTrue(whole.startsWith(text), "cut at $n: $text")
        }
    }

    @Test
    fun whatTheStructureSaidReachesEachStep() {
        val delSp = BodyChoice(section = "1", isHtml = false, charset = null, encoding = "7bit", size = 9, flowed = true, delSp = true)
        assertEquals("onetwo", of("one \r\ntwo", delSp).text, "DelSp")
        val html = "x".repeat(10).toByteArray() + ByteArray(Limits.HTML_FETCH_BYTES - 16) { ' '.code.toByte() } + "&eacut".toByteArray()
        assertEquals("xxxxxxxxxx", messageText(html, choice(isHtml = true, size = 999_999)).text, "that the HTML was cut")
    }

    @Test
    fun aTextFileStaysAsItIs() {
        fun shown(bytes: ByteArray, charset: String? = null, whole: Boolean = true) = fileText(bytes, charset, whole).let { it.text to it.cut }
        val address = "https://example.com/${"a".repeat(60)}"
        assertEquals("  a,b\n\n**************\n$address" to false, shown("  a,b\r\n\r\n**************\r\n$address\r\n".toByteArray()), "only its line ends change")
        assertEquals("a  b\u20ac" to false, shown("a\tb\u20ac\u0001\u202e".toByteArray()), "nothing that cannot be drawn, or turns the rest around")
        assertEquals("caf\u00e9" to false, shown("\uFEFFcaf\u00e9".toByteArray(Charsets.UTF_16LE)), "a table saved on a computer says itself what it is in")
        assertEquals("caf\u00e9" to false, shown("caf\u00e9".toByteArray(Charsets.ISO_8859_1), "iso-8859-1"), "as the message said")
        assertEquals(Limits.FILE_CHARS to true, shown("x".repeat(Limits.FILE_CHARS + 1).toByteArray()).let { it.first.length to it.second }, "a long one is cut")
        assertEquals("caf" to true, shown("caf\u00e9".toByteArray().copyOf(4), whole = false), "and never through a letter")
    }
}
