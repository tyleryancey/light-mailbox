package dev.tyler.mailbox.engine.net

import java.io.Closeable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeadlineTest {

    private var delay = -1L
    private var ring: () -> Unit = {}
    private var timerStopped = false
    private var closed = 0
    private val resource = Closeable { closed += 1 }

    private fun deadline() = Deadline(30_000) { millis, action ->
        delay = millis
        ring = action
        Closeable { timerStopped = true }
    }

    @Test
    fun whenTimeRunsOutEverythingGuardedIsClosed() {
        val deadline = deadline()
        deadline.guard(resource)
        deadline.guard(resource)
        assertEquals(30_000, delay, "the time asked for")
        assertFalse(deadline.expired, "not yet")
        ring()
        assertTrue(deadline.expired, "now")
        assertEquals(2, closed, "both closed")
    }

    @Test
    fun whatIsGuardedTooLateIsClosedAtOnce() {
        val deadline = deadline()
        ring()
        deadline.guard(resource)
        assertEquals(1, closed, "closed on arrival")
    }

    @Test
    fun aCancelClosesButIsNotATimeout() {
        val deadline = deadline()
        deadline.guard(resource)
        deadline.cancel()
        assertEquals(1, closed, "closed")
        assertFalse(deadline.expired, "the time had not run out")
        assertTrue(timerStopped, "the timer is stopped")
    }

    @Test
    fun aFinishedSessionStopsTheTimerAndTouchesNothing() {
        val deadline = deadline()
        deadline.guard(resource)
        deadline.close()
        ring()
        assertTrue(timerStopped, "the timer is stopped")
        assertFalse(deadline.expired, "a late ring changes nothing")
        assertEquals(0, closed, "and closes nothing")
    }

    @Test
    fun oneResourceThatWillNotCloseDoesNotSaveTheOthers() {
        val deadline = deadline()
        deadline.guard { throw java.io.IOException("stuck") }
        deadline.guard(resource)
        ring()
        assertEquals(1, closed, "the second is closed all the same")
    }
}
