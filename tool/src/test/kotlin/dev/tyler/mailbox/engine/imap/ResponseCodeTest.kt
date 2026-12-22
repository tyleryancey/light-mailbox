package dev.tyler.mailbox.engine.imap

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class ResponseCodeTest {

    private fun status(line: String): Status =
        assertIs<Status>(Wire(ByteArrayInputStream("$line\r\n".toByteArray()), ByteArrayOutputStream()).read(), line)

    @Test
    fun theCodesTheToolUses() {
        val cases = listOf(
            "* OK [UIDVALIDITY 4294967295] ok" to ResponseCode.UidValidity(4294967295),
            "* OK [UIDNEXT 77]" to ResponseCode.UidNext(77),
            "a4 OK [READ-ONLY] opened" to ResponseCode.ReadOnly,
            "a4 OK [read-write] opened" to ResponseCode.ReadWrite,
            "* NO [ALERT] Too many connections" to ResponseCode.Alert,
            "a1 NO [AUTHENTICATIONFAILED] no" to ResponseCode.AuthenticationFailed,
            "a1 NO [UNAVAILABLE] later" to ResponseCode.Unavailable,
            "a1 OK [COPYUID 38505 304,319:320 3956:3958] Done" to ResponseCode.CopyUid,
            "* OK [CAPABILITY IMAP4rev1 auth=plain  SASL-IR] hi" to ResponseCode.Capability(setOf("IMAP4REV1", "AUTH=PLAIN", "SASL-IR")),
        )
        for ((line, code) in cases) assertEquals(code, status(line).code, line)
    }

    @Test
    fun theTextComesAfterTheCode() {
        assertEquals("Too many connections", status("* NO [ALERT] Too many connections").text, "text without the code")
        assertEquals("", status("* OK [UIDNEXT 77]").text, "none")
    }

    @Test
    fun unknownAndBrokenCodesAreNotErrors() {
        assertEquals(ResponseCode.Other("PERMANENTFLAGS"), status("* OK [PERMANENTFLAGS (\\Seen \\*)] ok").code, "unknown")
        assertEquals(ResponseCode.Other("UIDNEXT"), status("* OK [UIDNEXT banana] ok").code, "a known code with a broken value")
        assertEquals(ResponseCode.Other("UIDVALIDITY"), status("* OK [UIDVALIDITY 4294967296] ok").code, "over 32 bits")
        assertNull(status("* OK [not closed").code, "no closing bracket")
        assertEquals("[not closed", status("* OK [not closed").text, "is only text")
        assertNull(status("* OK plain [ALERT] later").code, "a code comes first or not at all")
    }

    @Test
    fun onlyTheRegisteredCodeMeansAWrongPassword() {
        assertNull(status("a1 NO Account exceeded command or bandwidth limits. (Failure)").code, "throttling is text")
        assertEquals("Account exceeded command or bandwidth limits. (Failure)", status("a1 NO Account exceeded command or bandwidth limits. (Failure)").text, "kept to be shown")
    }
}
