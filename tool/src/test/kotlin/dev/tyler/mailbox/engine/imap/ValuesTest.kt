package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.MailFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class ValuesTest {

    private fun read(text: String, vararg literals: String): List<Value> =
        readValues(Data(text, literals.map { it.toByteArray(Charsets.ISO_8859_1) }), from = 0)

    private fun show(value: Value): String = when (value) {
        Value.Nil -> "NIL"
        is Value.Word -> value.text
        is Value.Text -> "'" + value.latin1() + "'"
        is Value.Group -> value.items.joinToString(" ", "(", ")") { show(it) }
    }

    private fun shown(text: String, vararg literals: String): String = read(text, *literals).joinToString(" ") { show(it) }

    @Test
    fun atomsStringsNilAndLists() {
        assertEquals("12 FETCH (UID 345 FLAGS (\\Seen \$Work) X NIL)", shown("12 FETCH (UID 345 FLAGS (\\Seen \$Work) X NIL)"), "round trip")
        assertEquals("'Lunch \"today\"? \\'", shown("\"Lunch \\\"today\\\"? \\\\\""), "escapes are undone")
        assertEquals("NIL 'NIL' NILS", shown("nil \"NIL\" NILS"), "only the bare word is NIL")
        assertEquals("('a' 'b') ()", shown("(\"a\"\"b\")()"), "nothing between values, as body structures come")
    }

    @Test
    fun literalsTakeTheirPlace() {
        val subject = "Re: (parens) \r\n"
        assertEquals("(NIL '$subject' NIL) UID 9", shown("(NIL {${subject.length}} NIL) UID 9", subject), "a parenthesis inside a literal is data")
        assertEquals("''", shown("{0}", ""), "an empty literal")
    }

    @Test
    fun sectionNamesAreOneToken() {
        assertEquals("BODY[TEXT]<0> 'hello' UID 9", shown("BODY[TEXT]<0> {5} UID 9", "hello"), "brackets and origin")
        assertEquals("BODY[HEADER.FIELDS (DATE FROM)] 'x'", shown("BODY[HEADER.FIELDS (DATE FROM)] \"x\""), "a list inside the brackets")
        assertEquals("(odd[flag \\Seen)", shown("(odd[flag \\Seen)"), "a bracket elsewhere is only a character")
    }

    @Test
    fun spacesAreForgiven() {
        assertEquals("(UID 1 FLAGS ()) X", shown("  ( UID  1 FLAGS ( ) )  X  "), "doubled, leading and trailing")
    }

    @Test
    fun brokenInputIsUnreadable() {
        for (bad in listOf("(UID 1", "UID 1)", "\"abc", "\"abc\\", "BODY[1", "{4}", "{x}", "(\"a\" {3)")) {
            assertFailsWith<MailFailure.Unreadable>(bad) { read(bad) }
        }
        assertFailsWith<MailFailure.Unreadable>("marker and data disagree") { read("{4}", "abc") }
    }

    @Test
    fun nestingStopsAtTheCap() {
        fun nested(depth: Int) = "(".repeat(depth) + ")".repeat(depth)
        read(nested(Limits.NESTING))
        assertFailsWith<MailFailure.Unreadable>("one deeper") { read(nested(Limits.NESTING + 1)) }
        assertFailsWith<MailFailure.Unreadable>("far deeper") { read(nested(30_000)) }
        read("()".repeat(1000))
    }

    @Test
    fun numbersAreUnsignedThirtyTwoBit() {
        fun number(text: String) = read(text).single().asNumber()
        assertEquals(4294967295, number("4294967295"), "the largest UID")
        assertEquals(0, number("0"), "zero")
        for (bad in listOf("4294967296", "-1", "1x", "99999999999999999999999", "\"5\"", "NIL")) assertNull(number(bad), bad)
        assertIs<Value.Word>(read("7").single(), "numbers are words until asked")
    }
}
