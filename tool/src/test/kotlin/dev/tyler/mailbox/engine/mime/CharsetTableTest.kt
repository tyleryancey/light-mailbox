package dev.tyler.mailbox.engine.mime

import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CharsetTableTest {

    private fun hex(text: String) = text.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun aSloppyLabelIsStillALabel() {
        for (label in listOf("utf-8", "UTF-8", "\"utf-8\"", "'utf-8'", "utf-8 ", "utf-8;format=flowed", " utf8", "utf-8*en")) {
            assertEquals("Caf\u00e9", decodeText(hex("43 61 66 C3 A9"), label), "'$label'")
        }
    }

    @Test
    fun latinOneAndAsciiAreReadAsWindows() {
        for (label in listOf("iso-8859-1", "us-ascii", "ascii", "latin1", "windows-1252")) {
            assertEquals("\u201chi\u201d", decodeText(hex("93 68 69 94"), label), label)
            if ("ascii" !in label) assertEquals("\u00c3\u00a9", decodeText(hex("C3 A9"), label), "$label is taken at its word, with no guessing")
        }
    }

    @Test
    fun aMissingOrUnknownLabelIsUtf8OrElseWindows() {
        for (label in listOf(null, "", "x-unknown", "default", "../etc", "a b")) {
            assertEquals("\u00e9", decodeText(hex("C3 A9"), label), "'$label', valid UTF-8")
            assertEquals("\u201chi", decodeText(hex("93 68 69"), label), "'$label', not UTF-8")
        }
    }

    @Test
    fun aCutCharacterIsDroppedAndAWholeOneIsNot() {
        assertEquals("a", decodeText(hex("61 E2 82"), "utf-8", cut = true), "half a euro sign")
        assertEquals("a", decodeText(hex("61 E2 82"), null, cut = true), "with no label either")
        assertEquals("a\u3042", decodeText(hex("61 82 A0 82"), "shift_jis", cut = true), "half a kana")
        assertEquals("caf\u00e9", decodeText(hex("63 61 66 E9"), null, cut = false), "a last Latin letter only looks like half of something")
        assertEquals("a\ufffd", decodeText(hex("61 E2 82"), "utf-8", cut = false), "broken, and not by us")
    }

    @Test
    fun otherAlphabets() {
        assertEquals("\u4e2d\u6587", decodeText(hex("D6 D0 CE C4"), "gb2312"), "Chinese")
        assertEquals("\u4e2d\u6587", decodeText(hex("A4 A4 A4 E5"), "big5"), "Chinese, traditional")
        assertEquals("\u65e5\u672c", decodeText(hex("1B 24 42 46 7C 4B 5C 1B 28 42"), "iso-2022-jp"), "Japanese")
        assertEquals("\u65e5\u672c", decodeText(hex("C6 FC CB DC"), "euc-jp"), "Japanese on Unix")
        assertEquals("\ud55c\uae00", decodeText(hex("C7 D1 B1 DB"), "ks_c_5601-1987"), "Korean")
        assertEquals("\u041f\u0440", decodeText(hex("F0 D2"), "koi8-r"), "Russian")
        assertEquals("\u20ac", decodeText(hex("A4"), "iso-8859-15"), "euro")
        assertEquals("\u0142", decodeText(hex("B3"), "iso-8859-2"), "Polish")
    }

    @Test
    fun everyDecoderNamedInTheTableExistsHere() {
        for (name in CHARSET_NAMES.values.toSet()) assertTrue(Charset.isSupported(name), name)
        for (label in CHARSET_NAMES.keys) assertEquals(label.trim().lowercase(), label, "labels are kept clean")
    }

    @Test
    fun aByteOrderMarkIsNotText() {
        assertEquals("a", decodeText(hex("EF BB BF 61"), "utf-8"), "UTF-8")
        assertEquals("a", decodeText(hex("FF FE 61 00"), "utf-16"), "UTF-16")
    }

    /** Some servers say so of any part that names no character set. */
    @Test
    fun asciiThatIsNot() {
        assertEquals("caf\u00e9", decodeText("caf\u00e9".toByteArray(), "US-ASCII"), "UTF-8, which it proves itself")
        assertEquals("caf\u00e9", decodeText("caf\u00e9".toByteArray(Charsets.ISO_8859_1), "us-ascii"), "or else what old programs write")
        assertEquals("caf\u00c3\u00a9", decodeText("caf\u00e9".toByteArray(), "iso-8859-1"), "any other label is believed")
    }
}
