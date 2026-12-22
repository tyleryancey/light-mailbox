package dev.tyler.mailbox.data

import dev.tyler.mailbox.engine.MailFailure
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.ScriptedServer
import dev.tyler.mailbox.engine.net.Connection
import dev.tyler.mailbox.engine.sync.BodyState
import dev.tyler.mailbox.engine.sync.Change
import dev.tyler.mailbox.engine.sync.PendingOp
import java.security.ProviderException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** The repository with everything real but the server, the clock, the key and, on a desktop, the database. */
open class MailRepositoryTest {

    protected open fun newStore(): MailStore = FakeStore()

    private val password = "not-a-real-password"
    private val rowItems = "(UID FLAGS INTERNALDATE RFC822.SIZE ENVELOPE)"

    private class Now(var at: Instant = Instant.parse("2026-03-04T15:00:00Z")) : Clock() {
        override fun instant() = at
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId) = this
        fun pass(seconds: Long) { at = at.plusSeconds(seconds) }
    }

    private class Key(var key: SecretKey? = null) : SecretKeys {
        override fun existing() = key
        var isBroken = false
        override fun create(): SecretKey = if (isBroken) throw ProviderException("no key store") else KeyGenerator.getInstance("AES").run { init(256); generateKey() }.also { key = it }
    }

    /** Each dial takes the next server. A test that dials once too often fails with "no connection". */
    private inner class World {
        val clock = Now()
        val key = Key()
        val store = newStore()
        val servers = ArrayDeque<() -> Connection>()
        val dialled = ArrayList<Provider>()
        val timers = ArrayList<Pair<Long, CompletableDeferred<Unit>>>()
        val repository = MailRepository(
            store, SecretStore(key), { provider, _ -> dialled.add(provider); (servers.removeFirstOrNull() ?: throw MailFailure.NoConnection(null))() },
            clock, CoroutineScope(Dispatchers.Unconfined), EmptyCoroutineContext, { ms -> CompletableDeferred<Unit>().also { timers.add(ms to it) }.await() },
        )

        fun next(server: ScriptedServer) = server.also { servers.add(it::connection) }
        suspend fun box(id: Long): Mailbox = assertNotNull(store.read(id), "account $id")

        suspend fun account(name: String = "user@example.com"): Long {
            next(gmail(name).on("LIST \"\" \"*\"", "* LIST (\\All) \"/\" All", "* LIST (\\Trash) \"/\" Bin").leaves())
            return assertIs<AddResult.Added>(repository.add(Provider.GMAIL, name, password), "added").id
        }

        /** An account with messages 10 to 12 listed, the newest unread. */
        suspend fun checked(): Long = account().also { id ->
            next(gmail().opens(3).lists(3, 10..12).texts(12L downTo 10L).leaves())
            repository.check()
            assertNull(box(id).account.problem, "checked")
            dialled.clear()
        }
    }

    private fun world(test: suspend World.() -> Unit) = runBlocking { World().test() }

    private fun auth(name: String) = "AUTHENTICATE PLAIN " + Base64.getEncoder().encodeToString("\u0000$name\u0000$password".toByteArray())
    private fun gmail(name: String = "user@example.com") = ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").on(auth(name)).on("CAPABILITY", "* CAPABILITY MOVE ESEARCH")
    private fun ScriptedServer.opens(exists: Int, with: String = "EXAMINE", validity: Int = 5) = on("$with INBOX", "* $exists EXISTS", "* OK [UIDVALIDITY $validity] ok")
    private fun row(seq: Int, uid: Int, flags: String = if (uid == 12) "" else "\\Seen") =
        "* $seq FETCH (UID $uid FLAGS ($flags) INTERNALDATE \"04-Mar-2026 10:00:00 +0000\" RFC822.SIZE 900 ENVELOPE (NIL \"Hi $uid\" ((\"Ada\" NIL \"ada\" \"example.com\")) NIL NIL NIL NIL NIL NIL NIL))"
    private fun ScriptedServer.lists(exists: Int, uids: IntRange) =
        on("FETCH ${maxOf(1, exists - 24)}:* $rowItems", *uids.mapIndexed { i, uid -> row(exists - uids.count() + 1 + i, uid) }.toTypedArray())
    private fun ScriptedServer.texts(uids: LongProgression): ScriptedServer {
        val set = uids.joinToString(",")
        return on("UID FETCH $set (BODYSTRUCTURE)", *uids.map { "* 1 FETCH (UID $it BODYSTRUCTURE (\"TEXT\" \"PLAIN\" NIL NIL NIL \"7BIT\" 7 1))" }.toTypedArray())
            .on("UID FETCH $set (BODY.PEEK[1]<0.12288>)", *uids.map { "* 1 FETCH (UID $it BODY[1]<0> \"text $it\")" }.toTypedArray())
    }
    private fun ScriptedServer.leaves() = on("LOGOUT", "* BYE bye")
    private fun flush() = gmail().opens(3, with = "SELECT")

    private fun Mailbox.shown() = visible.map { it.uid }
    private fun Mailbox.changes() = queue.map { it.uid to it.change }

    // Accounts

    @Test
    fun anAccountIsKeptOnlyIfItCanSignIn() = world {
        val id = account()
        val account = box(id).account
        assertEquals(listOf("user@example.com", "All", "Bin"), listOf(account.loginName, account.archive, account.trash), "what the server said")
        assertTrue(account.canArchive && account.canTrash && account.lastCheckedAt == null, "ready, and not checked yet")
        assertFalse(String(store.secret(id)!!, Charsets.ISO_8859_1).contains("real"), "sealed")
        next(ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").on(auth("b@example.com"), "TAG NO [AUTHENTICATIONFAILED] no"))
        assertEquals(Problem.PASSWORD_REFUSED, assertIs<AddResult.Failed>(repository.add(Provider.GMAIL, "b@example.com", password)).problem, "refused")
        assertEquals(1, store.readAll().size, "and not kept")
        dialled.clear()
        assertIs<AddResult.AlreadyHere>(repository.add(Provider.GMAIL, "User@Example.com", password), "the same address")
        assertEquals(0, dialled.size, "found out without connecting")
    }

    @Test
    fun removingAnAccountTakesEverythingOfIt() = world {
        val id = checked()
        servers.clear()
        repository.tap(id, 12, Change.MARK_READ)
        val other = account("b@example.com")
        repository.remove(id)
        assertEquals(listOf(other), store.readAll().map { it.account.id }, "the other stays")
        assertNull(store.text(id, 12), "no text")
        assertNull(store.secret(id), "no password")
        assertTrue(account() > other, "its number is not given out again")
    }

    @Test
    fun anAccountRemovedDuringItsCheckStaysRemoved() = world {
        val id = account()
        val server = gmail().opens(3).lists(3, 10..12).texts(12L downTo 10L).leaves()
        servers.add { runBlocking { store.remove(id) }; server.connection() }
        repository.check()
        assertEquals(emptyList(), store.readAll(), "nothing is written for it")
    }

    @Test
    fun aLostKeyKeepsTheAccountAndANewPasswordMendsIt() = world {
        val id = checked()
        key.key = null
        clock.pass(16 * 60)
        repository.check()
        assertEquals(Problem.PASSWORD_LOST, box(id).account.problem, "said so")
        assertEquals(0, dialled.size, "without connecting")
        assertEquals(3, box(id).messages.size, "the list stays")
        next(gmail().on("LIST \"\" \"*\"", "* LIST (\\All) \"/\" All", "* LIST (\\Trash) \"/\" Bin").leaves())
        assertIs<AddResult.Added>(repository.changePassword(id, password), "taken")
        assertNull(box(id).account.problem, "mended")
        assertEquals(password, SecretStore(key).open(store.secret(id)!!), "stored")
    }

    @Test
    fun withoutAKeyNothingIsStored() = world {
        key.isBroken = true
        next(gmail().on("LIST \"\" \"*\"", "* LIST (\\All) \"/\" All").leaves())
        assertIs<AddResult.NotStored>(repository.add(Provider.GMAIL, "user@example.com", password), "said")
        assertEquals(emptyList(), store.readAll(), "no account without its password")
    }

    // Check

    @Test
    fun aCheckStoresRowsAndTexts() = world {
        val id = checked()
        val box = box(id)
        assertEquals(listOf(12L, 11L, 10L), box.shown(), "newest first")
        assertEquals(1, box.unread, "one unread")
        assertEquals("text 12", store.text(id, 12), "its text")
        assertEquals(BodyState.READY, box.messages.first().body, "ready")
        assertEquals(Triple(25, true, clock.at), Triple(box.account.depth, box.account.isEnd, box.account.lastCheckedAt), "depth, end, time")
        clock.pass(14 * 60)
        repository.check()
        assertEquals(0, dialled.size, "not again within a quarter of an hour")
        clock.pass(60)
        next(gmail().opens(4).lists(4, 11..14).texts(14L downTo 13L).leaves())
        repository.check()
        assertEquals(listOf(14L, 13L, 12L, 11L), box(id).shown(), "the new list")
        assertEquals(listOf("text 12", null), listOf(store.text(id, 12), store.text(id, 10)), "a text is kept as long as its row")
    }

    @Test
    fun aFailedCheckChangesNothingAndCanBeRepeatedAtOnce() = world {
        val id = checked()
        val before = box(id)
        clock.pass(16 * 60)
        next(gmail().opens(3).on("FETCH 1:* $rowItems", "DROP"))
        repository.check()
        assertEquals(before.copy(account = before.account.copy(problem = Problem.NO_ANSWER)), box(id), "only the reason is new")
        next(gmail().opens(3).lists(3, 10..12).leaves())
        repository.check()
        assertNull(box(id).account.problem, "and it goes away")
        next(ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").on(auth("user@example.com"), "TAG NO [ALERT] Sign in on the web first"))
        clock.pass(16 * 60)
        repository.check()
        assertEquals(Problem.SAID to "Sign in on the web first", box(id).account.run { problem to words }, "the server's own words")
    }

    @Test
    fun onlyTheAccountThatFailedIsDialledAgain() = world {
        val first = account()
        val second = account("b@example.com")
        next(gmail().opens(0).leaves())
        repository.check()
        assertEquals(listOf(null, Problem.NO_CONNECTION), listOf(first, second).map { box(it).account.problem }, "one of two")
        dialled.clear()
        next(gmail("b@example.com").opens(0).leaves())
        repository.check()
        assertEquals(1, dialled.size, "the other waits its quarter of an hour")
        assertNull(box(second).account.problem, "both are well")
    }

    @Test
    fun aTapDuringACheckIsNotOverwritten() = world {
        val id = checked()
        clock.pass(16 * 60)
        val server = gmail().opens(3).lists(3, 10..12).leaves()
        servers.add { runBlocking { repository.tap(id, 12, Change.MARK_READ); repository.tap(id, 11, Change.ARCHIVE) }; server.connection() }
        repository.check()
        val box = box(id)
        assertTrue(box.messages.first().seen, "read here, whatever the server still says")
        assertEquals(listOf(12L, 10L), box.shown(), "the archived one stays out of sight")
        assertEquals(listOf(12L to Change.MARK_READ, 11L to Change.ARCHIVE), box.changes(), "both still to be sent")
        assertEquals(clock.at, box.account.lastCheckedAt, "and the check counts")
    }

    @Test
    fun aSecondPressDuringACheckDoesNothing() = world {
        account()
        val server = gmail().opens(0).leaves()
        servers.add { assertNotNull(repository.checking.value, "running"); runBlocking { repository.check() }; server.connection() }
        repository.check()
        assertEquals(2, dialled.size, "the sign-in and one check")
        assertNull(repository.checking.value, "over")
    }

    @Test
    fun aTextThatDidNotComeIsAskedForAgain() = world {
        val id = account()
        next(gmail().opens(1).lists(1, 12..12).on("UID FETCH 12 (BODYSTRUCTURE)", "TAG NO later").leaves())
        repository.check()
        assertEquals(BodyState.UNREADABLE, box(id).messages.single().body, "listed without it")
        clock.pass(16 * 60)
        next(gmail().opens(1).lists(1, 12..12).texts(12L..12L).leaves())
        repository.check()
        assertEquals("text 12", store.text(id, 12), "now it came")
    }

    // Changes

    @Test
    fun readAndFlagGoAtOnce() = world {
        val id = checked()
        val server = next(flush().on("UID STORE 12 +FLAGS.SILENT (\\Seen)").leaves())
        repository.tap(id, 12, Change.MARK_READ)
        server.finish()
        assertEquals(0 to emptyList<Any>(), box(id).run { unread to queue }, "sent")
        next(flush().on("UID STORE 12 +FLAGS.SILENT (\\Flagged)").leaves()).also { repository.tap(id, 12, Change.FLAG) }.finish()
        assertTrue(box(id).messages.first().flagged, "flagged")
    }

    @Test
    fun withoutAConnectionTheLastWordWaits() = world {
        val id = checked()
        repository.tap(id, 12, Change.MARK_READ)
        repository.tap(id, 12, Change.MARK_UNREAD)
        repository.tap(id, 11, Change.FLAG)
        assertEquals(listOf(12L to Change.MARK_UNREAD, 11L to Change.FLAG), box(id).changes(), "one for each thing")
        assertEquals(1, box(id).unread, "as last tapped")
        assertNull(box(id).account.problem, "a change that waits is not a failed check")
        val server = next(flush().on("UID STORE 12 -FLAGS.SILENT (\\Seen)").on("UID STORE 11 +FLAGS.SILENT (\\Flagged)").on("UID STORE 10 -FLAGS.SILENT (\\Seen)").leaves())
        repository.tap(id, 10, Change.MARK_UNREAD)
        server.finish()
        assertEquals(emptyList(), box(id).queue, "all three in one session")
    }

    @Test
    fun aMoveWaitsEightSecondsThenGoes() = world {
        val id = checked()
        repository.tap(id, 12, Change.ARCHIVE)
        assertEquals(listOf(11L, 10L), box(id).shown(), "out of sight at once")
        assertEquals(0 to 0, box(id).unread to dialled.size, "not counted, not sent")
        assertTrue(timers.single().first >= 8_000, "held")
        val server = next(flush().on("UID MOVE 12 \"All\"").leaves())
        clock.pass(9)
        timers.single().second.complete(Unit)
        server.finish()
        assertEquals(listOf(11L, 10L) to emptyList<Any>(), box(id).run { messages.map { it.uid } to queue }, "gone for good")
        assertNull(store.text(id, 12), "with its text")
    }

    @Test
    fun undoBringsItBackAndNothingIsSent() = world {
        val id = checked()
        repository.tap(id, 12, Change.TRASH)
        assertEquals(12L, box(id).undoable(clock.at)?.uid, "offered")
        clock.pass(6)
        repository.undo(id, 12)
        assertEquals(listOf(12L, 11L, 10L), box(id).shown(), "back")
        clock.pass(3)
        timers.single().second.complete(Unit)
        assertEquals(0, dialled.size, "no connection was made")
    }

    @Test
    fun leavingTheListSendsTheMoveNow() = world {
        val id = checked()
        repository.tap(id, 12, Change.TRASH)
        val server = next(flush().on("UID MOVE 12 \"Bin\"").leaves())
        repository.release(id)
        server.finish()
        repository.undo(id, 12)
        assertEquals(listOf(11L, 10L), box(id).shown(), "too late to undo")
    }

    /** The clock is set back while the move is on its way, which would make it look held again. */
    @Test
    fun whatIsOnItsWayCannotBeTakenBack() = world {
        val id = checked()
        repository.tap(id, 12, Change.TRASH)
        clock.pass(9)
        val server = flush().on("UID MOVE 12 \"Bin\"", "DROP")
        servers.add { clock.pass(-6); runBlocking { repository.undo(id, 12) }; server.connection() }
        timers.single().second.complete(Unit)
        assertEquals(listOf(12L to Change.TRASH), box(id).changes(), "still queued, since no answer came")
        assertEquals(listOf(11L, 10L), box(id).shown(), "and still out of sight")
    }

    @Test
    fun aRefusedChangeIsPutBackAndSaidOnce() = world {
        val id = checked()
        next(flush().on("UID STORE 12 +FLAGS.SILENT (\\Seen)", "TAG NO not now").leaves())
        repository.tap(id, 12, Change.MARK_READ)
        assertEquals(1 to true, box(id).run { unread to account.changeRefused }, "unread again, and said")
        repository.tap(id, 12, Change.ARCHIVE)
        next(flush().on("UID MOVE 12 \"All\"", "TAG NO not now").leaves())
        repository.release(id)
        assertEquals(listOf(12L, 11L, 10L) to emptyList<Any>(), box(id).run { shown() to queue }, "back in the list, dropped")
        clock.pass(16 * 60)
        next(gmail().opens(3).lists(3, 10..12).leaves())
        repository.check()
        assertFalse(box(id).account.changeRefused, "said until the next check")
    }

    @Test
    fun aRefusedPasswordIsNotTriedAgainByATap() = world {
        val id = checked()
        next(ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").on(auth("user@example.com"), "TAG NO [AUTHENTICATIONFAILED] no"))
        repository.tap(id, 12, Change.MARK_READ)
        assertEquals(Problem.PASSWORD_REFUSED, box(id).account.problem, "known from the first")
        dialled.clear()
        repository.tap(id, 12, Change.FLAG)
        assertEquals(0 to 2, dialled.size to box(id).queue.size, "queued, not sent: enough refusals can lock an account")
        next(gmail().opens(3, with = "SELECT").on("UID STORE 12 +FLAGS.SILENT (\\Seen)").on("UID STORE 12 +FLAGS.SILENT (\\Flagged)").lists(3, 10..12).leaves())
        repository.check()
        assertNull(box(id).account.problem, "a press of CHECK tries again, although the last good check is recent")
    }

    @Test
    fun withNothingToSendTheKeyIsNotTouched() = world {
        val id = checked()
        key.key = null
        repository.release(id)
        assertEquals(null to 0, box(id).account.problem to dialled.size, "leaving a list is not a session")
    }

    // Load 25 more

    @Test
    fun loadingAddsOlderRowsUntilTheEnd() = world {
        val id = account()
        next(gmail().opens(32).lists(32, 108..132).texts(132L downTo 108L).leaves())
        repository.check()
        assertFalse(box(id).account.isEnd, "more to load")
        val count = "UID SEARCH RETURN (COUNT) UID 108:4294967295"
        next(gmail().opens(32).on(count, "* ESEARCH (TAG \"TAG\") UID COUNT 25").on("FETCH 1:7 $rowItems", *(1..7).map { row(it, 100 + it) }.toTypedArray()).texts(107L downTo 101L).leaves())
        repository.loadMore(id)
        val box = box(id)
        assertEquals((132L downTo 101L).toList(), box.shown(), "older ones below")
        assertEquals(Triple(50, true, "text 101"), Triple(box.account.depth, box.account.isEnd, store.text(id, 101)), "depth, end and text")
        assertEquals(clock.at, box.account.lastCheckedAt, "not a check")
        dialled.clear()
        repository.loadMore(id)
        assertEquals(0, dialled.size, "nothing older, nothing asked")
        clock.pass(16 * 60)
        next(gmail().opens(32).lists(32, 108..132).leaves())
        repository.check()
        assertEquals(25 to 25, box(id).run { messages.size to account.depth }, "a check returns to 25")
    }

    @Test
    fun aFailedLoadSaysWhyAndKeepsTheList() = world {
        val id = account()
        next(gmail().opens(32).lists(32, 108..132).texts(132L downTo 108L).leaves())
        repository.loadMore(id)
        assertEquals(1, dialled.size, "an empty list has nothing older")
        repository.check()
        repository.loadMore(id)
        assertEquals(Loading(id, Problem.NO_CONNECTION, null), repository.loading.value, "why")
        assertEquals(25 to null, box(id).run { messages.size to account.problem }, "as it was")
    }

    @Test
    fun aRebuiltMailboxIsForgotten() = world {
        val id = checked()
        repository.tap(id, 11, Change.FLAG)
        next(flush().let { gmail().opens(3, with = "SELECT", validity = 6).leaves() })
        repository.tap(id, 12, Change.MARK_READ)
        val box = box(id)
        assertEquals(Triple(emptyList<Message>(), emptyList<PendingOp>(), null), Triple(box.messages, box.queue, box.account.lastCheckedAt), "rows, changes and time")
        next(gmail().opens(1, validity = 6).lists(1, 12..12).texts(12L..12L).leaves())
        repository.check()
        assertEquals(listOf(12L) to 6L, box(id).run { shown() to account.uidValidity }, "and listed anew at once")
    }

    @Test
    fun aFaultInTheEngineIsAnUnreadableReply() = world {
        val id = account()
        servers.add { error("a bug") }
        repository.check()
        assertEquals(Problem.UNREADABLE, box(id).account.problem, "said, not crashed")
        assertNull(repository.checking.value, "and the button works again")
    }
}
