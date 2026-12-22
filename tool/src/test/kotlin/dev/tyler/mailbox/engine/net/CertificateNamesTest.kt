package dev.tyler.mailbox.engine.net

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CertificateNamesTest {

    private val host = "imap.mail.example.com"

    @Test
    fun theNameItselfOrOneWildcardLabel() {
        for (name in listOf(host, "IMAP.Mail.Example.COM", "$host.", "*.mail.example.com")) {
            assertTrue(covers(host, listOf("other.example.com", name)), name)
        }
    }

    @Test
    fun nothingLooser() {
        for (name in listOf(
            "*", "*.", "*.com", "*.example.com", "*.imap.mail.example.com", "mail.example.com", "imap.*.example.com",
            "i*.mail.example.com", "**.mail.example.com", "ximap.mail.example.com", "imap.mail.example.com.evil.example",
            "imap.mail.example.com\u0000.evil.example", "", ".", " $host",
        )) {
            assertFalse(covers(host, listOf(name)), "'$name'")
        }
        assertFalse(covers(host, emptyList()), "a certificate without names")
        assertFalse(covers("example.com", listOf("*.com")), "a wildcard for a whole top level")
    }
}
