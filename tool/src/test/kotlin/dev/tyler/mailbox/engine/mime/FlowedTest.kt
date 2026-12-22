package dev.tyler.mailbox.engine.mime

import kotlin.test.Test
import kotlin.test.assertEquals

class FlowedTest {

    @Test
    fun aParagraphIsJoined() {
        assertEquals("one two three\nfour", unflow("one \ntwo \nthree\nfour", delSp = false), "until a line without a space")
        assertEquals("one\n\ntwo", unflow("one\n\ntwo", delSp = false), "blank lines stay")
        assertEquals("onetwo", unflow("one \ntwo", delSp = true), "DelSp takes the space away")
        assertEquals("one ", unflow("one ", delSp = false), "nothing to join with")
    }

    /** From RFC 3676, section 4.5: quote marks in front, and a line that starts with one because it was stuffed. */
    @Test
    fun quotesKeepTheirDepth() {
        val text = ">> On the \n>> hill \n> we met\n>\n> and so \nit goes"
        assertEquals(">> On the hill \n> we met\n>\n> and so \nit goes", unflow(text, delSp = false), "joined only at one depth")
        assertEquals("> a b", unflow("> a \n>b", delSp = false), "the space after the mark is optional")
        assertEquals("> not a quote? > no", unflow(" > not a quote? \n > no", delSp = false), "stuffed lines")
    }

    @Test
    fun theSignatureLineIsNotFlowed() {
        assertEquals("bye\n-- \nAda", unflow("bye\n-- \nAda", delSp = false), "it ends in a space and means it")
        assertEquals("so \n-- \nAda", unflow("so \n-- \nAda", delSp = false), "nor is it joined to the text before")
        assertEquals("> -- \n> Ada", unflow("> -- \n> Ada", delSp = true), "in a quote")
    }
}
