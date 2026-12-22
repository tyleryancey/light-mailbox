package dev.tyler.mailbox.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The numbers a reviewer would check the tool against. Changing one is a design change, not a tweak. */
class LimitsTest {

    @Test
    fun theListStopsAtOneHundred() {
        assertEquals(25, Limits.LIST_STEP, "rows after a check")
        assertEquals(100, Limits.LIST_MAX, "rows at most")
        assertEquals(0, Limits.LIST_MAX % Limits.LIST_STEP, "whole steps reach the ceiling")
    }

    @Test
    fun everyLargestFetchFitsUnderTheCaps() {
        assertEquals(12 * 1024, Limits.PLAIN_FETCH_BYTES, "plain text")
        assertEquals(96 * 1024, Limits.HTML_FETCH_BYTES, "HTML")
        assertEquals(256 * 1024, Limits.LITERAL_BYTES, "literal")
        assertEquals(64 * 1024, Limits.LINE_BYTES, "line")
        assertEquals(512 * 1024, Limits.RESPONSE_BYTES, "whole response")
        assertTrue(Limits.LIST_STEP * Limits.HTML_FETCH_BYTES * 3 / 2 < Limits.REPLY_BYTES, "a full step of HTML fits in one reply")
        assertEquals(32, Limits.NESTING, "nesting")
        assertEquals(100, Limits.BODY_PARTS, "body parts")
    }

    @Test
    fun theClocks() {
        assertEquals(15 * 60 * 1000L, Limits.CHECK_INTERVAL_MS, "between checks")
        assertEquals(8 * 1000L, Limits.HOLD_MS, "before a move is sent")
        assertEquals(30 * 1000L, Limits.SESSION_MS, "one session")
        assertEquals(10 * 1000, Limits.CONNECT_TIMEOUT_MS, "connect")
        assertEquals(15 * 1000, Limits.READ_TIMEOUT_MS, "read")
        assertEquals(8000, Limits.TEXT_CHARS, "text kept")
        assertEquals(512, Limits.ACCOUNT_CODE_CHARS, "account code")
    }
}
