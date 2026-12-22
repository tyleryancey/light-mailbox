package dev.tyler.mailbox.engine.sync

import dev.tyler.mailbox.engine.MailFailure
import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.ScriptedServer
import dev.tyler.mailbox.engine.imap.Credentials
import dev.tyler.mailbox.engine.imap.Targets
import dev.tyler.mailbox.engine.mime.Attached
import dev.tyler.mailbox.engine.net.Deadline
import java.io.Closeable
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MailSyncTest {

    private val now = Instant.parse("2026-03-04T15:00:00Z")
    private val password = "not-a-real-password"
    private val rowItems = "(UID FLAGS INTERNALDATE RFC822.SIZE ENVELOPE)"
    private val trace = ArrayList<String>()

    private fun gmail(vararg greeting: String = arrayOf("* OK hello")) = ScriptedServer(*greeting).on("CAPABILITY", "* CAPABILITY SASL-IR AUTH=PLAIN").signsIn("user@example.com", "MOVE UIDPLUS ESEARCH")
    private fun icloud() = ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hello").signsIn("user", "UIDPLUS ESEARCH")

    private fun auth(name: String) = "AUTHENTICATE PLAIN " + Base64.getEncoder().encodeToString("\u0000$name\u0000$password".toByteArray())
    private fun ScriptedServer.signsIn(name: String, capabilities: String) = on(auth(name)).on("CAPABILITY", "* CAPABILITY $capabilities")
    private fun ScriptedServer.opens(exists: Int, validity: Int = 5, with: String = "EXAMINE") = on("$with INBOX", "* $exists EXISTS", "* OK [UIDVALIDITY $validity] ok")
    private fun ScriptedServer.leaves() = on("LOGOUT", "* BYE bye")

    private fun row(seq: Int, uid: Int, flags: String = "", subject: String = "Hi $uid") =
        "* $seq FETCH (UID $uid FLAGS ($flags) INTERNALDATE \"04-Mar-2026 10:00:00 +0000\" RFC822.SIZE 900 ENVELOPE (NIL \"$subject\" ((\"Ada\" NIL \"ada\" \"example.com\")) NIL NIL NIL NIL NIL NIL NIL))"
    private fun plainPart(size: Int = 5) = "(\"TEXT\" \"PLAIN\" NIL NIL NIL \"7BIT\" $size 1)"
    private fun structure(seq: Int, uid: Int, part: String = plainPart()) = "* $seq FETCH (UID $uid BODYSTRUCTURE $part)"
    private fun body(seq: Int, uid: Int, text: String, section: String = "1") = "* $seq FETCH (UID $uid BODY[$section]<0> {${text.length}}\r\n$text)"

    private fun account(
        provider: Provider = Provider.GMAIL, uidValidity: Long? = 5, listed: List<Long> = emptyList(), haveText: Set<Long> = emptySet(), queue: List<PendingOp> = emptyList(),
        targets: Targets = Targets("[Gmail]/All Mail", "[Gmail]/Trash"), loginName: String? = null,
    ) = AccountState(provider, Credentials("user@example.com", password, loginName), targets, uidValidity, listed, haveText, queue)

    private fun sync(server: ScriptedServer) = MailSync({ _, _ -> server.connection() }, Clock.fixed(now, ZoneOffset.UTC), trace::add)
    private fun deadline() = Deadline(30_000) { _, _ -> Closeable { } }
    private fun op(change: Change, uid: Long, validity: Long = 5) = PendingOp(uid, validity, change, now.minusSeconds(60), now.minusSeconds(60))

    private fun <T> done(outcome: Outcome<T>): T = assertIs<Outcome.Done<T>>(outcome, "done, not ${(outcome as? Outcome.Failed)?.trouble}").value
    private fun failed(outcome: Outcome<*>): Outcome.Failed = assertIs<Outcome.Failed>(outcome, "failed")

    // Check

    /** Only the plain text itself shows that it is mostly links. Then the page beside it is read instead. */
    @Test
    fun aPlainTextOfLinksGivesWayToThePage() {
        val both = "(${plainPart(900)}(\"TEXT\" \"HTML\" NIL NIL NIL \"7BIT\" 9000 90) \"ALTERNATIVE\")"
        val links = "Hats https://example.com/${"a".repeat(90)}\r\n".repeat(3)
        val server = gmail().opens(3)
            .on("FETCH 1:* $rowItems", row(1, 10), row(2, 11), row(3, 12))
            .on("UID FETCH 12,11,10 (BODYSTRUCTURE)", structure(1, 10, both), structure(2, 11, both), structure(3, 12, both))
            .on("UID FETCH 12,11,10 (BODY.PEEK[1]<0.12288>)", body(1, 10, links), body(2, 11, "A letter"), body(3, 12, links))
            .on("UID FETCH 12,10 (BODY.PEEK[2]<0.98304>)", body(1, 10, "<img src=x>", "2"), body(3, 12, "<p>New hats</p>", "2")).leaves()
        val got = done(sync(server).check(account(), deadline()))
        assertEquals("New hats", got.bodies.getValue(12).text, "the page")
        assertEquals("A letter", got.bodies.getValue(11).text, "a letter stays as it was written")
        assertEquals("Hats example.com\nHats example.com\nHats example.com", got.bodies.getValue(10).text, "a page with no words is no better")
        server.finish()
    }

    /** Mail made of pictures that nobody described has its words only in the plain text. */
    @Test
    fun aPageThatSaysLessDoesNotReplaceThePlainText() {
        val both = "(${plainPart(900)}(\"TEXT\" \"HTML\" NIL NIL NIL \"7BIT\" 9000 90) \"ALTERNATIVE\")"
        val said = "Your flight BA123 is cancelled. Call 555-0100 to rebook.\r\n"
        for (page in listOf("<img src=a><img src=b><a href=x>Unsubscribe</a>", "<img src=a> | <img src=b>")) {
            val server = gmail().opens(1).on("FETCH 1:* $rowItems", row(1, 10)).on("UID FETCH 10 (BODYSTRUCTURE)", structure(1, 10, both))
                .on("UID FETCH 10 (BODY.PEEK[1]<0.12288>)", body(1, 10, said + "https://example.com/${"a".repeat(150)}\r\n".repeat(3)))
                .on("UID FETCH 10 (BODY.PEEK[2]<0.98304>)", body(1, 10, page, "2")).leaves()
            assertTrue(done(sync(server).check(account(), deadline())).bodies.getValue(10).text.startsWith(said.trim()), page)
            server.finish()
        }
        val server = gmail().opens(1).on("FETCH 1:* $rowItems", row(1, 10)).on("UID FETCH 10 (BODYSTRUCTURE)", structure(1, 10, both))
            .on("UID FETCH 10 (BODY.PEEK[1]<0.12288>)", body(1, 10, "https://example.com/${"a".repeat(150)}\r\n".repeat(3)))
            .on("UID FETCH 10 (BODY.PEEK[2]<0.98304>)", body(1, 10, "<img src=a> | <img src=b>", "2")).leaves()
        assertEquals("example.com\nexample.com\nexample.com", done(sync(server).check(account(), deadline())).bodies.getValue(10).text, "neither has words, and a bar says less than a site")
    }

    @Test
    fun aWholeCheck() {
        val server = gmail().opens(3)
            .on("FETCH 1:* $rowItems", row(1, 10, "\\Seen"), row(2, 11, "\\Flagged"), row(3, 12))
            .on("UID FETCH 12,11 (BODYSTRUCTURE)", structure(2, 11), structure(3, 12, "(${plainPart()}(\"APPLICATION\" \"PDF\" (\"NAME\" \"a.pdf\") NIL NIL \"BASE64\" 9) \"MIXED\")"))
            .on("UID FETCH 12,11 (BODY.PEEK[1]<0.12288>)", body(3, 12, "hello"), body(2, 11, "there")).leaves()
        val got = done(sync(server).check(account(haveText = setOf(10)), deadline()))
        assertEquals(listOf(12L, 11L, 10L), got.rows.map { it.uid }, "newest first")
        val newest = got.rows.first()
        assertEquals(listOf("Ada", "ada@example.com", "Hi 12"), listOf(newest.sender, newest.address, newest.subject), "as shown")
        assertEquals(listOf(false, false, true), got.rows.map { it.seen }, "read state")
        assertEquals(listOf(false, true, false), got.rows.map { it.flagged }, "flags")
        assertEquals(Instant.parse("2026-03-04T10:00:00Z"), newest.receivedAt, "arrival")
        assertEquals(mapOf(12L to "hello", 11L to "there"), got.bodies.mapValues { it.value.text }, "only the texts not already here")
        assertEquals(1 to BodyState.READY, got.bodies.getValue(12).let { it.files.size to it.state }, "one attachment, never fetched")
        assertEquals(Triple(3L, 5L, true), Triple(got.inboxCount, got.uidValidity, got.isEnd), "the inbox")
        assertFalse(got.reset, "the same mailbox as before")
        assertEquals("user@example.com", got.signedIn.loginName, "the name that worked")
        server.finish()
    }

    @Test
    fun onlyTheNewestTwentyFive() {
        val rows = (216..241).map { row(it, 1_000 + it) }.toTypedArray()
        val server = gmail().opens(240).on("FETCH 216:* $rowItems", *rows.dropLast(1).toTypedArray(), "* 241 EXISTS", rows.last()).leaves()
        val got = done(sync(server).check(account(haveText = (1_216L..1_241L).toSet()), deadline()))
        assertEquals((1_241L downTo 1_217L).toList(), got.rows.map { it.uid }, "25, though 26 came")
        assertEquals(241L to false, got.inboxCount to got.isEnd, "the new count")
    }

    @Test
    fun newsAboutOtherMessagesIsNotARow() {
        val server = gmail().opens(30).on(
            "FETCH 6:* $rowItems", "* 2 FETCH (UID 2 FLAGS (\\Seen))", *(6..30).map { row(it, it) }.toTypedArray(), "* 30 FETCH (UID 30 FLAGS (\\Seen))", "* 29 FETCH (FLAGS (\\Seen))",
        ).leaves()
        val got = done(sync(server).check(account(haveText = (1L..30L).toSet()), deadline()))
        assertEquals((30L downTo 6L).toList(), got.rows.map { it.uid }, "each once")
        assertEquals("Hi 30" to true, got.rows.first().let { it.subject to it.seen }, "with the later flags and the earlier subject")
    }

    @Test
    fun anEmptyInbox() {
        val got = done(sync(gmail().opens(0).leaves()).check(account(), deadline()))
        assertEquals(Triple(emptyList<MessageRow>(), 0L, true), Triple(got.rows, got.inboxCount, got.isEnd), "nothing asked, nothing listed")
    }

    @Test
    fun oneRowTooLargeCostsThatRowOnly() {
        val server = gmail().opens(3).on("FETCH 1:* $rowItems", row(1, 10), row(2, 11, subject = "x".repeat(80_000)), row(3, 12)).leaves()
        val got = done(sync(server).check(account(haveText = setOf(10, 11, 12)), deadline()))
        assertEquals(listOf(true, false, true), got.rows.map { it.readable }, "the middle one")
        assertEquals(11, got.rows[1].uid, "still known by its number")
    }

    @Test
    fun oneCommandForEachSectionAndSize() {
        val html = "(\"TEXT\" \"HTML\" NIL NIL NIL \"7BIT\" 9 1)"
        val server = gmail().opens(5).on("FETCH 1:* $rowItems", *(1..5).map { row(it, it) }.toTypedArray())
            .on("UID FETCH 5,4,3,2,1 (BODYSTRUCTURE)", structure(1, 1), structure(2, 2, html), structure(3, 3, "((${plainPart()}$html \"ALTERNATIVE\") \"MIXED\")"), structure(4, 4), structure(5, 5, "(\"IMAGE\" \"PNG\" NIL NIL NIL \"BASE64\" 9)"))
            .on("UID FETCH 4,1 (BODY.PEEK[1]<0.12288>)", body(1, 1, "one"), body(4, 4, "four"))
            .on("UID FETCH 3 (BODY.PEEK[1.1]<0.12288>)", body(3, 3, "three", "1.1"))
            .on("UID FETCH 2 (BODY.PEEK[1]<0.98304>)", body(2, 2, "<p>two</p>")).leaves()
        val got = done(sync(server).check(account(), deadline()))
        assertEquals(mapOf(1L to "one", 2L to "two", 3L to "three", 4L to "four", 5L to ""), got.bodies.mapValues { it.value.text }.toSortedMap(), "each its own")
        assertEquals(BodyState.NONE, got.bodies.getValue(5).state, "a picture is no text")
        server.finish()
    }

    @Test
    fun aTextThatDoesNotComeCostsThatTextOnly() {
        val server = gmail().opens(4).on("FETCH 1:* $rowItems", *(1..4).map { row(it, it) }.toTypedArray())
            .on("UID FETCH 4,3,2,1 (BODYSTRUCTURE)", structure(1, 1), structure(2, 2, "(\"TEXT\")"), structure(3, 3), "TAG NO some were not available")
            .on("UID FETCH 3,1 (BODY.PEEK[1]<0.12288>)", body(1, 1, "one"), "TAG NO 3 cannot be read").leaves()
        val got = done(sync(server).check(account(), deadline()))
        assertEquals(mapOf(1L to BodyState.READY, 2L to BodyState.UNREADABLE, 3L to BodyState.UNREADABLE, 4L to BodyState.UNREADABLE), got.bodies.mapValues { it.value.state }.toSortedMap(), "one came")
        assertEquals(4, got.rows.size, "and every row is listed")
    }

    @Test
    fun mailThatSaysNothingInTextIsNotReady() {
        val html = "(\"TEXT\" \"HTML\" NIL NIL NIL \"7BIT\" 9 1)"
        val server = gmail().opens(2).on("FETCH 1:* $rowItems", row(1, 1), row(2, 2))
            .on("UID FETCH 2,1 (BODYSTRUCTURE)", structure(1, 1), structure(2, 2, html))
            .on("UID FETCH 2 (BODY.PEEK[1]<0.98304>)", body(2, 2, "<img src=x>"))
            .on("UID FETCH 1 (BODY.PEEK[1]<0.12288>)", body(1, 1, "  ")).leaves()
        val got = done(sync(server).check(account(), deadline()))
        assertEquals(listOf(BodyState.NONE, BodyState.NONE), listOf(1L, 2L).map { got.bodies.getValue(it).state }, "blank, and one picture")
    }

    @Test
    fun aRebuiltMailboxDropsEverythingKnown() {
        val server = gmail().opens(1, validity = 6, with = "SELECT").on("FETCH 1:* $rowItems", row(1, 10))
            .on("UID FETCH 10 (BODYSTRUCTURE)", structure(1, 10)).on("UID FETCH 10 (BODY.PEEK[1]<0.12288>)", body(1, 10, "new")).leaves()
        val got = done(sync(server).check(account(haveText = setOf(10), queue = listOf(op(Change.TRASH, 10))), deadline()))
        assertTrue(got.reset, "told to drop what was stored")
        assertEquals("new", got.bodies.getValue(10).text, "the same number is another message now")
        assertEquals(emptyList(), got.settled, "and the change to the old one was not sent")
        server.finish()
    }

    // Queued changes

    @Test
    fun changesGoFirstAndOnlyThoseThatAreDue() {
        val held = PendingOp(12, 5, Change.TRASH, now.minusSeconds(3), now.plusSeconds(5))
        val server = gmail().opens(3, with = "SELECT")
            .on("UID STORE 10 -FLAGS.SILENT (\\Seen)").on("UID STORE 10 +FLAGS.SILENT (\\Flagged)").on("UID STORE 11 -FLAGS.SILENT (\\Flagged)").on("UID STORE 11 +FLAGS.SILENT (\\Seen)")
            .on("UID MOVE 11 \"[Gmail]/All Mail\"", "* OK [COPYUID 1 11 3] ok", "* 2 EXPUNGE")
            .on("FETCH 1:* $rowItems", row(1, 10), row(2, 12)).leaves()
        val due = listOf(op(Change.MARK_UNREAD, 10), op(Change.FLAG, 10), op(Change.UNFLAG, 11), op(Change.MARK_READ, 11), op(Change.ARCHIVE, 11))
        val got = done(sync(server).check(account(haveText = setOf(10, 12), queue = due + held), deadline()))
        assertEquals(due, got.settled.map { it.op }, "sent in order, without the held one")
        assertTrue(got.settled.all { it.refusal == null }, "all done")
        assertEquals(2, got.inboxCount, "the count follows the move")
        server.finish()
    }

    @Test
    fun aRefusedChangeIsDroppedAndTheRestGoOn() {
        val server = icloud().opens(3, with = "SELECT").on("UID STORE 10 -FLAGS.SILENT (\\Deleted)").on("UID COPY 10 \"Archive\"", "TAG NO [OVERQUOTA] The mailbox is full").on("UID STORE 11 +FLAGS.SILENT (\\Seen)").leaves()
        val targets = Targets("Archive", "Deleted Messages")
        val got = done(sync(server).flush(account(Provider.ICLOUD, queue = listOf(op(Change.ARCHIVE, 10), op(Change.MARK_READ, 11)), targets = targets), deadline()))
        assertEquals(listOf("The mailbox is full", null), got.settled.map { it.refusal }, "said once")
        server.finish()
    }

    @Test
    fun bothMovesWithoutMove() {
        val server = icloud().opens(3, with = "SELECT")
        for ((uid, target) in listOf(10 to "Archive", 11 to "Deleted Messages")) {
            server.on("UID STORE $uid -FLAGS.SILENT (\\Deleted)").on("UID COPY $uid \"$target\"", "TAG OK [COPYUID 1 $uid 3] done").on("UID STORE $uid +FLAGS.SILENT (\\Deleted)").on("UID EXPUNGE $uid", "* 1 EXPUNGE")
        }
        server.leaves()
        done(sync(server).flush(account(Provider.ICLOUD, queue = listOf(op(Change.ARCHIVE, 10), op(Change.TRASH, 11)), targets = Targets("Archive", "Deleted Messages")), deadline()))
        server.finish()
    }

    /** Looking for the first copy would mean opening Archive, which this tool never does. */
    @Test
    fun aLineLostAfterTheCopyMeansASecondCopyNextTime() {
        val state = account(Provider.ICLOUD, queue = listOf(op(Change.MARK_READ, 9), op(Change.ARCHIVE, 10)), targets = Targets("Archive", "Deleted Messages"))
        val lost = icloud().opens(3, with = "SELECT").on("UID STORE 9 +FLAGS.SILENT (\\Seen)").on("UID STORE 10 -FLAGS.SILENT (\\Deleted)").on("UID COPY 10 \"Archive\"", "TAG OK [COPYUID 1 10 3] done").on("UID STORE 10 +FLAGS.SILENT (\\Deleted)", "DROP")
        val failure = failed(sync(lost).flush(state, deadline()))
        assertEquals(Trouble.NoAnswer, failure.trouble, "the line dropped")
        assertEquals(listOf(9L), failure.settled.map { it.op.uid }, "the one that is certain need not be sent again")
        val again = icloud().opens(3, with = "SELECT").on("UID STORE 10 -FLAGS.SILENT (\\Deleted)").on("UID COPY 10 \"Archive\"", "TAG OK [COPYUID 1 10 4] done").on("UID STORE 10 +FLAGS.SILENT (\\Deleted)").on("UID EXPUNGE 10", "* 1 EXPUNGE").leaves()
        assertEquals(1, done(sync(again).flush(account(Provider.ICLOUD, queue = listOf(op(Change.ARCHIVE, 10)), targets = Targets("Archive", "Deleted Messages")), deadline())).settled.size, "copied again and finished")
        again.finish()
    }

    @Test
    fun aRepeatedChangeSucceedsAndDoesNothing() {
        val server = icloud().opens(3, with = "SELECT").on("UID STORE 10 -FLAGS.SILENT (\\Deleted)").on("UID COPY 10 \"Archive\"", "TAG OK nothing to copy").on("UID STORE 11 +FLAGS.SILENT (\\Seen)").leaves()
        val got = done(sync(server).flush(account(Provider.ICLOUD, queue = listOf(op(Change.ARCHIVE, 10), op(Change.MARK_READ, 11)), targets = Targets("Archive", "Deleted Messages")), deadline()))
        assertTrue(got.settled.all { it.refusal == null }, "both count as done")
    }

    @Test
    fun aMoveWithNowhereToGoIsRefusedHere() {
        val server = gmail().on("LIST \"\" \"*\"", "* LIST (\\All) \"/\" All").opens(3, with = "SELECT").leaves()
        val got = done(sync(server).flush(account(queue = listOf(op(Change.TRASH, 10)), targets = Targets("All", null)), deadline()))
        assertEquals(listOf(""), got.settled.map { it.refusal }, "nothing was sent for it")
        assertTrue(got.signedIn.canArchive && !got.signedIn.canTrash, "and it is no longer offered")
    }

    @Test
    fun aChangeFromAnOlderMailboxIsNeverSent() {
        val got = done(sync(gmail().opens(3, with = "SELECT").leaves()).flush(account(queue = listOf(op(Change.TRASH, 10, validity = 4))), deadline()))
        assertEquals(1, got.settled.size, "dropped, not kept for ever")
    }

    // Load 25 more

    @Test
    fun loadsTheBlockBelow() {
        val listed = (4_325L downTo 4_301L).toList()
        val server = gmail().opens(240).on("UID SEARCH RETURN (COUNT) UID 4301:4294967295", "* ESEARCH (TAG \"TAG\") UID COUNT 28")
            .on("FETCH 188:212 $rowItems", "* 100 FETCH (UID 4100 FLAGS (\\Seen))", *(188..212).map { row(it, 4_000 + it) }.toTypedArray(), "* 241 EXISTS")
            .on("UID FETCH ${(4_212 downTo 4_188).joinToString(",")} (BODYSTRUCTURE)", *(188..212).map { structure(it, 4_000 + it, "(\"IMAGE\" \"PNG\" NIL NIL NIL \"BASE64\" 9)") }.toTypedArray()).leaves()
        val got = done(sync(server).loadMore(account(listed = listed), deadline()))
        assertEquals((4_212L downTo 4_188L).toList(), got.rows.map { it.uid }, "older ones only")
        assertFalse(got.isEnd, "there are more")
        server.finish()
    }

    @Test
    fun loadsTheLastFew() {
        val server = gmail().opens(32).on("UID SEARCH RETURN (COUNT) UID 101:4294967295", "* ESEARCH (TAG \"TAG\") UID COUNT 30").on("FETCH 1:2 $rowItems", row(1, 7), row(2, 8), row(2, 500)).leaves()
        val got = done(sync(server).loadMore(account(listed = (130L downTo 101L).toList(), haveText = setOf(7, 8)), deadline()))
        assertEquals(listOf(8L, 7L) to true, got.rows.map { it.uid } to got.isEnd, "two, nothing newer than the list, and the end")
        val none = gmail().opens(25).on("UID SEARCH RETURN (COUNT) UID 101:4294967295", "* ESEARCH (TAG \"TAG\") UID COUNT 25").leaves()
        assertTrue(done(sync(none).loadMore(account(listed = (125L downTo 101L).toList()), deadline())).isEnd, "nothing older, nothing asked")
    }

    @Test
    fun loadingFromARebuiltMailboxBringsNothing() {
        val got = done(sync(gmail().opens(240, validity = 6).leaves()).loadMore(account(listed = listOf(9)), deadline()))
        assertEquals(true to 0, got.reset to got.rows.size, "the old list is void, and new mail comes only with a check")
    }

    @Test
    fun loadingAtTheLimitOrFromNothingConnectsToNothing() {
        val sync = MailSync({ _, _ -> error("no connection may be made") }, Clock.fixed(now, ZoneOffset.UTC))
        for (listed in listOf((1L..100L).toList(), emptyList())) assertIs<Outcome.NothingToDo>(sync.loadMore(account(listed = listed), deadline()), "${listed.size} listed")
        val held = PendingOp(12, 5, Change.TRASH, now, now.plusSeconds(8))
        assertIs<Outcome.NothingToDo>(sync.flush(account(queue = listOf(held)), deadline()), "a flush with nothing due")
    }

    // Adding an account

    @Test
    fun aSignInCheckOpensNoMailbox() {
        val server = icloud().on("LIST \"\" \"*\"", "* LIST () \"/\" Archive", "* LIST (\\Trash) \"/\" \"Deleted Messages\"").leaves()
        val got = done(sync(server).checkSignIn(Provider.ICLOUD, Credentials("user@example.com", password), deadline()))
        assertEquals(listOf("user", Targets("Archive", "Deleted Messages"), true, true), listOf(got.loginName, got.targets, got.canArchive, got.canTrash), "what to store")
        server.finish()
    }

    // Trouble

    @Test
    fun aRefusedSignIn() {
        fun refusal(line: String) = failed(sync(ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").on(auth("user@example.com"), line)).check(account(), deadline())).trouble
        assertEquals(Trouble.PasswordRefused, refusal("TAG NO [AUTHENTICATIONFAILED] Invalid credentials"), "a wrong password")
        assertEquals(Trouble.Said("Too many logins"), refusal("TAG NO Too many\u0007 logins"), "anything else is the server's to explain")
        assertEquals(Trouble.Said("Log in on the web"), refusal("TAG NO [ALERT] Log in on the web"), "an alert")
        assertEquals(Trouble.NoAnswer, refusal("TAG NO"), "no words")
        for (echo in listOf(password, auth("user@example.com").substringAfterLast(' '))) assertEquals(Trouble.NoAnswer, refusal("TAG BAD unexpected $echo"), "words that repeat the password are not shown")
        assertFalse(trace.any { password in it }, "nor traced")
    }

    @Test
    fun whatTheServerWantsSaid() {
        val server = ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").on(auth("user@example.com"), "* OK [ALERT] Storage is nearly full").on("CAPABILITY", "* CAPABILITY MOVE").opens(0).leaves()
        assertEquals("Storage is nearly full", done(sync(server).check(account(), deadline())).signedIn.alert, "passed on")
        val bye = ScriptedServer("* BYE [ALERT] Down until noon")
        assertEquals(Trouble.Said("Down until noon"), failed(sync(bye).check(account(), deadline())).trouble, "with a goodbye too")
    }

    @Test
    fun aLineThatEndsAnywhereStoresNothing() {
        val texts = "UID FETCH 1 (BODY.PEEK[1]<0.12288>)"
        fun upTo(last: String, vararg reply: String): ScriptedServer {
            val server = gmail().opens(1).on("FETCH 1:* $rowItems", row(1, 1))
            if (last == texts) server.on("UID FETCH 1 (BODYSTRUCTURE)", structure(1, 1))
            return server.on(last, *reply)
        }
        for (server in listOf(
            upTo("UID FETCH 1 (BODYSTRUCTURE)", "DROP"), upTo(texts, "* BYE shutting down"), upTo(texts, "* 1 FETCH (UID 1 BODY[1]<0> {50}\r\nhalf", "DROP"), gmail().on("EXAMINE INBOX", "DROP"),
        )) {
            assertEquals(Trouble.NoAnswer, failed(sync(server).check(account(), deadline())).trouble, "no answer")
            assertTrue(server.closed, "and the line is closed")
        }
    }

    @Test
    fun eachFailureHasItsSentence() {
        fun trouble(failure: MailFailure, deadline: Deadline = deadline()) =
            failed(MailSync({ _, _ -> throw failure }, Clock.fixed(now, ZoneOffset.UTC)).check(account(), deadline)).trouble
        assertEquals(Trouble.NoConnection, trouble(MailFailure.NoConnection(null)), "no network")
        assertEquals(Trouble.NotSecure, trouble(MailFailure.TlsRefused("x")), "no TLS")
        assertEquals(Trouble.NoAnswer, trouble(MailFailure.TimedOut()), "too slow")
        assertEquals(Trouble.Unreadable, trouble(MailFailure.Unreadable("x")), "gibberish")
        var ring = {}
        val out = Deadline(1) { _, action -> ring = action; Closeable { } }.also { ring() }
        assertEquals(Trouble.NoAnswer, trouble(MailFailure.NoConnection(null), out), "whatever broke first, the time was up")
        assertEquals(Trouble.Unreadable, failed(sync(gmail().on("EXAMINE INBOX", "what?")).check(account(), deadline())).trouble, "a server that stops making sense")
        assertEquals(Trouble.Said("no INBOX today"), failed(sync(gmail().on("EXAMINE INBOX", "TAG NO no INBOX today")).check(account(), deadline())).trouble, "a step refused")
        assertNull(failed(sync(gmail().on("EXAMINE INBOX", "TAG NO x")).check(account(), deadline())).settled.firstOrNull(), "nothing was changed")
    }

    @Test
    fun lineAfterLineForEverEndsUnread() {
        val server = gmail().on("EXAMINE INBOX", *Array(60_000) { "* 1 EXISTS" })
        assertEquals(Trouble.Unreadable, failed(sync(server).check(account(), deadline())).trouble, "given up on")
    }

    // Found in review

    /** UNDO at six seconds was allowed. The session had begun before it, with the queue as it was then. */
    @Test
    fun aMoveNotYetDueWhenTheSessionBeganIsNeverSentInIt() {
        var time = now
        val moving = object : Clock() {
            override fun instant() = time
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId) = this
        }
        val queue = listOf(PendingOp(12, 5, Change.TRASH, now.minusSeconds(1), now.plusSeconds(7)), op(Change.FLAG, 11))
        val server = gmail().opens(3, with = "SELECT").on("UID STORE 11 +FLAGS.SILENT (\\Flagged)").leaves()
        val sync = MailSync({ _, _ -> time = now.plusSeconds(20); server.connection() }, moving)
        assertEquals(listOf(11L), done(sync.flush(account(queue = queue), deadline())).settled.map { it.op.uid }, "the flag alone")
        server.finish()
    }

    @Test
    fun aListOfMailboxesThatDoesNotComeChangesNothingKnown() {
        val queue = listOf(op(Change.ARCHIVE, 10), op(Change.TRASH, 11))
        val server = gmail().on("LIST \"\" \"*\"", "TAG NO [UNAVAILABLE] later").opens(3, with = "SELECT").on("UID MOVE 10 \"All\"").leaves()
        val got = done(sync(server).flush(account(queue = queue, targets = Targets("All", null)), deadline()))
        assertEquals(listOf(10L), got.settled.map { it.op.uid }, "the one with a target goes, the other waits")
        assertEquals(Targets("All", null) to true, got.signedIn.targets to got.signedIn.canArchive, "what was known still is")
    }

    @Test
    fun aRenamedTargetIsLookedForAgain() {
        val list = "LIST \"\" \"*\""
        val renamed = gmail().opens(3, with = "SELECT").on("UID MOVE 10 \"[Gmail]/Trash\"", "TAG NO [TRYCREATE] no such mailbox")
            .on(list, "* LIST (\\All) \"/\" \"[Gmail]/All Mail\"", "* LIST (\\Trash) \"/\" \"[Gmail]/Bin\"").on("UID MOVE 10 \"[Gmail]/Bin\"").leaves()
        val got = done(sync(renamed).flush(account(queue = listOf(op(Change.TRASH, 10))), deadline()))
        assertEquals(listOf(null) to "[Gmail]/Bin", got.settled.map { it.refusal } to got.signedIn.targets.trash, "found and used")
        val gone = gmail().opens(3, with = "SELECT").on("UID MOVE 10 \"[Gmail]/Trash\"", "TAG NO [TRYCREATE] no such mailbox").on(list, "* LIST (\\All) \"/\" \"[Gmail]/All Mail\"").leaves()
        val without = done(sync(gone).flush(account(queue = listOf(op(Change.TRASH, 10))), deadline()))
        assertEquals(listOf("no such mailbox") to false, without.settled.map { it.refusal } to without.signedIn.canTrash, "said once, and no longer offered")
    }

    @Test
    fun rowsThatCameAreListedThoughTheServerSaysNo() {
        val server = gmail().opens(3).on("FETCH 1:* $rowItems", row(1, 10), row(3, 12), "TAG NO [EXPUNGEISSUED] some are gone").leaves()
        assertEquals(listOf(12L, 10L), done(sync(server).check(account(haveText = setOf(10, 12)), deadline())).rows.map { it.uid }, "two of three")
        val none = gmail().opens(3).on("FETCH 1:* $rowItems", "TAG NO not now")
        assertEquals(Trouble.Said("not now"), failed(sync(none).check(account(), deadline())).trouble, "but none at all is a failure")
    }

    @Test
    fun newsAboutAnOlderMessageIsNotARowEvenInAShortList() {
        val server = gmail().opens(240).on("FETCH 216:* $rowItems", "* 100 FETCH (UID 4100 FLAGS (\\Seen))", row(230, 4_230), row(240, 4_240), "TAG NO some are gone").leaves()
        assertEquals(listOf(4_240L, 4_230L), done(sync(server).check(account(haveText = setOf(4_100, 4_230, 4_240)), deadline())).rows.map { it.uid }, "only messages asked for")
    }

    @Test
    fun moreRowsThanAskedForAreNotKept() {
        val rows = (0..60).map { row(188 + it % 25, 4_000 + it) }.toTypedArray()
        val server = gmail().opens(240).on("UID SEARCH RETURN (COUNT) UID 4301:4294967295", "* ESEARCH (TAG \"TAG\") UID COUNT 28").on("FETCH 188:212 $rowItems", *rows).leaves()
        val got = done(sync(server).loadMore(account(listed = (4_325L downTo 4_301L).toList(), haveText = (4_000L..4_100L).toSet()), deadline()))
        assertEquals(25, got.rows.size, "a server that sends 61 for 25")
    }

    @Test
    fun aPieceOfThePasswordIsNotShownEither() {
        fun refusal(line: String) = failed(sync(ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").on(auth("user@example.com"), line)).check(account(), deadline())).trouble
        val token = auth("user@example.com").substringAfterLast(' ')
        for (piece in listOf(token.dropLast(4), token.drop(9), token.takeLast(12), password.drop(3), password.dropLast(5)))
            assertEquals(Trouble.NoAnswer, refusal("TAG NO line too long near $piece"), piece)
        assertEquals(Trouble.NoAnswer, refusal("TAG BAD syntax error at 37"), "nor anything said about a command that held it")
    }

    @Test
    fun whatIsOfferedFollowsTheServer() {
        val server = ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").signsIn("user@example.com", "UIDPLUS ESEARCH").leaves()
        val got = done(sync(server).checkSignIn(Provider.GMAIL, Credentials("user@example.com", password), deadline()))
        assertFalse(got.canArchive || got.canTrash, "Gmail without MOVE")
        val known = ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").signsIn("user@example.com", "UIDPLUS ESEARCH").opens(0).leaves()
        assertFalse(done(sync(known).check(account(), deadline())).signedIn.canArchive, "even with a target from before")
    }

    @Test
    fun theEndIsExact() {
        for ((exists, end) in listOf(25 to true, 26 to false)) {
            val first = maxOf(1, exists - 24)
            val server = gmail().opens(exists).on("FETCH $first:* $rowItems", *(first..exists).map { row(it, it) }.toTypedArray()).leaves()
            // Listed to 75 before: a check starts again from the newest 25.
            val got = done(sync(server).check(account(listed = (1L..75L).toList(), haveText = (1L..30L).toSet()), deadline()))
            assertEquals(25 to end, got.rows.size to got.isEnd, "$exists messages")
        }
    }

    @Test
    fun olderMailWithoutTheShortCount() {
        val server = ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").signsIn("user@example.com", "MOVE").opens(4)
            .on("UID SEARCH UID 30:4294967295", "* SEARCH 30 31").on("FETCH 1:2 $rowItems", row(1, 7), row(2, 8)).leaves()
        assertEquals(listOf(8L, 7L), done(sync(server).loadMore(account(listed = listOf(31, 30), haveText = setOf(7, 8)), deadline())).rows.map { it.uid }, "numbers, counted here")
        val removed = gmail().opens(2).on("UID SEARCH RETURN (COUNT) UID 30:4294967295", "* ESEARCH (TAG \"TAG\") UID COUNT 0").on("FETCH 1:2 $rowItems", row(1, 7), row(2, 8)).leaves()
        assertEquals(listOf(8L, 7L), done(sync(removed).loadMore(account(listed = listOf(31, 30), haveText = setOf(7, 8)), deadline())).rows.map { it.uid }, "every listed one was removed elsewhere")
    }

    @Test
    fun anAlertInTheGreetingIsPassedOn() {
        val server = ScriptedServer("* OK [ALERT] Maintenance at noon").on("CAPABILITY", "* CAPABILITY SASL-IR AUTH=PLAIN").signsIn("user@example.com", "MOVE").opens(0).leaves()
        assertEquals("Maintenance at noon", done(sync(server).check(account(), deadline())).signedIn.alert, "as sent")
    }

    // Files

    private val photo = Attached("2", "a.jpg", "image/jpeg", "base64", encodedSize = 131_076)
    private val small = Attached("2", "a.txt", "text/plain", "base64", encodedSize = 4)
    private fun piece(from: Int, text: String) = "* 1 FETCH (UID 12 BODY[2]<$from> {${text.length}}\r\n$text)"
    private fun pieceOf(from: Int) = "UID FETCH 12 (BODY.PEEK[2]<$from.131072>)"

    private fun fetched(server: ScriptedServer, file: Attached = photo, state: AccountState = account()): Pair<Outcome<Fetched>, ByteArray> {
        val out = java.io.ByteArrayOutputStream()
        return sync(server).fetch(state, 12, file, deadline()) { out.write(it) } to out.toByteArray()
    }

    @Test
    fun aFileComesInPieces() {
        val server = gmail().opens(3).on(pieceOf(0), piece(0, "AAAA".repeat(32_768))).on(pieceOf(131_072), piece(131_072, "QUJD")).leaves()
        val (outcome, bytes) = fetched(server)
        assertEquals(Fetched.WHOLE, done(outcome), "all of it")
        assertEquals(98_307 to "ABC", bytes.size to String(bytes.copyOfRange(98_304, 98_307)), "decoded and in order")
        server.finish()
    }

    @Test
    fun aFileThatEndsWithAPiece() {
        val exact = Attached("2", "a.jpg", "image/jpeg", "base64", encodedSize = 131_072)
        for (last in listOf(arrayOf(piece(131_072, "")), arrayOf("* 1 FETCH (UID 12 BODY[2]<131072> NIL)"), emptyArray())) {
            val server = gmail().opens(3).on(pieceOf(0), piece(0, "AAAA".repeat(32_768))).on(pieceOf(131_072), *last).leaves()
            assertEquals(Fetched.WHOLE, done(fetched(server, exact).first), "ended by ${last.toList()}")
            server.finish()
        }
    }

    /** A phone that fills up half way must not leave the line open. */
    @Test
    fun aFileThatCannotBeKept() {
        val server = gmail().opens(3).on(pieceOf(0), piece(0, "QUJD"))
        assertFailsWith<java.io.IOException>("told to whoever keeps it") { sync(server).fetch(account(), 12, photo, deadline()) { throw java.io.IOException("full") } }
        server.finish()
    }

    /** The size it was said to have can be wrong, so a short piece is only believed once nothing follows it. */
    @Test
    fun aShortPieceIsNotAlwaysTheLast() {
        val file = Attached("2", "a.jpg", "image/jpeg", "base64", encodedSize = 9_000)
        val (outcome, bytes) = fetched(gmail().opens(3).on(pieceOf(0), piece(0, "QUJD")).on(pieceOf(4), piece(4, "REVG")).on(pieceOf(8), piece(8, "")).leaves(), file)
        assertEquals(Fetched.WHOLE to "ABCDEF", done(outcome) to String(bytes), "both pieces")
        assertEquals(Fetched.WHOLE, done(fetched(gmail().opens(3).on(pieceOf(0), piece(0, "QUJD")).on(pieceOf(4)).leaves(), file).first), "and no answer is an end too")
    }

    /** Looking at a file sends nothing: the inbox is opened read-only, and what waits goes on waiting. */
    @Test
    fun fetchingAFileChangesNothing() {
        val server = gmail().opens(3, with = "EXAMINE").on(pieceOf(0), piece(0, "QUJD")).leaves()
        val (outcome, bytes) = fetched(server, small, state = account(queue = listOf(op(Change.TRASH, 12))))
        assertEquals(Fetched.WHOLE to "ABC", done(outcome) to String(bytes), "the file")
        server.finish()
    }

    @Test
    fun aFileThatIsNotThere() {
        assertEquals(Fetched.GONE, done(fetched(gmail().opens(3).on(pieceOf(0)).leaves()).first), "the message was moved")
        assertEquals(Fetched.GONE, done(fetched(gmail().opens(3, validity = 6).leaves()).first), "the number means another message now")
        val short = gmail().opens(3).on(pieceOf(0), piece(0, "AAAA".repeat(32_768))).on(pieceOf(131_072)).leaves()
        assertEquals(Fetched.GONE, done(fetched(short).first), "moved half way")
    }

    /** Two signs at the end mean one only when it is known that nothing follows. */
    @Test
    fun aFileEndsWithWhatWasHeldBack() {
        val text = Attached("2", "a.txt", "text/plain", "quoted-printable", encodedSize = 3)
        val (outcome, bytes) = fetched(gmail().opens(3).on(pieceOf(0), piece(0, "a==")).leaves(), text)
        assertEquals(Fetched.WHOLE to "a=", done(outcome) to String(bytes), "to the last letter")
    }

    /** It would take no room, and all the time there is. */
    @Test
    fun aFileOfNothingEnds() {
        val server = gmail().opens(3)
        val noise = "!".repeat(131_072)
        for (i in 0..Limits.FILE_BYTES * 4 / 131_072) server.on(pieceOf(i * 131_072), piece(i * 131_072, noise))
        assertEquals(Fetched.TOO_LARGE, done(fetched(server.leaves()).first), "though nothing of it was kept")
        server.finish()
    }

    @Test
    fun aFileThatIsNotAsItWasDescribed() {
        assertEquals(Trouble.Unreadable, failed(fetched(gmail().opens(3).on(pieceOf(0), piece(0, "A".repeat(131_073)))).first).trouble, "more than was asked for")
        val wrong = gmail().opens(3).on(pieceOf(0), piece(7, "QUJD"))
        assertEquals(Trouble.Unreadable, failed(fetched(wrong).first).trouble, "a piece from another place")
        val server = gmail().opens(3)
        val pieces = Limits.FILE_BYTES / (131_072 / 4 * 3) + 1
        for (i in 0 until pieces) server.on(pieceOf(i * 131_072), piece(i * 131_072, "AAAA".repeat(32_768)))
        val (outcome, bytes) = fetched(server.leaves())
        assertEquals(Fetched.TOO_LARGE, done(outcome), "it goes on for ever")
        assertTrue(bytes.size <= Limits.FILE_BYTES, "no more than the limit is kept")
        server.finish()
    }
}
