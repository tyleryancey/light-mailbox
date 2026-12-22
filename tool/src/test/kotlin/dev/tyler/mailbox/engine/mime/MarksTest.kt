package dev.tyler.mailbox.engine.mime

import kotlin.test.Test
import kotlin.test.assertEquals

class MarksTest {

    /** Headings as #word#, bold as *word*. */
    private fun shown(html: String): String = readMarks(htmlToText(html)).let { marked ->
        val out = StringBuilder(marked.text)
        marked.runs.asReversed().forEach { run -> val c = if (run.isHeading) '#' else '*'; out.insert(run.end, c).insert(run.start, c) }
        out.toString()
    }

    @Test
    fun headingsAndBoldAreMarked() {
        assertEquals("#Your order#\n\nIt has *shipped*.", shown("<h2>Your order</h2><p>It has <b>shipped</b>.</p>"), "by their tags")
        assertEquals("a *b* c *d* e", shown("a <strong> b </strong> c <span style='font-weight:700'>d</span> e"), "spaces stay outside, and a style counts")
        assertEquals("*a* b *c*", shown("<b>a <span style='font-weight:normal'>b</span> c</b>"), "a style can end it")
        assertEquals("#One two#", shown("<h1>One <b>two</b></h1>"), "bold in a heading is the heading")
        assertEquals("*Total* · $5", shown("<table><tr><th>Total</th><td>$5</td></tr></table>"), "the head of a table")
        assertEquals("*open*", shown("<b>open"), "never closed")
        assertEquals("plain", shown("<b></b><h1> </h1>plain"), "nothing in them")
    }

    @Test
    fun marksCannotBeSent() {
        assertEquals("a b", shown("a\u0001 b\u0003"), "in HTML")
        assertEquals("a b", shown("a&#1;&#3;b"), "as references")
    }

    @Test
    fun readsWhatWasCut() {
        val cut = htmlToText("<p>a <b>bold").dropLast(1)
        assertEquals(listOf(Marked.Run(2, 6, isHeading = false)), readMarks(cut).runs, "a run with no end goes to the end")
        assertEquals("a bold", readMarks(cut).text, "without the marks")
        assertEquals(emptyList(), readMarks("old text").runs, "a text without any")
    }
}
