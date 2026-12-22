package dev.tyler.mailbox.engine.mime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HtmlToTextTest {

    /** What the marks for bold and headings do is in [MarksTest]. */
    private fun text(html: String, cut: Boolean = false) = readMarks(htmlToText(html, cut)).text

    @Test
    fun whatIsNeverText() {
        assertEquals("Hi", text("<html><head><meta charset=x><title>No</title><style>p{}</style></head><body>Hi</body></html>"), "a head")
        assertEquals("Hi", text("<STYLE type=a>${"a>b{c:d}".repeat(7_500)}</Style >Hi"), "60 KB of style first")
        assertEquals("a b", text("a <script>if (a<b) x('</p>')</script>b"), "a script")
        assertEquals("ab", text("a<!-- <p>no</p> -->b"), "a comment")
        assertEquals("a yes b", text("a <!--[if mso]><p>no</p><![endif]--><!--[if !mso]><!-->yes<!--<![endif]--> b"), "conditional comments")
        assertEquals("Hi", text("<!DOCTYPE html PUBLIC \"-//W3C//DTD\"><?xml version='1'?>Hi"), "declarations")
        assertEquals("Hi", text("<head><title/><body>Hi"), "a head and a title never closed")
        assertEquals("Hi\nyou", text("<head><meta name=x><div>Hi</div>you"), "a head that just stops")
    }

    @Test
    fun blocksBecomeLines() {
        assertEquals("a\nb\nc", text("<div>a</div><div>b</div>\n<div><div>c</div></div>"), "divisions")
        assertEquals("a\n\nb", text("<p>a</p>\n\n<p>b</p>"), "paragraphs")
        assertEquals("a\n\nb\n\nc", text("a<blockquote>b</blockquote>c"), "a quotation")
        assertEquals("a\nb\n\nc", text("a<br>b<br/><br />c"), "breaks")
        assertEquals("a\n\nb", text("<div>a</div><div><br></div><div>b</div>"), "a blank line as Gmail writes it")
        assertEquals("a\nb", text("<div>a<br></div><div>b</div>"), "a break that ends a block shows nothing")
        assertEquals("a\n\nb", text("<p>a</p><br><br><br><p>&nbsp;</p><p>b</p>"), "never two blank lines")
        assertEquals("Title\n\nbody", text("<h1>Title</h1>body"), "a heading")
        assertEquals("one\n\n- two\n- three", text("<p>one</p><ul><li>two</li><li><p>three</p></li><li> </li></ul>"), "a list, without its empty item")
        assertEquals("Total \u00b7 $5\nTax \u00b7 $1", text("<table><tr><td>Total</td><td>$5</td></tr><tr><td>Tax<td>$1</table>"), "a table")
        assertEquals("one\ntwo", text("<pre>one\ntwo</pre>"), "lines already laid out")
    }

    @Test
    fun whiteSpaceCollapses() {
        assertEquals("a b c", text("  a \r\n\t b&nbsp;&nbsp; <b> c</b>  "), "to one space")
        assertEquals("bold word", text("<b>bold</b> <i>word</i>"), "but is not lost between tags")
        assertEquals("boldword", text("<b>bold</b><i>word</i>"), "nor made up")
        assertEquals("Sale", text("Sale&#847;&zwnj;&nbsp;&#847;&zwnj;&nbsp;&#8203;&shy;"), "padding nobody can see")
        assertEquals("\u0645\u06cc\u200c\u0634\u0648\u062f", text("\u0645\u06cc\u200c\u0634\u0648\u062f"), "a joiner inside a word is spelling")
    }

    @Test
    fun characterReferences() {
        assertEquals("a \u2019 \u2019 &bogus; b", text("a&nbsp;&#8217; &#146; &bogus; b"), "the four in the design")
        assertEquals("<p> & \u00e9 \u00c9 '", text("&lt;p&gt; &amp; &eacute; &Eacute; &apos;"), "names, whose case counts")
        assertEquals("&lt;", text("&amp;lt;"), "decoded once")
        assertEquals("AT&T & R&D; &", text("AT&T & R&D; &"), "ampersands that are only that")
        assertEquals("' \u2014 \ud83d\ude00", text("&#39 &#x2014; &#X1F600;"), "decimal, hex, no semicolon")
        assertEquals("\ufffd\ufffd\ufffd", text("&#0;&#xD800;&#99999999999;"), "numbers that are no character")
        assertEquals(252, HTML_ENTITIES.size - 1, "HTML 4 has 252, and apos is one more")
        // From Python's html.entities: each value times its name's place in the alphabet.
        assertEquals(130779980L, HTML_ENTITIES.toSortedMap().values.withIndex().sumOf { (i, code) -> (i + 1L) * code }, "every one of them is right")
        assertEquals("\u00a9 2026 A& B C", text("&copy 2026 A&amp B&nbsp C"), "the old ones also without their semicolon")
        assertEquals("a&lt=3 &alpha b", text("a&lt=3 &alpha b"), "but not in the middle of an address, and not the newer ones")
        assertEquals(listOf(160, 255, 402, 8364, 9830, 34), listOf("nbsp", "yuml", "fnof", "euro", "diams", "quot").map { HTML_ENTITIES[it] }, "from each part of the table")
    }

    @Test
    fun linksKeepTheirWords() {
        assertEquals("See this page now", text("See <a href=\"https://example.com/?a=1&b=2\">this page</a><img src=x> now"), "a link")
        assertEquals("go", text("<a title=\"a > b\" href='x>y'>go</a>"), "a > inside quotes does not end a tag")
    }

    @Test
    fun picturesAreTheirDescription() {
        assertEquals("[Shop the sale]", text("<a href=x><img src=x alt=\"Shop  the\n sale\"></a>"), "a button that is a picture")
        assertEquals("[Tom & Ada's \"caf\u00e9\"] open", text("<img alt='Tom &amp; Ada&#39;s \"caf&eacute;\"'>open"), "references, and a space after it")
        assertEquals("[a > b]", text("<table><tr><td style=font-size:0><img ALT = \"a > b\" width=600></td></tr></table>"), "where the text size is 0, as many are")
        assertEquals("[Sale]", text("<img alt=Sale/>"), "without quotes")
        assertEquals("Hi \ud83d\ude00!", text("Hi <img alt=\"\ud83d\ude00\">!"), "Gmail sends an emoji as a picture")
        for (alt in listOf("", " ", "logo", "Image", "hero.PNG", "https://example.com/a", "-", "***")) assertEquals("Hi", text("Hi<img alt=\"$alt\">"), "says nothing: $alt")
        for (size in listOf("width=1", "height=\"1\"", "width='0'", "style=\"display:none\"")) assertEquals("Hi", text("Hi<img $size alt=\"Open me\">"), "not to be seen: $size")
        assertEquals("Hi", text("<div style=display:none><img alt=\"Open me\"></div>Hi"), "in something hidden")
        assertEquals("[Three]", text("<img data-alt=\"One\" title='alt=\"Two\"' alt=\"Three\">"), "only the attribute itself")
        assertEquals(203, text("<img alt=\"${"word ".repeat(100)}\">").length, "200 characters, a sign that there is more, and the brackets")
    }

    @Test
    fun shortCellsShareALine() {
        assertEquals("Blue mug \u00b7 2 \u00b7 $24.00\nTotal \u00b7 $24.00", text("<table><tr><td><p>Blue mug</p></td><td><p>2</p></td><td><p>$24.00</p></td></tr><tr><td></td><td><p>Total</p></td><td> </td><td><p>$24.00</p></td></tr></table>"), "a receipt, with a paragraph in each cell")
        assertEquals("Total \u00b7 $5", text("<table><tr><td><table><tr><td>Total</td></tr></table></td><td><table><tr><td>$5</td></tr></table></td></tr></table>"), "a table in each cell")
        val item = "A very long name of a thing that somebody bought, in blue, size medium"
        assertEquals("$item \u00b7 $5.00", text("<table><tr><td>$item</td><td>$5.00</td></tr></table>"), "a price stays with a long name")
        assertEquals("$item\n$item", text("<table><tr><td>$item<td>$item</table>"), "two long ones do not")
        assertEquals("Mugs\nNew in\n\nHats\nFrom $5", text("<table><tr><td>Mugs<br>New in</td><td><p>Hats<br>From $5</p></td></tr></table>"), "nor two columns of a page")
        assertEquals("Mugs\nNew in\n\nHats", text("<table><tr><td>Mugs<br>New in</td><td>Hats</td></tr></table>"), "a tall one before a short one")
        assertEquals("Mugs\nHats\n$5", text("<table><tr><td>Mugs</td><td>Hats<br>$5</td></tr></table>"), "or after it")
        assertEquals("$item\nIn stock at the shop on Pier Street", text("<table><tr><td>$item</td><td>In stock at the shop on Pier Street</td></tr></table>"), "a long one before words that are no price")
        assertEquals("a\nb", text("<table><tr><td>a</td></tr><tr><td>b</td></tr></table>"), "one cell to a row")
        assertEquals("Shop\n\nYour order\n\nMug \u00b7 $5", text("<table><tr><td>Shop</td></tr><tr><td><h1>Your order</h1></td></tr></table><table><tr><td>Mug</td><td>$5</td></tr></table>"), "a heading in a cell keeps its gap")
        assertEquals("Intro\n\nTotal \u00b7 $5\n\nBye", text("<p>Intro</p><table><tr><td>Total</td><td>$5</td></tr></table><p>Bye</p>"), "what is around it stays apart")
    }

    @Test
    fun longAddressesInAPageAreShortened() {
        assertEquals("Go to example.com now", text("Go to <a href=x>https://example.com/${"a".repeat(60)}</a> now"), "as in plain text")
    }

    @Test
    fun hiddenTextIsDropped() {
        for (style in listOf(
            "display:none", "DISPLAY : None !important; color:red", "font-size:0", "font-size:0.0px;line-height:0",
            "max-height:0px;overflow:hidden", "color:red;overflow:hidden;height:0", "font-size:.0em", "font-size:0.", "font-size:00%",
        )) assertEquals("Hi", text("<div style=\"$style\">peek <b>a</b><div>boo</div></div>Hi"), style)
        assertEquals("Hi", text("<span style='display:none'>no</span>Hi"), "single quotes")
        assertEquals("Hi", text("<p style=display:none>no<p>Hi"), "no quotes, and a paragraph closed by the next")
    }

    @Test
    fun whatOnlyLooksHiddenIsKept() {
        for (style in listOf("line-height:0", "display:block", "font-size:10px", "font-size:0.5em", "min-height:0;overflow:hidden", "height:0", "max-height:0"))
            assertEquals("yes\nHi", text("<div style=\"$style\">yes</div>Hi"), style)
        val wrapper = "<table><tr><td style=\"font-size:0px;padding:20px\"> gap <div style=\"font-size:13px\">Your <b>order</b></div> gap </td></tr></table>"
        assertEquals("Your order", text(wrapper), "a child that sets the size again shows")
        for (size in listOf("font:14px/20px Arial", "font: bold 1.2em Arial;font-size:12px", "font-size:1rem", "FONT:700 13pt x")) {
            assertEquals("Intro\n\nshipped", text("<p>Intro</p><table><tr><td style=\"font-size:0\"><div style=\"$size\">shipped</div></td></tr></table>"), size)
        }
        assertEquals("Hi", text("<div style=\"font:0/0 a\">gone</div>Hi"), "the short form can hide too")
        assertEquals("no\n\nHi", text("<div data-style=\"display:none\">no</div><p>Hi</p>"), "another attribute")
        assertEquals("all of it", text("<div style=\"display:none\">all of it</div>"), "hidden text is better than none")
    }

    @Test
    fun brokenMarkup() {
        assertEquals("a < b and c <3", text("a < b and c <3"), "signs that open no tag")
        assertEquals("Hi there", text("Hi</span></table> there</p>"), "ends without a start")
        assertEquals("go on", text("<a href=\"x>go</a> on"), "a quote never closed")
        val long = "<a href=\"${"x".repeat(9_000)}"
        assertTrue(text("$long> end").startsWith("<a href=\"xxx"), "a quote still open after 8 KB: the tag is text")
        assertTrue(text("$long> end").endsWith("> end"), "all of it")
        assertEquals("Dear Ada\n\nYour balance", text("<p>Dear Ada</p><img src=\"data:image/png;base64,${"A".repeat(20_000)}\"><p>Your balance</p>"), "a picture written into its tag is not text")
        assertEquals("Hi", text("Hi<img src=\"data:${"A".repeat(20_000)}", cut = true), "nor is one the fetch cut off")
        assertEquals("in\nout", text("<div>".repeat(5_000) + "in" + "</div>".repeat(5_000) + "out"), "nesting without end")
        val deep = "<div style=display:none>" + "<div>".repeat(300) + "a" + "</div>".repeat(300) + "b</div>"
        assertEquals("shown", text(deep + "shown"), "and still in step with what is hidden")
    }

    @Test
    fun cutAnywhere() {
        assertEquals("Hi", text("Hi<a hre", cut = true), "in a tag")
        assertEquals("Hi", text("Hi<", cut = true), "after its first sign")
        assertEquals("Hi", text("Hi&nbs", cut = true), "in a reference")
        assertEquals("Hi", text("Hi&#82", cut = true), "in a number")
        assertEquals("Hi", text("Hi<!-- no", cut = true), "in a comment")
        assertEquals("Hi", text("Hi<style>p{", cut = true), "in a style")
        val whole = "<head><style>a{}</style></head><p>One&eacute; <b style='color:red'>two</b><!-- x --><li>three &#8217;<br>"
        val shown = text(whole)
        for (n in 0..whole.length) assertTrue(shown.startsWith(text(whole.take(n), cut = true)), "cut at $n: ${text(whole.take(n), cut = true)}")
    }

    /** Each of these once cost, or could cost, a look at all the rest for every few characters. */
    @Test
    fun hostileInputEndsSoon() {
        val slow = listOf("<a", "<a \"", "<a \">", "<a '>\">", "&", "&#", "<!--", "<div>", "</p>", "<p>", "<title>", "<![", "< ", "<div></p>", "<b style=\"", "<a \"'", "<a '\"<a ",
            "<b style=\"font-size:${"0".repeat(8_000)}!\">", "<b style=\"font-size:${"0".repeat(8_000)}-\">", "<b style${" ".repeat(8_000)}>",
            "<img alt=", "<img alt=\"a\"", "<img alt=${" ".repeat(8_000)}>", "<img alt=\"${"&".repeat(8_000)}\">", "<img alt=\"a\">", "<table><tr><td>a<td>b", "<table><tr><td>a<td>", "<td>", "<b>a</b>", "<h1>a",
        ).mapNotNull { bad ->
            val ms = soonest(limit = 500) { text(bad.repeat(96 * 1024 / bad.length)) }
            if (ms > 500) "${bad.take(40)} took $ms ms" else null
        }
        assertEquals(emptyList(), slow, "96 KB of each")
        // The only ">" is far off and inside a quote, so that each tag in front of it could read all the way there in vain.
        val far = "<a ".repeat(32 * 1024 - 2) + "\" >"
        val ms = soonest(limit = 500) { text(far) }
        assertTrue(ms <= 500, "tags that end far off took $ms ms")
    }

    @Test
    fun nothingTurnsTextAroundOrReadsPastTheCap() {
        assertEquals("abc", text("a&#8238;b\u2067&#8206;c\u061c"), "direction marks")
        assertEquals("start", text("start" + " ".repeat(96 * 1024) + "end"), "96 KB is read and no more")
    }
}
