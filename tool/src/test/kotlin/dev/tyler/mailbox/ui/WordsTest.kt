package dev.tyler.mailbox.ui

import dev.tyler.mailbox.data.Account
import dev.tyler.mailbox.data.AddResult
import dev.tyler.mailbox.data.Checking
import dev.tyler.mailbox.data.Fetching
import dev.tyler.mailbox.data.Loading
import dev.tyler.mailbox.data.Mailbox
import dev.tyler.mailbox.data.Message
import dev.tyler.mailbox.data.Problem
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.mime.Attached
import dev.tyler.mailbox.engine.sync.BodyState
import dev.tyler.mailbox.engine.sync.Change
import dev.tyler.mailbox.engine.sync.PendingOp
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WordsTest {

    private val zone: ZoneId = ZoneOffset.UTC
    /** A Thursday. */
    private val now = Instant.parse("2026-12-17T09:45:00Z")
    private val checkedAt = Instant.parse("2026-12-17T09:42:00Z")

    private fun account(id: Long = 1, checked: Instant? = checkedAt, problem: Problem? = null, words: String? = null, refused: Boolean = false, isEnd: Boolean = false, depth: Int = 25) =
        Account(id, Provider.GMAIL, "a$id@example.com", null, "All", "Bin", true, true, 5, depth, isEnd, checked, problem, words, refused)
    private fun message(uid: Long, seen: Boolean = true, at: Instant? = checkedAt, flagged: Boolean = false, readable: Boolean = true, subject: String = "Hi $uid", sender: String = "Ada") =
        Message(uid, sender, "ada@example.com", subject, at, seen, flagged, readable, BodyState.READY, false, 0, 0)
    private fun box(account: Account = account(), messages: List<Message> = listOf(message(3, seen = false), message(2), message(1)), queue: List<PendingOp> = emptyList()) = Mailbox(account, messages, queue)
    private fun op(uid: Long, change: Change, at: Instant = now) = PendingOp(uid, 5, change, at, if (change.isMove) at.plusSeconds(8) else at)

    private fun home(vararg boxes: Mailbox, checking: Checking? = null, sending: Long? = null, at: Instant = now) = homeState(boxes.toList(), checking, sending, at, zone)
    private fun row(box: Mailbox, checking: Checking? = null) = home(box, checking = checking).rows.single()

    // Home

    @Test
    fun aRowSaysWhatWasSeenAndWhen() {
        assertEquals(HomeRow(1, "a1@example.com", "9:42", true, "1 unread", null, bright = true), row(box()), "unread")
        assertEquals("Nothing unread" to false, row(box(messages = listOf(message(1)))).run { line to (dot || bright) }, "read")
        assertEquals("Not checked yet" to null, row(box(account(checked = null), emptyList())).run { line to time }, "new")
        assertEquals("Wed", row(box(account(checked = checkedAt.minusSeconds(86_400)))).time, "yesterday's check does not look like today's")
    }

    @Test
    fun duringACheckEachRowKnowsItsTurn() {
        val state = home(box(account(1)), box(account(2)), box(account(3)), checking = Checking(2, listOf(3)))
        assertEquals(listOf("1 unread", "Checking\u2026", "Next"), state.rows.map { it.line }, "done, now, next")
        assertEquals(listOf(true, true, false), state.rows.map { it.bright }, "the one waiting is quiet")
        assertNull(state.button, "it cannot be started twice")
        val failed = box(account(problem = Problem.NO_CONNECTION))
        assertEquals("Checking\u2026" to null, row(failed, Checking(1, emptyList())).run { line to note }, "what went wrong last time is over")
        assertEquals("Next" to null, row(failed, Checking(2, listOf(1))).run { line to note }, "or soon will be")
        assertNull(row(box(account(refused = true)), Checking(2, listOf(1))).note, "and one that waits its turn says only that")
    }

    @Test
    fun theButtonSaysWhenItWillWork() {
        assertEquals(HomeButton("CHECK AT 9:57", false), home(box()).button, "none is due")
        assertEquals(HomeButton("CHECK", true), home(box(), at = checkedAt.plusSeconds(900)).button, "a quarter of an hour later")
        assertEquals(HomeButton("CHECK", true), home(box(), box(account(2, problem = Problem.NO_CONNECTION))).button, "one that failed can be tried at once")
        assertEquals(checkedAt.plusSeconds(900), home(box()).changesAt, "when to look again")
        assertNull(home(box(account(checked = null))).changesAt, "nothing to wait for")
        val refused = box(account(2, checked = checkedAt.minusSeconds(3600), problem = Problem.PASSWORD_REFUSED))
        assertEquals(HomeButton("CHECK AT 9:57", false), home(box(), refused).button, "a refused account is left out")
        assertNull(home(refused).button, "and alone there is nothing to check: its row says what to do")
    }

    @Test
    fun everyProblemHasItsSentence() {
        fun words(problem: Problem, said: String? = null) = row(box(account(problem = problem, words = said))).let { listOf(it.line, it.note) }
        assertEquals(listOf("No connection.", "Nothing was checked."), words(Problem.NO_CONNECTION), "no network")
        assertEquals(listOf("Couldn\u2019t make a secure connection.", "Nothing was sent."), words(Problem.NOT_SECURE), "TLS")
        assertEquals(listOf("The app password was refused.", "Enter a new one in Accounts."), words(Problem.PASSWORD_REFUSED), "refused")
        assertEquals(listOf("The app password is needed again.", "Enter it in Accounts."), words(Problem.PASSWORD_LOST), "lost")
        assertEquals(listOf("The server didn\u2019t answer.", "Try again later."), words(Problem.NO_ANSWER), "no answer")
        assertEquals(listOf("The server sent something this tool couldn\u2019t read.", "Nothing was changed."), words(Problem.UNREADABLE), "unreadable")
        assertEquals(listOf("Sign in on the web first", null), words(Problem.SAID, "Sign in on the web first"), "the server's own words")
        assertEquals(false, row(box(account(problem = Problem.NO_ANSWER))).dot, "no dot beside a problem")
    }

    @Test
    fun aNoteTellsOfChangesThatWait() {
        val waiting = box(queue = listOf(op(3, Change.MARK_READ, now.minusSeconds(60))))
        assertEquals("1 change is waiting for a connection.", row(waiting).note, "one")
        assertEquals("2 changes are waiting for a connection.", row(waiting.copy(queue = waiting.queue + op(2, Change.FLAG))).note, "two")
        val stuck = box(account(problem = Problem.PASSWORD_REFUSED), queue = waiting.queue)
        assertEquals("Enter a new one in Accounts. 1 change is waiting for it.", row(stuck).note, "for a password")
        assertEquals("Enter a new one in Accounts. 2 changes are waiting for it.", row(stuck.copy(queue = waiting.queue + op(2, Change.FLAG))).note, "two")
        assertNull(home(waiting, sending = 1).rows.single().note, "not while they are being sent")
        assertEquals("1 change is waiting for a connection.", home(waiting, sending = 2).rows.single().note, "another account's session does not take them along")
        assertNull(row(box(queue = listOf(op(3, Change.ARCHIVE)))).note, "a held move waits for its eight seconds, not for a connection")
        assertEquals("The server refused that change. The message is as it was.", row(box(account(refused = true))).note, "refused")
        assertEquals("Storage is nearly full", row(box(account(words = "Storage is nearly full"))).note, "a notice from the server")
    }

    // Adding an account

    @Test
    fun aSignInSaysHowItEnded() {
        assertNull(sentence(AddResult.Added(1)), "it worked")
        assertEquals("That account is already here." to false, AddResult.AlreadyHere.let { sentence(it) to canRepeat(it) }, "twice")
        assertEquals("The app password was refused." to false, AddResult.Failed(Problem.PASSWORD_REFUSED, null).let { sentence(it) to canRepeat(it) }, "refused: not again with the same one")
        assertEquals("Sign in on the web first" to true, AddResult.Failed(Problem.SAID, "Sign in on the web first").let { sentence(it) to canRepeat(it) }, "once that is done, the same password works")
        assertEquals("No connection." to true, AddResult.Failed(Problem.NO_CONNECTION, null).let { sentence(it) to canRepeat(it) }, "no network")
        assertEquals("The phone couldn\u2019t keep the password. Nothing was saved." to true, AddResult.NotStored.let { sentence(it) to canRepeat(it) }, "no key store")
    }

    // Inbox

    private fun inbox(box: Mailbox, loading: Loading? = null, checking: Checking? = null, at: Instant = now) = inboxState(box, loading, checking, at, zone)

    @Test
    fun aListShowsWhoWhatAndWhen() {
        val box = box(messages = listOf(message(9, seen = false, flagged = true), message(8, at = checkedAt.minusSeconds(86_400)), message(7, at = Instant.parse("2026-12-05T08:00:00Z")), message(6, at = null, subject = "", sender = ""), message(5, at = Instant.parse("2026-12-04T08:00:00Z"), readable = false)))
        val state = inbox(box)
        assertEquals("a1@example.com" to "Checked 9:42 AM", state.title to state.detail, "whose, and as of when")
        assertEquals(5L, state.uidValidity, "what its numbers belong to")
        assertEquals(InboxRow(9, "Ada", "Hi 9", "9:42", unread = true, flagged = true), state.rows.first(), "today")
        assertEquals(listOf("9:42", "Wed", "Dec 5", "", "Dec 4"), state.rows.map { it.time }, "times")
        assertEquals("No sender" to "No subject", state.rows[3].run { sender to subject }, "nothing to show is said")
        assertEquals("This message couldn\u2019t be read." to "", state.rows[4].run { sender to subject }, "an unreadable row")
    }

    /** A message that was archived and put back gets a new, higher number, but keeps the time it came. */
    @Test
    fun aListIsInTheOrderOfItsTimes() {
        fun at(uid: Long, minutesAgo: Long?) = message(uid, at = minutesAgo?.let { checkedAt.minusSeconds(it * 60) })
        fun order(vararg messages: Message) = inbox(box(messages = messages.toList())).rows.map { it.uid }
        val back = arrayOf(at(9, 30), at(8, 10), at(7, 20), at(6, 40))
        assertEquals(listOf(8L, 7L, 9L, 6L), order(*back), "the one put back is where it was")
        assertEquals(listOf(9L, 8L, 7L), order(at(9, 5), at(8, 5), at(7, 5)), "at the same moment, the later arrival first")
        assertEquals(listOf(9L, 8L, 7L), order(at(9, 5), at(8, null), at(7, 20)), "one without a time stays beside its neighbour")
        assertEquals(listOf(9L, 8L), order(at(9, null), at(8, 5)), "or at the top")
        assertEquals(9L, messageState(box(messages = back.toList()), 7, zone, now)!!.next, "Next follows the list")
    }

    @Test
    fun theDetailLineFollowsTheCheck() {
        assertEquals("Not checked yet", inbox(box(account(checked = null), emptyList())).detail, "never")
        assertEquals("Checked Wed 9:42 AM", inbox(box(account(checked = checkedAt.minusSeconds(86_400)))).detail, "another day")
        assertEquals("Checking\u2026", inbox(box(), checking = Checking(1, emptyList())).detail, "now")
    }

    @Test
    fun aListAlwaysEndsInASentence() {
        val rows = (1L..25L).map { message(it) }
        fun end(box: Mailbox, loading: Loading? = null) = inbox(box, loading).run { end to more }
        assertEquals("That\u2019s the newest 25." to LoadMore.OFFERED, end(box(messages = rows)), "more to load")
        assertEquals("That\u2019s the newest 25." to LoadMore.RUNNING, end(box(messages = rows), Loading(null, null)), "running")
        assertEquals("No connection. Nothing was loaded." to LoadMore.OFFERED, end(box(messages = rows), Loading(Problem.NO_CONNECTION, null)), "failed, and can be tried again")
        assertEquals("That\u2019s the newest 25. The app password was refused." to null, end(box(account(problem = Problem.PASSWORD_REFUSED), rows)), "nothing more with that password")
        assertEquals("That\u2019s the newest 25. The app password was refused." to null, end(box(account(problem = Problem.PASSWORD_REFUSED), rows), Loading(Problem.PASSWORD_REFUSED, null)), "the same if it was this that found out")
        val refused = account(problem = Problem.PASSWORD_REFUSED)
        assertEquals("That\u2019s everything in the inbox. The app password was refused.", end(box(refused.copy(isEnd = true), rows)).first, "a short list")
        assertEquals("Nothing in the inbox. The app password was refused.", end(box(refused.copy(isEnd = true), emptyList())).first, "an empty one")
        assertEquals("Nothing left here. The app password was refused.", end(box(refused, emptyList())).first, "one that was emptied: no check will bring more")
        assertEquals("The app password was refused.", end(box(refused.copy(lastCheckedAt = null), emptyList())).first, "one never checked")
        assertEquals("That\u2019s the newest 25." to LoadMore.OFFERED, end(box(account(problem = Problem.NO_ANSWER), rows)), "another problem may be over")
        assertEquals("That\u2019s the newest 100. Older mail is on a computer." to null, end(box(account(depth = 100), (1L..100L).map { message(it) })), "at the most")
        assertEquals("That\u2019s everything in the inbox." to null, end(box(account(isEnd = true))), "all of it")
        assertEquals("Nothing in the inbox." to null, end(box(account(isEnd = true), emptyList())), "empty")
        assertEquals("Nothing left here. Older mail comes with the next check." to null, end(box(account(isEnd = false), emptyList())), "emptied on the phone, with older mail on the server")
        assertEquals("" to null, end(box(account(checked = null), emptyList())), "never checked: the line above says so")
        assertEquals("That\u2019s the newest 24." to LoadMore.OFFERED, end(box(messages = rows, queue = listOf(op(3, Change.TRASH)))), "one has just left")
    }

    @Test
    fun undoIsNamedAfterWhatItTakesBack() {
        val held = box(queue = listOf(op(3, Change.ARCHIVE)))
        assertEquals(Undo(3, "UNDO ARCHIVE"), inbox(held).undo, "archive")
        assertEquals("UNDO TRASH", inbox(box(queue = listOf(op(3, Change.TRASH)))).undo?.label, "Trash")
        assertEquals(now.plusSeconds(8), inbox(held).changesAt, "when it ends")
        assertNull(inbox(held, at = now.plusSeconds(8)).undo, "over")
        assertEquals(listOf(2L, 1L), inbox(held).rows.map { it.uid }, "and the row is gone")
    }

    // Message

    @Test
    fun aMessageKnowsItsPlaceAndWhatCanBeDone() {
        val state = messageState(box(), 2, zone, now)!!
        assertEquals(listOf("Ada", "Hi 2", "ada@example.com", "Thursday 9:42 AM"), listOf(state.sender, state.subject, state.address, state.time), "the head")
        assertEquals(1L, state.next, "the next older")
        assertNull(messageState(box(), 1, zone, now)!!.next, "the last has none")
        assertTrue(state.canArchive && state.canTrash && state.seen && !state.flagged, "the bar")
        assertEquals(false to true, messageState(box(account().copy(canArchive = false)), 2, zone, now)!!.run { canArchive to canTrash }, "a server without an archive")
        assertEquals(true to false, messageState(box(account().copy(canTrash = false)), 2, zone, now)!!.run { canArchive to canTrash }, "a server without a Trash")
        fun marks(seen: Boolean, flagged: Boolean) = messageState(box(messages = listOf(message(2, seen = seen, flagged = flagged))), 2, zone, now)!!.run { this.seen to this.flagged }
        assertEquals(listOf(false to true, true to false), listOf(marks(false, true), marks(true, false)), "which way a tap goes")
        assertEquals("No sender" to "No subject", messageState(box(messages = listOf(message(2, sender = "", subject = ""))), 2, zone, now)!!.run { sender to subject }, "nothing to show is said")
        assertEquals("" to "This message couldn\u2019t be read.", messageState(box(messages = listOf(message(2, readable = false, sender = "", subject = ""))), 2, zone, now)!!.run { sender to subject }, "as in the list")
        assertNull(messageState(box(), 7, zone, now), "one that is gone")
        assertNull(messageState(box(queue = listOf(op(2, Change.TRASH))), 2, zone, now), "or on its way out")
        assertEquals("Friday 9:42 AM", messageState(box(messages = listOf(message(2, at = checkedAt.minusSeconds(6 * 86_400)))), 2, zone, now)!!.time, "six days ago")
        assertEquals("December 10, 9:42 AM", messageState(box(messages = listOf(message(2, at = checkedAt.minusSeconds(7 * 86_400)))), 2, zone, now)!!.time, "seven: Thursday would read as today")
        assertEquals("December 5, 8:00 AM", messageState(box(messages = listOf(message(2, at = Instant.parse("2026-12-05T08:00:00Z")))), 2, zone, now)!!.time, "older than a week")
        assertEquals("December 5, 2025, 8:00 AM", messageState(box(messages = listOf(message(2, at = Instant.parse("2025-12-05T08:00:00Z")))), 2, zone, now)!!.time, "of another year")
    }

    @Test
    fun aMessageSaysWhatItLeavesOut() {
        assertEquals(listOf(true, false, false), listOf(BodyState.READY, BodyState.NONE, BodyState.UNREADABLE).map { messageState(box(messages = listOf(message(2).copy(body = it))), 2, zone, now)!!.hasText }, "only a text that was read is asked for")
        fun notes(body: BodyState, cut: Boolean, attachments: Int) = messageState(box(messages = listOf(message(2).copy(body = body, cut = cut, attachments = attachments))), 2, zone, now)!!.notes
        assertEquals(emptyList(), notes(BodyState.READY, false, 0), "nothing")
        assertEquals(listOf("This message continues on a computer.", "2 attachments, not shown here."), notes(BodyState.READY, true, 2), "cut, with two")
        assertEquals(listOf("This message can\u2019t be shown as text.", "1 attachment, not shown here."), notes(BodyState.NONE, false, 1), "no text")
        assertEquals(listOf("This message can\u2019t be shown as text."), notes(BodyState.UNREADABLE, false, 0), "unreadable")
    }

    // Files

    private fun attached(name: String, type: String, bytes: Long) = Attached("2", name, type, "7bit", bytes)

    @Test
    fun whatAFileIsCalled() {
        fun row(name: String, type: String, bytes: Long) = fileRow(attached(name, type, bytes)).let { Triple(it.name, it.detail, it.canOpen) }
        assertEquals(Triple("notes.txt", "Text, 12 KB", true), row("notes.txt", "text/plain", 12_300), "one that opens here")
        assertEquals(Triple("a.jpg", "Picture, 1.4 MB", true), row("a.jpg", "image/jpeg", 1_400_000), "nor is a picture left out")
        assertEquals(Triple("a.aiff", "Sound, 2 MB. Open this at a computer.", false), row("a.aiff", "audio/aiff", 2_000_000), "a sound this phone cannot play")
        assertEquals(Triple("a.pdf", "PDF, 2.3 MB. Open this at a computer.", false), row("a.pdf", "application/pdf", 2_345_678), "one that does not")
        assertEquals(Triple("big.txt", "Text, 11 MB. Open this at a computer.", false), row("big.txt", "text/plain", 11_000_000), "too large")
        assertEquals(Triple("Video", "5 KB. Open this at a computer.", false), row("", "video/mp4", 5_000), "without a name")
        assertEquals(Triple("Text", "", true), row("", "text/plain", 0), "without anything")
        assertEquals(listOf("1 KB", "1 KB", "999 KB", "1 MB", "1.5 MB", "9.9 MB", "10 MB", "10 MB"), listOf(1L, 1_400, 999_499, 999_500, 1_500_000, 9_949_999, 9_950_000, 10_485_760).map(::shownSize), "sizes")
    }

    @Test
    fun filesAreListedInsteadOfCounted() {
        val state = messageState(box(messages = listOf(message(2).copy(attachments = 2, files = listOf(attached("a.txt", "text/plain", 5_000))))), 2, zone, now)!!
        assertEquals(listOf("a.txt") to emptyList(), state.files.map { it.name } to state.notes, "a list says it all")
    }

    @Test
    fun whyAFileIsNotHere() {
        assertEquals("This message isn\u2019t in the inbox any more.", sentence(Fetching.Gone), "gone")
        assertEquals("This file is larger than 10 MB. Open this at a computer.", sentence(Fetching.TooLarge), "it was larger than it said")
        assertEquals(sentence(Problem.NO_CONNECTION, null), sentence(Fetching.Failed(Problem.NO_CONNECTION, null)), "as for a check")
    }

    @Test
    fun whereASoundIs() {
        assertEquals(listOf("0:00", "0:07", "3:40", "1:02:05"), listOf(0L, 7_999, 220_000, 3_725_000).map(::clock), "as a clock says it")
        assertEquals("0:07 of 3:40" to "0:07", soundPlace(7_000, 220_000) to soundPlace(7_000, 0), "without a guess when nobody knows")
    }

    @Test
    fun howFarAFileIs() {
        assertEquals(listOf("Getting the file\u2026", "Getting the file\u2026 45%", "Getting the file\u2026 99%", "Getting the file\u2026"), listOf(progress(0, 1_000), progress(450, 1_000), progress(1_200, 1_000), progress(50, 0)), "never done before it is, and no guess without a size")
    }

    @Test
    fun whenAFileIsWorthAnotherTry() {
        val again = listOf(Fetching.NotStored, Fetching.Failed(Problem.NO_ANSWER, null), Fetching.Failed(Problem.PASSWORD_REFUSED, null), Fetching.Failed(Problem.PASSWORD_LOST, null), Fetching.Gone, Fetching.TooLarge)
        assertEquals(listOf(true, true, false, false, false, false), again.map(::canRepeat), "not with a refused password, nor for one that is not there")
    }
}
