package dev.tyler.mailbox.data

import dev.tyler.mailbox.engine.MailFailure
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.ScriptedServer
import dev.tyler.mailbox.engine.mime.Attached
import dev.tyler.mailbox.engine.net.Connection
import dev.tyler.mailbox.engine.sync.BodyState
import dev.tyler.mailbox.engine.sync.Change
import dev.tyler.mailbox.engine.sync.PendingOp
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.ProviderException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** The repository with everything real but the server, the clock, the key and, on a desktop, the database. */
open class MailRepositoryTest {

    protected open fun newStore(): MailStore = FakeStore()
    protected open fun newFolder(): File = File.createTempFile("mailbox", "").apply { delete(); deleteOnExit() }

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
    private inner class World(private val io: CoroutineContext = EmptyCoroutineContext, val store: MailStore = newStore()) {
        val clock = Now()
        val key = Key()
        val folder: File = newFolder()
        val servers = ArrayDeque<() -> Connection>()
        val dialled = ArrayList<Provider>()
        /** What went wrong in work that nobody waits for, a failed assertion in a server included. */
        val lost = ArrayList<Throwable>()
        val timers = ArrayList<Pair<Long, CompletableDeferred<Unit>>>()
        var repository = start()

        /** As after the phone was switched off: only what is stored is left. */
        fun start() = MailRepository(
            store, SecretStore(key), { provider, deadline -> dialled.add(provider); (servers.removeFirstOrNull() ?: throw MailFailure.NoConnection(null))().also(deadline::guard) },
            Shelf(folder), clock, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, e -> lost.add(e) }), io, { ms -> CompletableDeferred<Unit>().also { timers.add(ms to it) }.await() },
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

