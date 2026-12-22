package dev.tyler.mailbox.engine.sync

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RulesTest {

    private fun at(time: String): Instant = LocalDate.of(2026, 3, 4).atTime(LocalTime.parse(time)).toInstant(ZoneOffset.UTC)

    // When a check may be made

    @Test
    fun fifteenMinutesFromASuccessfulCheck() {
        val checked = listOf(at("09:42"))
        assertEquals(emptyList(), dueAccounts(checked, at("09:50")), "asked again at 9:50")
        assertEquals(at("09:57"), nextCheckAt(checked, at("09:50")), "when it will be")
        assertEquals(listOf(0), dueAccounts(checked, at("09:57")), "and it is")
        assertNull(nextCheckAt(checked, at("09:57")), "no waiting then")
    }

    /** Only a success is recorded, so a failed check leaves the time as it was. */
    @Test
    fun onlyTheAccountsThatAreDue() {
        assertEquals(listOf(1), dueAccounts(listOf(at("09:42"), null, at("09:42")), at("09:43")), "the one that failed")
        assertEquals(at("09:50"), nextCheckAt(listOf(at("09:42"), at("09:35")), at("09:44")), "the earliest of two")
        assertNull(nextCheckAt(emptyList(), at("09:44")), "no accounts")
        assertEquals(listOf(0), dueAccounts(listOf(at("12:00")), at("09:00")), "a clock set back does not lock the button")
    }

    // Older mail

    @Test
    fun theBlockBelowWhatIsListed() {
        assertEquals(188L..212L, olderBlock(exists = 240, atOrAbove = 28, listed = 25), "three messages came since")
        assertEquals(1L..7L, olderBlock(exists = 32, atOrAbove = 25, listed = 25), "seven remain")
        assertEquals(76L..100L, olderBlock(exists = 100, atOrAbove = 0, listed = 25), "every listed one was removed elsewhere")
        assertNull(olderBlock(exists = 25, atOrAbove = 25, listed = 25), "nothing older")
        assertNull(olderBlock(exists = 10, atOrAbove = 12, listed = 25), "a count that does not add up")
    }

    @Test
    fun neverMoreThanAHundred() {
        assertEquals(891L..900L, olderBlock(exists = 990, atOrAbove = 90, listed = 90), "ten more")
        assertNull(olderBlock(exists = 990, atOrAbove = 100, listed = 100), "none")
        assertTrue(canLoadMore(listed = 75, isEnd = false), "at 75")
        assertFalse(canLoadMore(listed = 100, isEnd = false), "at 100")
        assertFalse(canLoadMore(listed = 25, isEnd = true), "at the end of the inbox")
        assertFalse(canLoadMore(listed = 0, isEnd = false), "with nothing to be older than")
    }

    // Queued changes

    private fun queue(vararg changes: Pair<Change, String>, uid: Long = 7): List<PendingOp> =
        changes.fold(emptyList()) { q, (change, time) -> enqueue(q, uid, uidValidity = 5, change, at(time)) }

    @Test
    fun theLastWordOnReadAndOnFlagCounts() {
        assertEquals(listOf(Change.MARK_UNREAD), queue(Change.MARK_READ to "09:00", Change.MARK_UNREAD to "09:01").map { it.change }, "one change, unread")
        assertEquals(listOf(Change.MARK_READ, Change.UNFLAG), queue(Change.FLAG to "09:00", Change.MARK_READ to "09:01", Change.UNFLAG to "09:02").map { it.change }, "read and flag are two matters")
        val two = enqueue(queue(Change.MARK_READ to "09:00"), 8, 5, Change.MARK_READ, at("09:01"))
        assertEquals(listOf(7L, 8L), two.map { it.uid }, "each message has its own")
        assertEquals(listOf(Change.MARK_READ, Change.TRASH), queue(Change.MARK_READ to "09:00", Change.ARCHIVE to "09:01", Change.TRASH to "09:02").map { it.change }, "one move, after the rest")
    }

    @Test
    fun aMoveIsHeldEightSecondsAndCanBeTakenBack() {
        val held = queue(Change.ARCHIVE to "09:00:00")
        assertEquals(emptyList(), dueOps(held, at("09:00:07")), "after seven")
        assertEquals(held, dueOps(held, at("09:00:08")), "after eight")
        assertTrue(canUndo(held, 7, at("09:00:05")), "offered at five")
        assertEquals(emptyList(), undo(held, 7, at("09:00:05")), "taken back")
        assertFalse(canUndo(held, 7, at("09:00:08")), "no longer")
        assertEquals(held, undo(held, 7, at("09:00:08")), "too late: it may already be on its way")
        assertEquals(held, dueOps(held, at("08:00")), "a clock set back does not hold it for an hour")
        assertTrue(canUndo(held, 7, at("08:59:59")), "a small correction does not end the offer")
    }

    @Test
    fun leavingTheListEndsTheOffer() {
        val released = releaseHeld(queue(Change.TRASH to "09:00:00"), at("09:00:02"))
        assertEquals(1, dueOps(released, at("09:00:02")).size, "it goes at once")
        assertFalse(canUndo(released, 7, at("09:00:02")), "and cannot be taken back")
        assertEquals(1, dueOps(queue(Change.MARK_READ to "09:00:00"), at("09:00:00")).size, "read and flag are never held")
        val undone = undo(queue(Change.MARK_READ to "09:00:00", Change.ARCHIVE to "09:00:01"), 7, at("09:00:02"))
        assertEquals(listOf(Change.MARK_READ), undone.map { it.change }, "undo takes back the move and nothing else")
    }
}
