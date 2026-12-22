package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.Provider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class MailboxesTest {

    private fun listing(line: String): MailboxListing =
        assertIs<Untagged.Mailbox>(Wire(ByteArrayInputStream("$line\r\n".toByteArray(Charsets.ISO_8859_1)), ByteArrayOutputStream()).read().untagged(), line).listing

    private fun targets(provider: Provider, vararg lines: String): Targets = findTargets(provider, lines.map { listing("* LIST $it") })

    @Test
    fun namesAreKeptAsSent() {
        assertEquals("Entw&APw-rfe", listing("* LIST () \"/\" \"Entw&APw-rfe\"").name, "modified UTF-7 is not decoded")
        assertEquals("INBOX", listing("* LIST (\\Noinferiors) \"/\" INBOX").name, "a bare word")
        assertEquals("a \"b\"", listing("* LIST () NIL {5}\r\na \"b\"").name, "a literal")
        assertEquals("NIL", listing("* LIST () \"/\" NIL").name, "a mailbox can be called NIL")
        assertEquals(setOf("\\all", "\\hasnochildren"), listing("* LIST (\\All \\HasNoChildren) \"/\" x").flags, "flags in one case")
    }

    @Test
    fun gmailGoesByFlagOnly() {
        assertEquals(
            Targets("[Gmail]/All Mail", "[Gmail]/Bin"),
            targets(Provider.GMAIL, "() \"/\" \"Archive\"", "() \"/\" \"Trash\"", "(\\All) \"/\" \"[Gmail]/All Mail\"", "(\\Trash) \"/\" \"[Gmail]/Bin\""),
            "flags win over plain labels with likely names, in any language",
        )
        assertEquals(Targets(null, null), targets(Provider.GMAIL, "() \"/\" \"Archive\"", "() \"/\" \"Deleted Messages\""), "a name alone is not enough")
    }

    @Test
    fun icloudGoesByFlagAndThenByName() {
        val trash = "(\\Trash) \"/\" \"Deleted Messages\""
        assertEquals(Targets("Archive", "Deleted Messages"), targets(Provider.ICLOUD, "() \"/\" \"Archive\"", trash), "archive has no flag")
        assertEquals(Targets("Old", "Deleted Messages"), targets(Provider.ICLOUD, "() \"/\" \"Archive\"", "(\\Archive) \"/\" \"Old\"", trash), "a flag wins")
        assertEquals(Targets(null, "Deleted Messages"), targets(Provider.ICLOUD, "() \"/\" \"Deleted Messages\""), "trash by name")
        assertEquals(Targets("Archive", null), targets(Provider.ICLOUD, "() \"/\" \"Archive\"", "() \"/\" \"Trash\""), "neither flagged nor named as expected")
    }

    @Test
    fun aMailboxThatCannotBeATargetIsNotOne() {
        assertEquals(Targets(null, null), targets(Provider.GMAIL, "(\\All \\Noselect) \"/\" \"a\"", "(\\Trash) \"/\" {3}\r\na\r\n"), "not selectable, or not quotable")
    }
}
