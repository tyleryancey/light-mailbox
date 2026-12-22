package dev.tyler.mailbox.engine.mime

import kotlin.test.Test
import kotlin.test.assertEquals

/** Invented messages, built the way such mail is built: tables in tables, pictures for buttons, padding, tracking links. */
class WholeMessagesTest {

    private val track = "https://click.mail.example.com/ls/click?upn=${"u001Xy".repeat(40)}"

    @Test
    fun aNewsletter() {
        val html = """
            <!DOCTYPE html><html><head><title>Spring</title><style>.a{color:red}</style></head><body style="margin:0">
            <div style="display:none;max-height:0;overflow:hidden">Up to half off&#847;&zwnj;&nbsp;&#847;&zwnj;&nbsp;</div>
            <table width="100%" role="presentation"><tr><td align="center" style="font-size:0"><a href="$track"><img src="x" width="120" alt="Harbor Books"></a></td></tr>
            <tr><td><table><tr><td><a href="$track">New</a></td><td><a href="$track">Used</a></td><td><a href="$track">Events</a></td></tr></table></td></tr>
            <tr><td style="font-size:0"><a href="$track"><img src="x" width="600" alt="Half off every atlas this week"></a></td></tr>
            <tr><td><h1 style="font-size:28px">Maps are back</h1><p>We found <strong>three crates</strong> of them.</p></td></tr>
            <tr><td><table><tr><td><img src="x" width="280" alt="atlas-1.jpg"><br><b>World atlas</b><br>1962, worn</td><td><img src="x" width="280" alt=""><br><b>Road atlas</b><br>1988, clean</td></tr></table></td></tr>
            <tr><td>12 Pier Street<br><a href="$track">Unsubscribe</a> | <a href="$track">View in browser</a><img src="$track" width="1" height="1" alt="open"></td></tr></table></body></html>
        """.trimIndent()
        assertEquals("""
            [Harbor Books]
            New · Used · Events
            [Half off every atlas this week]

            Maps are back

            We found three crates of them.

            World atlas
            1962, worn

            Road atlas
            1988, clean
            12 Pier Street
            Unsubscribe | View in browser
        """.trimIndent(), readMarks(htmlToText(html)).text)
    }

    @Test
    fun aShippingNoticeInPlainText() {
        val text = """
            ****************************************
            Your parcel is on its way
            ****************************************

            Track it ( $track )
            Arrives Thursday. Questions? https://example.com/help
        """.trimIndent().replace("\n", "\r\n")
        val choice = BodyChoice(section = "1", isHtml = false, charset = "utf-8", encoding = "7bit", size = text.length.toLong(), flowed = false, delSp = false)
        assertEquals("""
            ---
            Your parcel is on its way
            ---

            Track it ( click.mail.example.com )
            Arrives Thursday. Questions? https://example.com/help
        """.trimIndent(), messageText(text.toByteArray(), choice).text)
    }
}
