package dev.tyler.mailbox.data

import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.imap.Targets
import dev.tyler.mailbox.engine.mime.Attached
import dev.tyler.mailbox.engine.mime.TEXT_READER
import dev.tyler.mailbox.engine.sync.BodyState
import dev.tyler.mailbox.engine.sync.Change
import dev.tyler.mailbox.engine.sync.Flushed
import dev.tyler.mailbox.engine.sync.Listing
import dev.tyler.mailbox.engine.sync.MessageBody
import dev.tyler.mailbox.engine.sync.MessageRow
import dev.tyler.mailbox.engine.sync.PendingOp
import dev.tyler.mailbox.engine.sync.Settled
import dev.tyler.mailbox.engine.sync.SignedIn
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChangesTest {

    private val now = Instant.parse("2026-03-04T15:00:00Z")
    private val before = now.minusSeconds(3600)

    private fun account(depth: Int = 25, problem: Problem? = null) = Account(
        1, Provider.GMAIL, "user@example.com", "user@example.com", "All", "Bin", canArchive = true, canTrash = true,
        uidValidity = 5, depth = depth, isEnd = false, lastCheckedAt = before, problem = problem,
    )
    private fun message(uid: Long, seen: Boolean = false, flagged: Boolean = false, body: BodyState = BodyState.READY, cut: Boolean = false, attachments: Int = 0) =
        Message(uid, "Ada", "ada@example.com", "Hi $uid", before, seen, flagged, true, body, cut, attachments, TEXT_READER)
    private fun box(vararg uids: Long, queue: List<PendingOp> = emptyList(), account: Account = account()) = Mailbox(account, uids.map { message(it) }, queue)
    private fun op(uid: Long, change: Change, validity: Long = 5) = PendingOp(uid, validity, change, now, now)

    private fun signedIn(alert: String? = null, archive: String = "All") = SignedIn("user@example.com", Targets(archive, "Bin"), canMove = true, alert)
    private fun row(uid: Long, seen: Boolean = false) = MessageRow(uid, "Ada", "ada@example.com", "Hi $uid", before, seen, flagged = false, size = 900, readable = true)
    private fun listing(
        uids: Iterable<Long>, reset: Boolean = false, validity: Long = 5, settled: List<Settled> = emptyList(), bodies: Map<Long, MessageBody> = emptyMap(),
        isEnd: Boolean = false, signedIn: SignedIn = signedIn(),
    ) = Listing(signedIn, validity, reset, 500, uids.map { row(it) }, bodies, isEnd, settled)

    private fun Mailbox.uids() = messages.map { it.uid }

    // Tap and undo

    @Test
    fun nothingIsQueuedForAMessageThatIsNotOnScreen() {
        val leaving = box(9, 8).afterTap(5, 9, Change.ARCHIVE, now)
        assertEquals(leaving, leaving.afterTap(5, 9, Change.TRASH, now), "on its way out")
        assertEquals(leaving, leaving.afterTap(5, 7, Change.FLAG, now), "never there")
    }

    @Test
    fun undoIsOfferedOnlyWhileTheMoveIsHeld() {
        val box = box(9, 8, 7).afterTap(5, 9, Change.ARCHIVE, now.minusSeconds(5)).afterTap(5, 8, Change.TRASH, now)
        assertEquals(8, box.undoable(now)?.uid, "the latest")
        assertEquals(8, box.undoable(now.plusSeconds(7))?.uid, "still held")
        assertNull(box.undoable(now.plusSeconds(8)), "over")
        assertNull(box(9).afterTap(5, 9, Change.FLAG, now).undoable(now), "a flag is not a move")
    }

    // What the server has answered

    @Test
    fun aRefusedChangeIsPutBack() {
        fun refused(change: Change) = box(9).afterTap(5, 9, change, now).let { it.afterFlush(Flushed(signedIn(), 5, false, listOf(Settled(it.queue.single(), "no")))) }
        assertEquals(box(9).messages to emptyList<PendingOp>(), refused(Change.MARK_READ).run { messages to queue }, "unread again")
        assertEquals(box(9).messages to emptyList<PendingOp>(), refused(Change.FLAG).run { messages to queue }, "not flagged")
        assertTrue(refused(Change.ARCHIVE).run { visible == messages && account.changeRefused }, "in sight again, and said")
    }

    /** Read is on its way when the message is marked unread and then read once more. The row shows the last tap, not the refusal. */
    @Test
    fun aRefusalDoesNotOverruleALaterTap() {
        val sent = box(9).afterTap(5, 9, Change.MARK_READ, now)
        val refusal = Flushed(signedIn(), 5, false, listOf(Settled(sent.queue.single(), "no")))
        val unread = sent.afterTap(5, 9, Change.MARK_UNREAD, now.plusSeconds(1))
        val read = unread.afterTap(5, 9, Change.MARK_READ, now.plusSeconds(2))
        for (later in listOf(unread, read)) assertEquals(later.messages to later.queue, later.afterFlush(refusal).run { messages to queue }, "as last tapped, and still to be sent")
    }

    @Test
    fun whatWasTakenBeforeAFailureIsNotSentAgain() {
        val box = box(9, 8, queue = listOf(op(9, Change.TRASH), op(8, Change.FLAG)))
        val after = box.afterFailure(Problem.NO_ANSWER, null, listOf(Settled(box.queue.first(), null)), wasCheck = false)
        assertEquals(listOf(8L) to listOf(8L), after.uids() to after.queue.map { it.uid }, "the move is over, the flag waits")
        assertNull(after.account.problem, "a change that waits is not a failed check")
        assertEquals(Problem.NO_ANSWER, box.afterFailure(Problem.NO_ANSWER, null, emptyList(), wasCheck = true).account.problem, "a check says so")
        assertEquals(Problem.PASSWORD_REFUSED, box.afterFailure(Problem.PASSWORD_REFUSED, null, emptyList(), wasCheck = false).account.problem, "a password always")
    }

    private fun files(count: Int) = List(count) { Attached("${it + 2}", "a.txt", "text/plain", "7bit", 5) }

    // A check

    @Test
    fun aCheckKeepsWhatIsKnownOfATextItDidNotFetch() {
        val known = Mailbox(account(75, Problem.NO_ANSWER), listOf(message(9, body = BodyState.NONE, cut = true, attachments = 3)), emptyList())
        val bodies = mapOf(10L to MessageBody(BodyState.READY, "ten", true, files(1)), 11L to MessageBody(BodyState.NONE, "", false, files(0)))
        val write = known.afterCheck(listing(listOf(12L, 11L, 10L, 9L), bodies = bodies, signedIn = signedIn("Look at this", archive = "Old")), now)
        val rows = write.mailbox.messages.associateBy { it.uid }
        assertEquals(Triple(BodyState.NONE, true, 3), rows.getValue(9).run { Triple(body, cut, attachments) }, "carried over")
        assertEquals(Triple(BodyState.READY, true, files(1)), rows.getValue(10).run { Triple(body, cut, files) }, "as fetched")
        assertEquals(BodyState.UNREADABLE, rows.getValue(12).body, "did not come, so it is asked for again")
        assertEquals(mapOf(10L to "ten"), write.texts, "only what can be read is a text")
        assertEquals(account().copy(archive = "Old", lastCheckedAt = now, words = "Look at this"), write.mailbox.account, "depth, time, reason, notice and target")
    }

    /** A text read by an older version is asked for again, but what comes must be better than what is here. */
    @Test
    fun aTextReadAgainReplacesTheOldOne() {
        val known = Mailbox(account(), listOf(message(9, attachments = 2), message(8, attachments = 1), message(7, body = BodyState.UNREADABLE)).map { it.copy(reader = 0) }, emptyList())
        assertEquals(emptySet(), known.haveText, "all are asked for again")
        val bodies = mapOf(9L to MessageBody(BodyState.READY, "nine", false, files(2)), 8L to MessageBody(BodyState.UNREADABLE, "", false, files(0)), 7L to MessageBody(BodyState.UNREADABLE, "", false, files(1)))
        val after = known.afterCheck(listing(listOf(9L, 8L, 7L, 6L), bodies = bodies), now)
        assertEquals(listOf(BodyState.READY, BodyState.READY, BodyState.UNREADABLE, BodyState.UNREADABLE), after.mailbox.messages.map { it.body }, "the old text of 8 stays")
        assertEquals(mapOf(9L to "nine"), after.texts, "the new one")
        assertEquals(listOf(0 to 2, 1 to 0, 0 to 0, 0 to 0), after.mailbox.messages.map { it.attachments to it.files.size }, "files take the place of their count")
        assertEquals(setOf(9L), after.mailbox.haveText, "and 8 is asked for once more")
        val nothing = known.afterCheck(listing(listOf(9L), bodies = mapOf(9L to MessageBody(BodyState.NONE, "", false, files(1)))), now).mailbox
        assertEquals(BodyState.READY to setOf(9L), nothing.messages.single().body to nothing.haveText, "an answer without words hides nothing, and is not asked for at every check")
        assertEquals(files(1), nothing.messages.single().files, "but its files are listed")
    }

    @Test
    fun aCheckReportsARefusalAndKeepsWhatIsNotSentYet() {
        val box = box(9, 8, 7, queue = listOf(op(9, Change.TRASH), op(8, Change.MARK_READ), op(7, Change.FLAG)))
        val after = box.afterCheck(listing(listOf(9L, 8L, 7L), settled = listOf(Settled(box.queue[0], "no"), Settled(box.queue[1], null))), now).mailbox
        assertTrue(after.account.changeRefused, "said")
        assertEquals(listOf(9L, 8L, 7L), after.visible.map { it.uid }, "back in sight")
        assertEquals(listOf(false, false, true), after.messages.map { it.flagged }, "the flag that is not sent yet stays on")
        assertEquals(listOf(Change.FLAG), after.queue.map { it.change }, "and waits")
    }

    @Test
    fun aRebuiltMailboxTakesNothingOver() {
        val box = Mailbox(account(75), listOf(message(9, body = BodyState.NONE)), listOf(op(9, Change.FLAG), op(8, Change.TRASH, validity = 6)))
        val checked = box.afterCheck(listing(listOf(9L), reset = true, validity = 6), now).mailbox
        assertEquals(BodyState.UNREADABLE to false, checked.messages.single().run { body to flagged }, "the same number, another message")
        assertEquals(emptyList(), checked.queue, "no change is sent to it")
        val loaded = box.afterLoad(listing(listOf(9L), reset = true, validity = 6)).mailbox
        val flushed = box.afterFlush(Flushed(signedIn(), 6, true, emptyList()))
        for (after in listOf(loaded, flushed)) {
            assertEquals(emptyList<Message>() to emptyList<PendingOp>(), after.messages to after.queue, "empty")
            assertEquals(account().copy(uidValidity = 6, lastCheckedAt = null), after.account, "and due")
        }
    }

    /** Changes made under a number that no longer holds are about other messages, even if nobody called it a reset. */
    @Test
    fun aChangeForAnEarlierMailboxIsDropped() {
        val box = box(9, queue = listOf(op(9, Change.TRASH, validity = 4), op(9, Change.FLAG)))
        assertEquals(listOf(Change.FLAG), box.afterCheck(listing(listOf(9L)), now).mailbox.queue.map { it.change }, "only the one made in this mailbox")
    }

    // Loading

    @Test
    fun loadingAddsBelowAndAppliesWhatWasSent() {
        val box = box(30, 20, queue = listOf(op(30, Change.ARCHIVE)))
        val after = box.afterLoad(listing(listOf(20L, 10L), settled = listOf(Settled(box.queue.single(), null)), isEnd = true)).mailbox
        assertEquals(listOf(20L, 10L), after.uids(), "one of each, without the one that was moved")
        assertEquals(Triple(50, true, before), Triple(after.account.depth, after.account.isEnd, after.account.lastCheckedAt), "deeper, at the end, and not a check")
        assertEquals(emptyList(), after.queue, "sent")
    }

    @Test
    fun aHundredIsTheMost() {
        val full = box(*(200L downTo 111L).toList().toLongArray(), account = account(100))
        val after = full.afterLoad(listing(110L downTo 86L)).mailbox
        assertEquals((200L downTo 101L).toList() to 100, after.uids() to after.account.depth, "the newest hundred")
        assertEquals(25, box().afterCheck(listing(200L downTo 101L), now).mailbox.messages.size, "and 25 after a check")
    }
}