    private fun world(test: suspend World.() -> Unit) = runBlocking {
        val world = World()
        try {
            world.test()
        } catch (e: Throwable) {
            // Most likely what went wrong first.
            world.lost.forEach(e::addSuppressed)
            throw e
        }
        world.lost.firstOrNull()?.let { throw it }
        Unit
    }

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
    private fun signsIn() = gmail().on("LIST \"\" \"*\"", "* LIST (\\All) \"/\" All", "* LIST (\\Trash) \"/\" Bin").leaves()
    private fun refuses() = ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").on(auth("user@example.com"), "TAG NO [AUTHENTICATIONFAILED] no")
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
        assertNull(store.add(account.copy(address = "USER@example.com"), byteArrayOf(1)), "and the store would refuse it too")
    }

    @Test
    fun removingAnAccountTakesEverythingOfIt() = world {
        val id = checked()
        servers.clear()
        repository.tap(id, 5, 12, Change.MARK_READ)
        val other = account("b@example.com")
        repository.remove(id)
        assertEquals(listOf(other), store.readAll().map { it.account.id }, "the other stays")
        assertNull(store.text(id, 12), "no text")
        assertNull(store.secret(id), "no password")
        repository.remove(other)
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

    /** A full disk, say. A sign-in runs in its screen's scope, where nothing else would catch it. */
    @Test
    fun aStoreThatFailsIsSaidAndNotThrown() = runBlocking<Unit> {
        val real = newStore()
        val full = object : MailStore by real {
            override suspend fun add(account: Account, secret: ByteArray): Long? = throw IllegalStateException("disk full")
            override suspend fun update(id: Long, secret: ByteArray?, change: (Mailbox) -> Write): Mailbox? = if (secret != null) throw IllegalStateException("disk full") else real.update(id, null, change)
        }
        World(store = full).run {
            fun lets() = next(gmail().on("LIST \"\" \"*\"", "* LIST (\\All) \"/\" All").leaves())
            lets()
            assertIs<AddResult.NotStored>(repository.add(Provider.GMAIL, "user@example.com", password), "a new account")
            val id = real.add(Account(provider = Provider.GMAIL, address = "user@example.com", loginName = null, archive = null, trash = null, canArchive = false, canTrash = false), byteArrayOf(1))!!
            lets()
            assertIs<AddResult.NotStored>(repository.changePassword(id, password), "a new password")
        }
    }

    @Test
    fun withoutAKeyNothingIsStored() = world {
        key.isBroken = true
        next(gmail().on("LIST \"\" \"*\"", "* LIST (\\All) \"/\" All").leaves())
        assertIs<AddResult.NotStored>(repository.add(Provider.GMAIL, "user@example.com", password), "said")
        assertEquals(emptyList(), store.readAll(), "no account without its password")
    }

    /** CHECK is pressed while the new password is being tried. It must wait, and then use the new one. */
    @Test
    fun aCheckNeverUsesThePasswordThatIsBeingReplaced() = world {
        val id = checked()
        val old = store.secret(id)!!
        val server = gmail().on("LIST \"\" \"*\"", "* LIST (\\All) \"/\" All").leaves()
        var used: List<Byte>? = null
        clock.pass(16 * 60)
        servers.add { repository.act { check() }; assertEquals(1, dialled.size, "waits"); server.connection() }
        servers.add { used = runBlocking { store.secret(id) }!!.toList(); throw MailFailure.NoConnection(null) }
        assertIs<AddResult.Added>(repository.changePassword(id, password), "taken")
        assertEquals(2, dialled.size, "then checked")
        assertFalse(old.toList() == used, "with the new password stored")
    }

    @Test
    fun givingUpOnASignInEndsItAtOnce() = runBlocking {
        val world = World(Dispatchers.IO)
        val closed = CompletableDeferred<Unit>()
        val reading = CompletableDeferred<Unit>()
        val silent = object : InputStream() {
            override fun read(): Int { reading.complete(Unit); runBlocking { closed.await() }; throw IOException("closed") }
        }
        world.servers.add { Connection(silent, ByteArrayOutputStream()) { closed.complete(Unit) } }
        val job = launch(Dispatchers.IO) { world.repository.add(Provider.GMAIL, "user@example.com", password) }
        reading.await()
        job.cancel()
        val ended = withTimeoutOrNull(3_000) { job.join() } != null
        closed.complete(Unit)
        assertTrue(ended, "the line was closed under the read")
        assertEquals(emptyList(), world.store.readAll(), "nothing is kept")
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
        servers.add { runBlocking { repository.tap(id, 5, 12, Change.MARK_READ); repository.tap(id, 5, 11, Change.ARCHIVE) }; assertEquals(1, dialled.size, "one line at a time"); server.connection() }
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
    fun itSaysWhichAccountIsConnected() = world {
        val id = account()
        val server = gmail().opens(0).leaves()
        servers.add { assertEquals(id, repository.connectedTo.value, "during"); server.connection() }
        repository.check()
        assertEquals(2, dialled.size, "it was looked at")
        assertNull(repository.connectedTo.value, "and after")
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
        repository.tap(id, 5, 12, Change.MARK_READ)
        server.finish()
        assertEquals(0 to emptyList<Any>(), box(id).run { unread to queue }, "sent")
        next(flush().on("UID STORE 12 +FLAGS.SILENT (\\Flagged)").leaves()).also { repository.tap(id, 5, 12, Change.FLAG) }.finish()
        assertTrue(box(id).messages.first().flagged, "flagged")
    }

    @Test
    fun withoutAConnectionTheLastWordWaits() = world {
        val id = checked()
        repository.tap(id, 5, 12, Change.MARK_READ)
        repository.tap(id, 5, 12, Change.MARK_UNREAD)
        repository.tap(id, 5, 11, Change.FLAG)
        assertEquals(listOf(12L to Change.MARK_UNREAD, 11L to Change.FLAG), box(id).changes(), "one for each thing")
        assertEquals(1, box(id).unread, "as last tapped")
        assertNull(box(id).account.problem, "a change that waits is not a failed check")
        val server = next(flush().on("UID STORE 12 -FLAGS.SILENT (\\Seen)").on("UID STORE 11 +FLAGS.SILENT (\\Flagged)").on("UID STORE 10 -FLAGS.SILENT (\\Seen)").leaves())
        repository.tap(id, 5, 10, Change.MARK_UNREAD)
        server.finish()
        assertEquals(emptyList(), box(id).queue, "all three in one session")
    }

    @Test
    fun aMoveWaitsEightSecondsThenGoes() = world {
        val id = checked()
        repository.tap(id, 5, 12, Change.ARCHIVE)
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
        repository.tap(id, 5, 12, Change.TRASH)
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
        repository.tap(id, 5, 12, Change.TRASH)
        val server = next(flush().on("UID MOVE 12 \"Bin\"").leaves())
        repository.release(id)
        server.finish()
        timers.single().second.complete(Unit)
        assertEquals(1, dialled.size, "the end of the eight seconds sends nothing more")
    }

    /** A change that could not be sent waits for the next change, load or check. Reading is none of those. */
    @Test
    fun leavingAListWithNothingHeldMakesNoConnection() = world {
        val id = checked()
        repository.tap(id, 5, 12, Change.MARK_READ)
        repository.tap(id, 5, 11, Change.ARCHIVE)
        repository.undo(id, 11)
        dialled.clear()
        repository.release(id)
        timers.single().second.complete(Unit)
        assertEquals(0 to 1, dialled.size to box(id).queue.size, "still waiting")
    }

    @Test
    fun changesOutliveTheToolAndGoWithTheNextCheck() = world {
        val id = checked()
        repository.tap(id, 5, 12, Change.MARK_READ)
        repository.tap(id, 5, 11, Change.ARCHIVE)
        repository = start()
        dialled.clear()
        repository.tap(id, 5, 10, Change.TRASH)
        repository.undo(id, 10)
        timers.last().second.complete(Unit)
        assertEquals(0, dialled.size, "a move taken back is no reason to connect")
        clock.pass(16 * 60)
        val server = next(gmail().opens(3, with = "SELECT").on("UID STORE 12 +FLAGS.SILENT (\\Seen)").on("UID MOVE 11 \"All\"").on("FETCH 1:* $rowItems", row(1, 10), row(2, 12, "\\Seen")).leaves())
        repository.check()
        server.finish()
        assertEquals(listOf(12L, 10L) to emptyList<Any>(), box(id).run { shown() to queue }, "sent with the check")
    }

    @Test
    fun afterARestartLeavingAListStillConnectsForNothing() = world {
        val id = checked()
        repository.tap(id, 5, 12, Change.MARK_READ)
        repository = start()
        dialled.clear()
        repository.release(id)
        assertEquals(0 to 1, dialled.size to box(id).queue.size, "it waits for the next change, load or check")
    }

    @Test
    fun tapsMadeWhileALineIsFailingShareOneMoreTry() = world {
        val id = checked()
        servers.add {
            runBlocking { for (uid in 10L..12L) { repository.tap(id, 5, uid, Change.FLAG); repository.tap(id, 5, uid, Change.MARK_UNREAD) } }
            throw MailFailure.NoConnection(null)
        }
        repository.tap(id, 5, 12, Change.MARK_READ)
        assertEquals(2 to 6, dialled.size to box(id).queue.size, "one try for all six, and not one each")
    }

    /** The phone corrects its clock during the eight seconds. */
    @Test
    fun aClockSetBackALittleDoesNotStrandAMove() = world {
        val id = checked()
        repository.tap(id, 5, 12, Change.ARCHIVE)
        clock.pass(5)
        val server = next(flush().on("UID MOVE 12 \"All\"").leaves())
        timers.single().second.complete(Unit)
        server.finish()
        assertEquals(emptyList(), box(id).queue, "sent when the eight seconds were over")
    }

    @Test
    fun anEarlierHoldDoesNotEndALaterOne() = world {
        val id = checked()
        repository.tap(id, 5, 12, Change.ARCHIVE)
        repository.undo(id, 12)
        clock.pass(5)
        repository.tap(id, 5, 12, Change.TRASH)
        timers.first().second.complete(Unit)
        assertEquals(12L to 0, box(id).undoable(clock.at)?.uid to dialled.size, "the second still has its eight seconds")
    }

    /** The screen shows a message of a mailbox that a check has since found rebuilt, where its number is another's. */
    @Test
    fun aTapOnAMessageOfAnEarlierMailboxDoesNothing() = world {
        val id = checked()
        dialled.clear()
        repository.tap(id, 4, 12, Change.ARCHIVE)
        assertEquals(listOf(12L, 11L, 10L) to emptyList<Any>(), box(id).run { shown() to queue }, "untouched")
        assertEquals(0 to 0, dialled.size to timers.size, "and nothing started")
    }

    /** Leaving the list again while the move is on its way, with the clock set back, must not make it a new change. */
    @Test
    fun whatIsOnItsWayIsNotReleasedAgain() = world {
        val id = checked()
        repository.tap(id, 5, 12, Change.TRASH)
        val server = flush().on("UID MOVE 12 \"Bin\"").leaves()
        servers.add { clock.pass(-5); runBlocking { repository.release(id) }; server.connection() }
        repository.release(id)
        assertEquals(emptyList<Any>() to 1, box(id).queue to dialled.size, "over, and sent once")
    }

    /** The clock is set back while the move is on its way, which would make it look held again. */
    @Test
    fun whatIsOnItsWayCannotBeTakenBack() = world {
        val id = checked()
        repository.tap(id, 5, 12, Change.TRASH)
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
        repository.tap(id, 5, 12, Change.MARK_READ)
        assertEquals(1 to true, box(id).run { unread to account.changeRefused }, "unread again, and said")
        repository.tap(id, 5, 12, Change.ARCHIVE)
        next(flush().on("UID MOVE 12 \"All\"", "TAG NO not now").leaves())
        repository.release(id)
        assertEquals(listOf(12L, 11L, 10L) to emptyList<Any>(), box(id).run { shown() to queue }, "back in the list, dropped")
        clock.pass(16 * 60)
        next(gmail().opens(3).lists(3, 10..12).leaves())
        repository.check()
        assertFalse(box(id).account.changeRefused, "said until the next check")
    }

    @Test
    fun aRefusedPasswordIsNeverTriedAgain() = world {
        val id = checked()
        next(ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").on(auth("user@example.com"), "TAG NO [AUTHENTICATIONFAILED] no"))
        repository.tap(id, 5, 12, Change.MARK_READ)
        assertEquals(Problem.PASSWORD_REFUSED, box(id).account.problem, "known from the first")
        dialled.clear()
        repository.tap(id, 5, 12, Change.FLAG)
        assertEquals(0 to 2, dialled.size to box(id).queue.size, "queued, not sent: enough refusals can lock an account")
        clock.pass(16 * 60)
        repository.check()
        store.update(id) { Write(it.copy(account = it.account.copy(isEnd = false))) }
        repository.loadMore(id)
        assertEquals(0, dialled.size, "nor by CHECK, nor by LOAD 25 MORE")
        next(gmail().on("LIST \"\" \"*\"", "* LIST (\\All) \"/\" All", "* LIST (\\Trash) \"/\" Bin").leaves())
        next(flush().on("UID STORE 12 +FLAGS.SILENT (\\Seen)").on("UID STORE 12 +FLAGS.SILENT (\\Flagged)").leaves())
        assertIs<AddResult.Added>(repository.changePassword(id, password), "until there is a new one")
        next(gmail().opens(3).lists(3, 10..12).leaves())
        repository.check()
        assertEquals(Triple(null, 0, clock.at), box(id).run { Triple(account.problem, queue.size, account.lastCheckedAt) }, "then all of it works")
    }

    @Test
    fun aRefusedAccountDoesNotHoldUpTheOthers() = world {
        val other = account("b@example.com")
        val refused = account()
        store.update(refused) { Write(it.copy(account = it.account.copy(problem = Problem.PASSWORD_REFUSED))) }
        dialled.clear()
        val server = gmail("b@example.com").opens(0).leaves()
        servers.add { assertEquals(Checking(other, emptyList()), repository.checking.value, "the refused one is not next"); server.connection() }
        repository.check()
        assertEquals(1, dialled.size, "one connection")
        assertEquals(clock.at, box(other).account.lastCheckedAt, "for the other")
    }

    /** The refusal comes to light while a check already waits for the line. */
    @Test
    fun aCheckThatWaitsLearnsOfARefusal() = world {
        val id = checked()
        clock.pass(16 * 60)
        val check = Thread { runBlocking { repository.check() } }.also { it.setUncaughtExceptionHandler { _, e -> lost.add(e) } }
        var waited = false
        servers.add {
            check.start()
            val end = System.nanoTime() + 2_000_000_000
            while (!waited && System.nanoTime() < end) waited = repository.checking.value != null
            ScriptedServer("* OK [CAPABILITY SASL-IR AUTH=PLAIN] hi").on(auth("user@example.com"), "TAG NO [AUTHENTICATIONFAILED] no").connection()
        }
        repository.tap(id, 5, 12, Change.MARK_READ)
        check.join(2_000)
        assertTrue(waited, "a check was waiting")
        assertEquals(Problem.PASSWORD_REFUSED, box(id).account.problem, "refused")
        assertEquals(1 to null, dialled.size to repository.checking.value, "the check ends without connecting")
    }

    @Test
    fun aLoadThatWaitsLearnsOfARefusal() = world {
        val id = checked()
        store.update(id) { Write(it.copy(account = it.account.copy(isEnd = false))) }
        val load = Thread { runBlocking { repository.loadMore(id) } }.also { it.setUncaughtExceptionHandler { _, e -> lost.add(e) } }
        var waited = false
        servers.add {
            load.start()
            val end = System.nanoTime() + 2_000_000_000
            while (!waited && System.nanoTime() < end) waited = repository.loading.value[id] != null
            refuses().connection()
        }
        repository.tap(id, 5, 12, Change.MARK_READ)
        load.join(2_000)
        assertTrue(waited, "a load was waiting")
        assertEquals(Triple(1, Problem.PASSWORD_REFUSED, null), Triple(dialled.size, box(id).account.problem, repository.loading.value[id]), "it ends without connecting")
    }

    /** With the last good check so recent, CHECK is still minutes away. */
    @Test
    fun aNewPasswordSendsWhatWaitedForIt() = world {
        val id = checked()
        next(refuses())
        repository.tap(id, 5, 12, Change.MARK_READ)
        assertEquals(1, box(id).queue.size, "waiting")
        next(signsIn())
        next(flush().on("UID STORE 12 +FLAGS.SILENT (\\Seen)").leaves())
        assertIs<AddResult.Added>(repository.changePassword(id, password), "taken")
        assertEquals(0 to 3, box(id).queue.size to dialled.size, "sent at once")
        next(signsIn())
        repository.changePassword(id, password)
        assertEquals(4, dialled.size, "with nothing waiting it only signs in")
    }

    @Test
    fun aNewPasswordClearsWhatTheOldOneCaused() = world {
        val id = checked()
        store.update(id) { Write(it.copy(account = it.account.copy(isEnd = false))) }
        next(refuses())
        repository.loadMore(id)
        assertEquals(Loading(Problem.PASSWORD_REFUSED, null), repository.loading.value[id], "said")
        next(signsIn())
        repository.changePassword(id, password)
        assertNull(repository.loading.value[id], "and no longer true")
    }

    /** In two writes, a crash between them would leave the good password in an account that nothing connects for. */
    @Test
    fun aNewPasswordIsOneWrite() = runBlocking<Unit> {
        val real = newStore()
        val writes = ArrayList<Pair<Boolean, Problem?>>()
        val watched = object : MailStore by real {
            override suspend fun update(id: Long, secret: ByteArray?, change: (Mailbox) -> Write): Mailbox? = real.update(id, secret, change).also { writes.add((secret != null) to it?.account?.problem) }
        }
        World(store = watched).run {
            val id = account()
            store.update(id) { Write(it.copy(account = it.account.copy(problem = Problem.PASSWORD_REFUSED))) }
            writes.clear()
            next(signsIn())
            repository.changePassword(id, password)
            assertEquals(listOf<Pair<Boolean, Problem?>>(true to null), writes, "the password, and that it is no longer refused")
        }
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
        assertEquals(mapOf(id to Loading(Problem.NO_CONNECTION, null)), repository.loading.value, "why")
        assertEquals(25 to null, box(id).run { messages.size to account.problem }, "as it was")
    }

    @Test
    fun aSecondPressOnLoadDoesNothing() = world {
        val id = account()
        next(gmail().opens(32).lists(32, 108..132).texts(132L downTo 108L).leaves())
        repository.check()
        dialled.clear()
        servers.add { assertEquals(Loading(null, null), repository.loading.value[id], "running"); repository.act { loadMore(id) }; throw MailFailure.NoConnection(null) }
        repository.loadMore(id)
        assertEquals(1, dialled.size, "one load")
        clock.pass(16 * 60)
        next(gmail().opens(32).lists(32, 108..132).leaves())
        repository.check()
        assertEquals(emptyMap(), repository.loading.value, "a check clears what a load had said")
    }

    @Test
    fun aRebuiltMailboxIsForgotten() = world {
        val id = checked()
        repository.tap(id, 5, 11, Change.FLAG)
        next(flush().let { gmail().opens(3, with = "SELECT", validity = 6).leaves() })
        repository.tap(id, 5, 12, Change.MARK_READ)
        val box = box(id)
        assertEquals(Triple(emptyList<Message>(), emptyList<PendingOp>(), null), Triple(box.messages, box.queue, box.account.lastCheckedAt), "rows, changes and time")
        next(gmail().opens(1, validity = 6).lists(1, 12..12).texts(12L..12L).leaves())
        repository.check()
        assertEquals(listOf(12L) to 6L, box(id).run { shown() to account.uidValidity }, "and listed anew at once")
        clock.pass(16 * 60)
        next(gmail().opens(1, validity = 7).lists(1, 12..12).on("UID FETCH 12 (BODYSTRUCTURE)", "* 1 FETCH (UID 12 BODYSTRUCTURE (\"IMAGE\" \"PNG\" NIL NIL NIL \"BASE64\" 7))").leaves())
        repository.check()
        assertEquals(BodyState.NONE to null, box(id).messages.single().body to store.text(id, 12), "never the text of the message that had its number before")
    }

    @Test
    fun aFaultInTheEngineIsAnUnreadableReply() = world {
        val id = account()
        servers.add { error("a bug") }
        repository.check()
        assertEquals(Problem.UNREADABLE, box(id).account.problem, "said, not crashed")
        assertNull(repository.checking.value, "and the button works again")
    }

    // Files

    private val notes = Attached("2", "../../notes.txt", "text/plain", "base64", 4)
    private fun piece(vararg reply: String) = gmail().opens(3).on("UID FETCH 12 (BODY.PEEK[2]<0.131072>)", *reply)
    private val abc = "* 1 FETCH (UID 12 BODY[2]<0> {4}\r\nQUJD)"

    @Test
    fun aFileIsFetchedWithoutSendingAnything() = world {
        val id = checked()
        repository.tap(id, 5, 12, Change.TRASH)
        next(piece(abc).leaves())
        val told = ArrayList<Long>()
        val here = assertIs<Fetching.Here>(repository.fetch(id, 5, 12, notes, told::add), "here")
        assertEquals("ABC" to listOf(3L), here.file.readText() to told, "the file, and how much of it")
        assertEquals(folder, here.file.parentFile, "in its own folder, whatever its name says")
        assertEquals(listOf(12L to Change.TRASH), box(id).changes(), "a waiting change goes on waiting")
        next(flush().on("UID MOVE 12 \"Bin\"").leaves())
        clock.pass(8)
        timers.single().second.complete(Unit)
        assertEquals(emptyList(), box(id).changes(), "and is sent when it is due")
    }

    @Test
    fun aFileThatDoesNotComeLeavesNothingBehind() = world {
        val id = checked()
        suspend fun fetch(validity: Long = 5) = repository.fetch(id, validity, 12, notes) { }
        assertEquals(Fetching.Gone, fetch(validity = 4), "a list from before the numbers changed")
        assertEquals(emptyList(), dialled, "which needs no connection")
        next(piece().leaves())
        assertEquals(Fetching.Gone, fetch(), "moved by another program")
        next(piece("DROP"))
        assertEquals(Problem.NO_ANSWER, assertIs<Fetching.Failed>(fetch(), "lost").problem, "the line went")
        assertEquals(null to emptyList(), box(id).account.problem to folder.listFiles().orEmpty().toList(), "the account is as it was, and no half file is left")
        folder.deleteRecursively()
        folder.writeText("in the way")
        dialled.clear()
        assertEquals(Fetching.NotStored to emptyList<Provider>(), fetch() to dialled.toList(), "no place for it, so it is not asked for")
        folder.delete()
        next(refuses())
        assertEquals(Problem.PASSWORD_REFUSED, assertIs<Fetching.Failed>(fetch(), "refused").problem, "said")
        dialled.clear()
        assertEquals(Problem.PASSWORD_REFUSED, assertIs<Fetching.Failed>(fetch(), "again").problem, "still")
        repository.check()
        assertEquals(emptyList(), dialled, "and nothing tries that password again")
    }

    /** The phone can fill up at any step. That ends the fetch, and not the tool. */
    @Test
    fun aStoreThatFailsEndsOnlyTheFetch() = runBlocking {
        var isFull = false
        val inner = newStore()
        val full = object : MailStore by inner {
            override suspend fun update(id: Long, secret: ByteArray?, change: (Mailbox) -> Write): Mailbox? = if (isFull) throw IllegalStateException("full") else inner.update(id, secret, change)
            override suspend fun read(id: Long): Mailbox? = inner.read(id)
        }
        World(store = full).run {
            val id = checked()
            isFull = true
            next(refuses())
            assertEquals(Problem.PASSWORD_REFUSED, assertIs<Fetching.Failed>(repository.fetch(id, 5, 12, notes) { }, "refused").problem, "said, though it could not be written down")
            isFull = false
            next(piece(abc).leaves())
            assertIs<Fetching.Here>(repository.fetch(id, 5, 12, notes) { }, "and the line is free")
            Unit
        }
    }

    /** Even when nobody waits for the answer any more: enough refusals can lock the account. */
    @Test
    fun aRefusalIsKeptThoughTheScreenIsGone() = runBlocking {
        World(Dispatchers.IO).run {
            val id = checked()
            var fetching: kotlinx.coroutines.Job? = null
            val asked = CompletableDeferred<Unit>()
            val server = refuses()
            servers.add {
                val real = server.connection()
                // The screen closes while the refusal is on its way.
                val slow = object : InputStream() {
                    override fun read(): Int = real.input.read().also { if (server.received.isNotEmpty()) { fetching?.cancel(); asked.complete(Unit) } }
                }
                Connection(slow, real.output) { }
            }
            fetching = launch(Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.LAZY) { repository.fetch(id, 5, 12, notes) { } }
            fetching.start()
            withTimeoutOrNull(5_000) { asked.await(); fetching.join() } ?: error("never asked")
            assertEquals(Problem.PASSWORD_REFUSED, box(id).account.problem, "it is known")
        }
    }

    /** The system can close the tool's window without a word to its screens. */
    @Test
    fun aNewStartDropsWhatWasOpen() = world {
        val id = checked()
        next(piece(abc).leaves())
        val file = assertIs<Fetching.Here>(repository.fetch(id, 5, 12, notes) { }, "here").file
        repository.dropFiles()
        assertFalse(file.exists(), "nobody looks at it any more")
        next(piece(abc).leaves())
        assertIs<Fetching.Here>(repository.fetch(id, 5, 12, notes) { }, "and there is room for the next")
    }

    /** Leaving the screen is how a long one is ended. So is opening the tool anew, when its screens were lost. */
    @Test
    fun aFileNobodyWaitsForIsDropped() = runBlocking {
        for (isLost in listOf(false, true)) World(Dispatchers.IO).run {
            val id = checked()
            val closed = CompletableDeferred<Unit>()
            val asked = CompletableDeferred<Unit>()
            servers.add {
                val stuck = object : InputStream() {
                    override fun read(): Int { asked.complete(Unit); runBlocking { closed.await() }; return -1 }
                }
                Connection(stuck, ByteArrayOutputStream()) { closed.complete(Unit) }
            }
            val fetching = launch(Dispatchers.Default) { repository.fetch(id, 5, 12, notes) { } }
            withTimeoutOrNull(5_000) { asked.await() } ?: error("never asked")
            assertEquals(1, folder.listFiles().orEmpty().size, "under way")
            if (isLost) repository.dropFiles() else fetching.cancel()
            withTimeoutOrNull(5_000) { fetching.join(); closed.await() } ?: error("still connected")
            assertEquals(emptyList(), folder.listFiles().orEmpty().toList(), "nothing is left of it")
            next(piece(abc).leaves())
            assertIs<Fetching.Here>(repository.fetch(id, 5, 12, notes) { }, "and the line is free")
            Unit
        }
    }
}
