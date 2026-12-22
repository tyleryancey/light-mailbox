package dev.tyler.mailbox.engine.mime

import dev.tyler.mailbox.engine.imap.Address
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class ShownTest {

    private fun address(name: String?, mailbox: String?, host: String?) =
        Address(name?.toByteArray(), mailbox?.toByteArray(), host?.toByteArray())

    @Test
    fun theSenderIsANameOrElseAnAddress() {
        assertEquals("Ada L\u00f8v", shownSender(address("=?UTF-8?Q?Ada_L=C3=B8v?=", "ada", "example.com")), "decoded name")
        assertEquals("ada@example.com", shownSender(address(null, "ada", "example.com")), "no name")
        assertEquals("ada@example.com", shownSender(address(" \t ", "ada", "example.com")), "a blank one")
        assertEquals("ada@example.com", shownSender(address("=?UTF-8?Q?=E2=80=8C?=", "ada", "example.com")), "one that cannot be seen")
        assertEquals("ada", shownSender(address(null, "ada", null)), "half an address")
        assertEquals("", shownSender(null), "nobody")
        assertEquals("ada@example.com", shownAddress(address("Bank", "ada", "example.com")), "the address itself")
    }

    @Test
    fun theTimeByDistance() {
        val zone = ZoneId.of("America/Chicago")
        val now = Instant.parse("2026-03-04T15:00:00Z") // Wednesday, 9:00 in Chicago
        fun shown(at: String) = shownTime(Instant.parse(at), now, zone)
        assertEquals("8:42", shown("2026-03-04T14:42:00Z"), "today")
        assertEquals("12:00", shown("2026-03-04T06:00:00Z"), "today's first minute")
        assertEquals("Tue", shown("2026-03-04T05:59:59Z"), "a second earlier")
        assertEquals("Thu", shown("2026-02-26T06:00:00Z"), "six days back")
        assertEquals("Feb 25", shown("2026-02-26T05:59:59Z"), "seven")
        assertEquals("Mar 4", shown("2025-03-04T15:00:00Z"), "a year")
        assertEquals("11:10", shown("2026-03-05T05:10:00Z"), "later today, by a clock that runs ahead")
        assertEquals("Mar 5", shown("2026-03-05T06:10:00Z"), "tomorrow is not a weekday gone by")
    }
}
