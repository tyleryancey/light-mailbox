package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.MailFailure
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.ScriptedServer
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionTest {

    private val password = "not-a-real-password"
    private val trace = ArrayList<String>()

    private fun plain(name: String) = "AUTHENTICATE PLAIN " + Base64.getEncoder().encodeToString("\u0000$name\u0000$password".toByteArray())
    private fun credentials(loginName: String? = null) = Credentials("user@example.com", password, loginName)
    private fun session(server: ScriptedServer, provider: Provider = Provider.GMAIL) =
        server.connection().let { Session(Wire(it.input, it.output, trace::add), provider) }

    private val before = "* CAPABILITY IMAP4rev1 SASL-IR AUTH=PLAIN"

    @Test
    fun capabilitiesFromTheGreetingOrElseAskedFor() {
        val told = ScriptedServer("* OK [CAPABILITY IMAP4rev1 AUTH=PLAIN SASL-IR] hello")
        session(told).greet()
        assertEquals(emptyList(), told.received, "nothing to ask")
        val silent = ScriptedServer("* OK hello").on("CAPABILITY", before)
        assertTrue("SASL-IR" in session(silent).apply { greet() }.capabilities, "asked")
    }

    @Test
    fun aGreetingThatIsNotOne() {
        assertFailsWith<MailFailure.ServerBye>("goodbye") { session(ScriptedServer("* BYE busy")).greet() }
        for (odd in listOf("* PREAUTH hello", "* 3 EXISTS", "* NO", "+ go")) assertFailsWith<MailFailure.Unreadable>(odd) { session(ScriptedServer(odd)).greet() }
        assertFailsWith<MailFailure.StreamEnded>("nothing") { session(ScriptedServer()).greet() }
    }

    @Test
    fun signsInAndAsksAgainWhatTheServerCanDo() {
        val server = ScriptedServer("* OK hello").on("CAPABILITY", before).on(plain("user@example.com")).on("CAPABILITY", "* CAPABILITY IMAP4rev1 MOVE")
        val session = session(server).apply { greet() }
        assertEquals("user@example.com", assertIs<SignIn.In>(session.signIn(credentials()), "in").loginName, "name used")
        assertEquals(setOf("IMAP4REV1", "MOVE"), session.capabilities, "the new list")
        assertTrue(trace.any { it.endsWith("AUTHENTICATE PLAIN <credentials>") }, "the trace says what was done: $trace")
    }

    @Test
    fun withoutPlainItUsesLogin() {
        val server = ScriptedServer("* OK [CAPABILITY IMAP4rev1 AUTH=PLAIN] hello").on("LOGIN \"user@example.com\" \"$password\"").on("CAPABILITY", "* CAPABILITY IMAP4rev1")
        assertIs<SignIn.In>(session(server).apply { greet() }.signIn(credentials()), "in")
        assertFalse(trace.any { password in it }, "not in the trace: $trace")
    }

    @Test
    fun icloudTriesTheShortNameThenTheWholeAddress() {
        val refused = "TAG NO [AUTHENTICATIONFAILED] no"
        val greeting = "* OK [CAPABILITY SASL-IR AUTH=PLAIN] hello"
        val second = ScriptedServer(greeting).on(plain("user"), refused).on(plain("user@example.com")).on("CAPABILITY", "* CAPABILITY X")
        assertEquals("user@example.com", assertIs<SignIn.In>(session(second, Provider.ICLOUD).apply { greet() }.signIn(credentials()), "second").loginName, "the one that worked")
        val neither = ScriptedServer(greeting).on(plain("user"), refused).on(plain("user@example.com"), refused)
        assertIs<SignIn.Refused>(session(neither, Provider.ICLOUD).apply { greet() }.signIn(credentials()), "two tries and no more")
        val known = ScriptedServer(greeting).on(plain("user"), refused)
        assertIs<SignIn.Refused>(session(known, Provider.ICLOUD).apply { greet() }.signIn(credentials("user")), "a name that worked before is the only one tried")
        val busy = ScriptedServer(greeting).on(plain("user"), "TAG NO [UNAVAILABLE] later")
        assertIs<SignIn.Refused>(session(busy, Provider.ICLOUD).apply { greet() }.signIn(credentials()), "no second try when the name is not what is wrong")
        val gmail = ScriptedServer(greeting).on(plain("user@example.com"), refused)
        assertIs<SignIn.Refused>(session(gmail).apply { greet() }.signIn(credentials()), "Gmail has one name")
    }

    private fun opened(server: ScriptedServer, provider: Provider, writable: Boolean = true): Session =
        session(server, provider).apply { greet(); open(writable) }

    private fun mailbox(capabilities: String, exists: Int = 240) = ScriptedServer("* OK [CAPABILITY $capabilities] hello")
        .on("SELECT INBOX", "* $exists EXISTS", "* 0 RECENT", "* OK [UIDVALIDITY 5] ok", "* OK [UIDNEXT 900] ok", "TAG OK [READ-WRITE] done")

    @Test
    fun opensTheInbox() {
        val session = opened(mailbox("MOVE"), Provider.GMAIL)
        assertEquals(240L to 5L, session.exists to session.uidValidity, "count and validity")
        for (missing in listOf(arrayOf("* 1 EXISTS"), arrayOf("* OK [UIDVALIDITY 5] ok"))) {
            assertFailsWith<MailFailure.Unreadable>("without one of the two") { opened(ScriptedServer("* OK [CAPABILITY X] hello").on("EXAMINE INBOX", *missing), Provider.GMAIL, writable = false) }
        }
        assertFailsWith<MailFailure.Refused>("refused") { opened(ScriptedServer("* OK [CAPABILITY X] hello").on("EXAMINE INBOX", "TAG NO no"), Provider.GMAIL, writable = false) }
    }

    @Test
    fun movesInOneStepWhereTheServerCan() {
        val server = mailbox("MOVE UIDPLUS").on("UID MOVE 9 \"[Gmail]/All Mail\"", "* OK [COPYUID 1 9 3] ok", "* 240 EXPUNGE")
        val session = opened(server, Provider.GMAIL)
        assertNull(session.move(9, "[Gmail]/All Mail"), "done")
        assertEquals(239, session.exists, "one fewer")
    }

    @Test
    fun copiesFlagsAndExpungesThatOneMessageElsewhere() {
        val server = mailbox("UIDPLUS").on("UID STORE 9 -FLAGS.SILENT (\\Deleted)").on("UID COPY 9 \"Archive\"", "TAG OK [COPYUID 1 9 3] done")
            .on("UID STORE 9 +FLAGS.SILENT (\\Deleted)").on("UID EXPUNGE 9", "* 12 EXPUNGE")
        val session = opened(server, Provider.ICLOUD)
        assertNull(session.move(9, "Archive"), "done")
        assertEquals(239, session.exists, "one fewer")
    }

    @Test
    fun nothingIsFlaggedUnlessTheCopyIsCertain() {
        val refused = mailbox("UIDPLUS").on("UID STORE 9 -FLAGS.SILENT (\\Deleted)").on("UID COPY 9 \"Archive\"", "TAG NO full")
        assertEquals("full", opened(refused, Provider.ICLOUD).move(9, "Archive")?.text, "refused")
        val vague = mailbox("UIDPLUS").on("UID STORE 9 -FLAGS.SILENT (\\Deleted)").on("UID COPY 9 \"Archive\"", "TAG OK done")
        assertNull(opened(vague, Provider.ICLOUD).move(9, "Archive"), "no COPYUID: the message was already gone")
    }

    @Test
    fun aMessageThatWillNotGoIsNotLeftMarked() {
        val server = mailbox("UIDPLUS").on("UID STORE 9 -FLAGS.SILENT (\\Deleted)").on("UID COPY 9 \"Archive\"", "TAG OK [COPYUID 1 9 3] done")
            .on("UID STORE 9 +FLAGS.SILENT (\\Deleted)").on("UID EXPUNGE 9", "TAG NO no").on("UID STORE 9 -FLAGS.SILENT (\\Deleted)")
        assertEquals("no", opened(server, Provider.ICLOUD).move(9, "Archive")?.text, "refused, and the mark is taken off")
        server.connection().close()
        server.finish()
    }

    @Test
    fun whatEachServerCanMoveAndWhere() {
        val list = arrayOf("* LIST (\\All) \"/\" \"[Gmail]/All Mail\"", "* LIST (\\Trash) \"/\" Bin", "* LIST () \"/\" Archive")
        fun targets(capabilities: String, provider: Provider, asks: Boolean): Targets? {
            val server = ScriptedServer("* OK [CAPABILITY $capabilities] hello")
            if (asks) server.on("LIST \"\" \"*\"", *list)
            return session(server, provider).apply { greet() }.let { if (it.canMove) it.findTargets() else null }
        }
        assertEquals(Targets("[Gmail]/All Mail", "Bin"), targets("MOVE", Provider.GMAIL, asks = true), "Gmail")
        assertEquals(Targets("Archive", "Bin"), targets("UIDPLUS", Provider.ICLOUD, asks = true), "iCloud")
        assertNull(targets("UIDPLUS", Provider.GMAIL, asks = false), "Gmail without MOVE offers neither, and nothing is asked")
        assertNull(targets("IMAP4rev1", Provider.ICLOUD, asks = false), "nor does a server that can only expunge everything")
    }

    @Test
    fun countsWhatIsAtOrAboveAMessage() {
        val asked = "UID SEARCH RETURN (COUNT) UID 4301:4294967295"
        assertEquals(28, opened(mailbox("ESEARCH").on(asked, "* ESEARCH (TAG \"TAG\") UID COUNT 28"), Provider.GMAIL).countFrom(4301), "a count")
        for (bad in listOf("* ESEARCH (TAG \"zz\") UID COUNT 28", "* ESEARCH (TAG \"TAG\") UID", "* 3 EXISTS"))
            assertFailsWith<MailFailure.Unreadable>(bad) { opened(mailbox("ESEARCH").on(asked, bad), Provider.GMAIL).countFrom(4301) }
        val plain = "UID SEARCH UID 4301:4294967295"
        assertEquals(3, opened(mailbox("X").on(plain, "* SEARCH 4301 4305 4310"), Provider.GMAIL).countFrom(4301), "numbers, counted")
        assertEquals(0, opened(mailbox("X").on(plain, "* SEARCH"), Provider.GMAIL).countFrom(4301), "none")
        assertFailsWith<MailFailure.Unreadable>("a list too long to read") { opened(mailbox("X").on(plain, "* SEARCH" + " 4301".repeat(20_000)), Provider.GMAIL).countFrom(4301) }
    }

    @Test
    fun goodbyeIsNeverAFailure() {
        for (reply in listOf(arrayOf("* BYE bye"), arrayOf("* BYE bye", "DROP"), arrayOf("DROP"), arrayOf("TAG NO stay"))) opened(mailbox("X").on("LOGOUT", *reply), Provider.GMAIL).logout()
    }

    @Test
    fun aMarkLeftByALostSessionIsTakenOffBeforeAnythingElse() {
        val server = mailbox("UIDPLUS").on("UID STORE 9 -FLAGS.SILENT (\\Deleted)").on("UID COPY 9 \"Archive\"", "TAG NO [OVERQUOTA] full")
        assertEquals("full", opened(server, Provider.ICLOUD).move(9, "Archive")?.text, "the message is as it was, and not marked")
        val refused = mailbox("UIDPLUS").on("UID STORE 9 -FLAGS.SILENT (\\Deleted)", "TAG NO read-only")
        assertEquals("read-only", opened(refused, Provider.ICLOUD).move(9, "Archive")?.text, "nothing is copied with a mark on it")
    }

    @Test
    fun countsAgainWhenAMessageGoesMeanwhile() {
        val asked = "UID SEARCH RETURN (COUNT) UID 4301:4294967295"
        val server = mailbox("ESEARCH").on(asked, "* ESEARCH (TAG \"TAG\") UID COUNT 28", "* 240 EXPUNGE").on(asked, "* ESEARCH (TAG \"TAG\") UID COUNT 27")
        val session = opened(server, Provider.GMAIL)
        assertEquals(27L to 239L, session.countFrom(4301) to session.exists, "a count and a total of the same moment")
        val restless = mailbox("ESEARCH")
        repeat(5) { restless.on(asked, "* ESEARCH (TAG \"TAG\") UID COUNT 28", "* 1 EXPUNGE") }
        assertFailsWith<MailFailure.Unreadable>("not for ever") { opened(restless, Provider.GMAIL).countFrom(4301) }
    }

    @Test
    fun capabilitiesInAnyFormButNotNone() {
        val coded = ScriptedServer("* OK hello").on("CAPABILITY", "TAG OK [CAPABILITY IMAP4rev1 MOVE] done")
        assertTrue(session(coded).apply { greet() }.canMove, "in the reply's own code")
        assertFailsWith<MailFailure.Unreadable>("none at all") { session(ScriptedServer("* OK hello").on("CAPABILITY", "TAG OK done")).greet() }
        assertFailsWith<MailFailure.Unreadable>("a server that takes no password this way") { session(ScriptedServer("* OK [CAPABILITY LOGINDISABLED] hi")).apply { greet() }.signIn(credentials()) }
    }
}
