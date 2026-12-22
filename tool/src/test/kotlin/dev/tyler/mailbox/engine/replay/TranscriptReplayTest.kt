package dev.tyler.mailbox.engine.replay

import dev.tyler.mailbox.engine.MailFailure
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.imap.Credentials
import dev.tyler.mailbox.engine.imap.Data
import dev.tyler.mailbox.engine.imap.Session
import dev.tyler.mailbox.engine.imap.Status
import dev.tyler.mailbox.engine.imap.Untagged
import dev.tyler.mailbox.engine.imap.Wire
import dev.tyler.mailbox.engine.imap.untagged
import dev.tyler.mailbox.engine.mime.planBody
import dev.tyler.mailbox.engine.net.Deadline
import dev.tyler.mailbox.engine.sync.AccountState
import dev.tyler.mailbox.engine.sync.BodyState
import dev.tyler.mailbox.engine.sync.Change
import dev.tyler.mailbox.engine.sync.Listing
import dev.tyler.mailbox.engine.sync.MailSync
import dev.tyler.mailbox.engine.sync.Outcome
import dev.tyler.mailbox.engine.sync.PendingOp
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Eight recorded sessions with the two real servers, scrubbed. They are not in this repository. MAILBOX_TRANSCRIPTS names
 * the folder that has them; without it these tests say that they were skipped. Set, a missing file is a failure.
 */
class TranscriptReplayTest {

    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val credentials = Credentials("user@example.com", "not-a-real-password")

    private fun recordings(flow: String): List<Pair<Provider, Transcript>> {
        val folder = System.getenv("MAILBOX_TRANSCRIPTS")
        if (folder.isNullOrEmpty()) {
            println("SKIPPED $flow: MAILBOX_TRANSCRIPTS is not set")
            return emptyList()
        }
        return FILES.filter { it.startsWith("transcript-$flow-") }.map { name ->
            val file = File(folder, name)
            assertTrue(file.isFile, "$name is missing")
            Provider.entries.first { "-${it.host}-" in name } to Transcript.parse(file.readText(Charsets.ISO_8859_1))
        }.also { assertEquals(2, it.size, "one from each server") }
    }

    private fun sync(server: TranscriptServer) = MailSync({ _, _ -> server.connection() }, Clock.fixed(now, ZoneOffset.UTC))
    private fun deadline() = Deadline(30_000) { _, _ -> Closeable { } }

    private fun report(flow: String, provider: Provider, server: TranscriptServer, result: String) =
        println("REPLAYED $flow ${provider.name}: ${server.received.size} commands, $result; stretched: ${server.stretched.ifEmpty { "nothing" }}")

    @Test
    fun everyLineTheServersSentIsUnderstood() {
        for (flow in listOf("nologin", "login", "look", "write")) for ((provider, recording) in recordings(flow)) {
            val wire = Wire(ByteArrayInputStream(recording.everything()), ByteArrayOutputStream())
            var responses = 0
            var rows = 0
            var structures = 0
            try {
                while (true) {
                    val response = wire.read()
                    responses += 1
                    assertTrue(response is Status || response is Data, "$flow, $provider, response $responses: a status or data")
                    val meaning = response.untagged()
                    assertFalse(meaning is Untagged.Garbled, "$flow, $provider, response $responses: readable")
                    if (meaning !is Untagged.Fetch) continue
                    val text = (response as Data).text
                    val row = meaning.row
                    rows += 1
                    assertNotNull(row.uid, "a UID")
                    if (" ENVELOPE " in text) assertNotNull(row.envelope, "row $rows: an envelope")
                    if (" INTERNALDATE " in text) assertNotNull(row.arrived, "row $rows: a time")
                    if (" RFC822.SIZE " in text) assertNotNull(row.size, "row $rows: a size")
                    if (" BODYSTRUCTURE " in text) planBody(assertNotNull(row.structure, "row $rows: a structure")).also { structures += 1 }
                }
            } catch (end: MailFailure.StreamEnded) {
                // Every recording ends so.
            }
            assertEquals(recording.exchanges.size, recording.exchanges.count { it.reply.isNotEmpty() }, "every command had an answer")
            println("PARSED $flow $provider: $responses responses, $rows rows, $structures structures")
        }
    }

    @Test
    fun theGreetings() {
        for ((provider, recording) in recordings("nologin")) {
            val server = TranscriptServer(recording)
            val session = server.connection().let { Session(Wire(it.input, it.output), provider) }
            session.greet()
            assertTrue("SASL-IR" in session.capabilities && "AUTH=PLAIN" in session.capabilities, "$provider: both ways in are offered")
            session.logout()
            report("nologin", provider, server, "greeted")
        }
    }

