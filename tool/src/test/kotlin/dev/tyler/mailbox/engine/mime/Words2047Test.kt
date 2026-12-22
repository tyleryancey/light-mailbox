package dev.tyler.mailbox.engine.mime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Words2047Test {

    private fun words(text: String) = decodeWords(text.toByteArray(Charsets.ISO_8859_1))

    /** The examples of RFC 2047, section 8, as they are to be shown. */
    @Test
    fun theStandardsOwnExamples() {
        assertEquals("a", words("=?ISO-8859-1?Q?a?="), "one word")
        assertEquals("a b", words("=?ISO-8859-1?Q?a?= b"), "a word and plain text")
        assertEquals("ab", words("=?ISO-8859-1?Q?a?= =?ISO-8859-1?Q?b?="), "the space between two words is not text")
        assertEquals("ab", words("=?ISO-8859-1?Q?a?=  \r\n   =?ISO-8859-1?Q?b?="), "however long")
        assertEquals("a b", words("=?ISO-8859-1?Q?a_b?="), "an underscore is a space")
        assertEquals("a b", words("=?ISO-8859-1?Q?a?= =?ISO-8859-2?Q?_b?="), "a space inside a word is text")
        assertEquals("If you can read this you understand the example.", words("=?ISO-8859-1?B?SWYgeW91IGNhbiByZWFkIHRoaXMgeW8=?= =?ISO-8859-2?B?dSB1bmRlcnN0YW5kIHRoZSBleGFtcGxlLg==?="), "base64")
        assertEquals("Keld J\u00f8rn Simonsen", words("=?ISO-8859-1?Q?Keld_J=F8rn_Simonsen?="), "a name")
    }

    @Test
    fun aCharacterSplitAcrossTwoWords() {
        assertEquals("Caf\u00e9", words("=?UTF-8?Q?Caf=C3?= =?UTF-8?Q?=A9?="), "quoted-printable")
        assertEquals("\u20ac5", words("=?utf-8?B?4oI=?= =?UTF-8?q?=AC5?="), "across encodings and cases")
        assertEquals("Hello World", words("=?utf-8?Q?Hello_?= =?utf-8?Q?World?="), "a space at a word's end")
    }

    @Test
    fun wordsWhereTheyShouldNotBe() {
        assertEquals("\"J\u00f8rn\" x", words("\"=?ISO-8859-1?Q?J=F8rn?=\" x"), "inside quotes")
        assertEquals("(Caf\u00e9)", words("(=?UTF-8?Q?Caf=C3=A9?=)"), "beside other characters")
        assertEquals("ab", words("=?UTF-8?Q?a?==?UTF-8?Q?b?="), "with nothing between them")
        assertEquals("a b?", words("=?UTF-8?Q?a b??="), "raw spaces and question marks inside")
        assertEquals("a", words("=?utf-8*en?Q?a?="), "with a language")
    }

    @Test
    fun rawBytesWithoutAWord() {
        assertEquals("Caf\u00e9", words("Caf\u00c3\u00a9"), "UTF-8")
        assertEquals("Caf\u00e9", words("Caf\u00e9"), "Windows, at the very end")
        assertEquals("\u00e9 \u00e9", words("\u00c3\u00a9 =?UTF-8?Q?=C3=A9?="), "beside a word")
    }

    @Test
    fun whatIsNotAWordStaysAsItIs() {
        for (text in listOf("=?UTF-8?X?abc?=", "=?UTF-8?Q?abc", "=??Q?abc?=", "2 =? 3 ?=", "=?UTF-8?Q", "")) assertEquals(text, words(text), text)
        assertEquals("=ZZ=", words("=?UTF-8?Q?=ZZ=?="), "bad hex inside a word")
        assertEquals("\u00e9", words("=?x-nobody?Q?=C3=A9?="), "an unknown character set is guessed")
    }

    @Test
    fun oneLineWhateverWasEncoded() {
        assertEquals("Pay now From: boss", words("=?UTF-8?Q?Pay_now=0D=0AFrom:_boss?="), "an encoded line break")
        assertEquals("a b c", words("a\r\n b\tc"), "folding")
        assertEquals("ab", words("=?UTF-8?Q?a=00=1Bb?=").replace(" ", ""), "control characters")
        assertEquals("invoice exe.pdf", words("=?UTF-8?Q?invoice_=E2=80=AEexe.pdf?="), "marks that turn text around")
    }

    @Test
    fun nothingInvisibleIsLeft() {
        for (mark in listOf("\u2066", "\u2069", "\u202a", "\u200e", "\u200f", "\u061c", "\u200b", "\u00ad", "\ufeff")) {
            assertEquals("ab", decodeWords("a${mark}b".toByteArray()), "U+%04X".format(mark[0].code))
        }
        assertEquals("a b", decodeWords("a\u3164\u2800b".toByteArray()), "letters that are only blanks")
        assertEquals("", decodeWords("\u200c \u200d".toByteArray()), "joiners with nothing to join")
        assertEquals("\u0645\u06cc\u200c\u0634", decodeWords("\u0645\u06cc\u200c\u0634".toByteArray()), "a joiner inside a word is spelling")
    }

    @Test
    fun hostileHeadersEndSoon() {
        words("warm up =?UTF-8?Q?a?=")
        for (bad in listOf("=?ab ", "=?a?X?z", "=?a?Q?z", "=?", "=?=", "=?a?Q??=", "=?a?Q?a?= ")) {
            val started = System.nanoTime()
            words(bad.repeat(256 * 1024 / bad.length) + "?=")
            val ms = (System.nanoTime() - started) / 1_000_000
            assertTrue(ms < 200, "256 KB of $bad took $ms ms")
        }
    }
}