    private fun check(flow: String, provider: Provider, recording: Transcript): Listing {
        val server = TranscriptServer(recording)
        val got = assertIs<Outcome.Done<Listing>>(sync(server).check(AccountState(provider, credentials), deadline()), "$flow, $provider").value
        assertTrue(got.rows.isNotEmpty() && got.rows.all { it.readable && it.receivedAt != null && it.address.isNotEmpty() }, "$flow, $provider: every row is whole")
        assertEquals(minOf(25L, got.inboxCount), got.rows.size.toLong(), "$flow, $provider: as many as there should be")
        assertTrue(got.signedIn.canArchive && got.signedIn.canTrash, "$flow, $provider: both moves are offered")
        report(flow, provider, server, "${got.rows.size} rows, ${got.bodies.values.groupingBy { it.state }.eachCount()}, end ${got.isEnd}")
        return got
    }

    @Test
    fun aCheckThenOlderMail() {
        for ((provider, recording) in recordings("login")) {
            val got = check("login", provider, recording)
            assertTrue(got.bodies.values.any { it.state == BodyState.READY }, "$provider: the recorded text is read")
            val server = TranscriptServer(recording)
            val state = AccountState(provider, credentials, got.signedIn.targets, got.uidValidity, got.rows.map { it.uid }, got.bodies.keys)
            // With no older mail this asks once and is done.
            val older = assertIs<Outcome.Done<Listing>>(sync(server).loadMore(state.withTexts(recording), deadline()), "$provider: older").value
            assertTrue(older.rows.all { it.uid < got.rows.minOf { row -> row.uid } }, "$provider: nothing newer")
            assertEquals(got.isEnd, older.rows.isEmpty(), "$provider: older mail exactly when there is some")
            assertFalse(older.reset, "$provider: the same mailbox")
            report("older", provider, server, "${older.rows.size} rows, end ${older.isEnd}, texts not asked for")
        }
    }

    /** The recording has no structures for the older block, so say those texts are here already. */
    private fun AccountState.withTexts(recording: Transcript): AccountState {
        val all = Regex("""UID (\d+)""").findAll(String(recording.everything(), Charsets.ISO_8859_1)).map { it.groupValues[1].toLong() }.toSet()
        return AccountState(provider, credentials, targets, uidValidity, listed, all)
    }

    @Test
    fun aLookOnly() {
        for ((provider, recording) in recordings("look")) {
            // Nor for these rows.
            val server = TranscriptServer(recording)
            val state = AccountState(provider, credentials).withTexts(recording)
            val got = assertIs<Outcome.Done<Listing>>(sync(server).check(state, deadline()), "$provider").value
            assertTrue(got.rows.isNotEmpty() && got.rows.all { it.readable }, "$provider: rows")
            report("look", provider, server, "${got.rows.size} rows, texts not asked for")
        }
    }

    @Test
    fun everyKindOfChange() {
        for ((provider, recording) in recordings("write")) {
            val commands = recording.exchanges.map { it.command }
            fun uid(pattern: String) = commands.firstNotNullOf { Regex(pattern).find(it) }.groupValues[1].toLong()
            val marked = uid("""UID STORE (\d+) \+FLAGS\.SILENT \(\\Seen\)""")
            val moves = commands.mapNotNull { Regex("""UID (?:MOVE|COPY) (\d+) """).find(it)?.groupValues?.get(1)?.toLong() }
            assertEquals(2, moves.size, "$provider: two moves were recorded")
            val validity = Regex("""UIDVALIDITY (\d+)""").find(String(recording.everything(), Charsets.ISO_8859_1))!!.groupValues[1].toLong()
            val changes = listOf(marked to Change.MARK_READ, marked to Change.MARK_UNREAD, marked to Change.FLAG, moves[0] to Change.ARCHIVE, moves[1] to Change.TRASH)
            val queue = changes.map { (uid, change) -> PendingOp(uid, validity, change, now, now) }
            val server = TranscriptServer(recording)
            val got = assertIs<Outcome.Done<*>>(sync(server).flush(AccountState(provider, credentials, uidValidity = validity, queue = queue), deadline()), "$provider").value
            val settled = (got as dev.tyler.mailbox.engine.sync.Flushed).settled
            assertEquals(changes.map { it.second }, settled.filter { it.refusal == null }.map { it.op.change }, "$provider: all made")
            val sent = server.received.filter { it.startsWith("UID ") && !it.endsWith(" -FLAGS.SILENT (\\Deleted)") }
            val recorded = commands.filter { it.startsWith("UID STORE") || it.startsWith("UID MOVE") || it.startsWith("UID COPY") || it.startsWith("UID EXPUNGE") }
            assertEquals(recorded, sent, "$provider: the very commands that worked on the real server")
            report("write", provider, server, "${settled.size} changes")
        }
    }

    private companion object {
        val FILES = listOf(
            "transcript-nologin-imap.gmail.com-20261218T1910Z.txt", "transcript-nologin-imap.mail.me.com-20261218T1910Z.txt",
            "transcript-login-imap.gmail.com-20261218T1945Z.txt", "transcript-login-imap.mail.me.com-20261218T1946Z.txt",
            "transcript-look-imap.gmail.com-20261218T2024Z.txt", "transcript-look-imap.mail.me.com-20261218T2031Z.txt",
            "transcript-write-imap.gmail.com-20261218T2025Z.txt", "transcript-write-imap.mail.me.com-20261218T2031Z.txt",
        )
    }
}
