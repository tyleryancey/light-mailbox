package dev.tyler.mailbox.engine.net

import dev.tyler.mailbox.engine.MailFailure
import dev.tyler.mailbox.engine.Provider
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Everything here runs on loopback, against a server in this process. */
class DialerTest {

    private val loopback = InetAddress.getLoopbackAddress()
    private val secret = "fixture".toCharArray()

    private fun store(name: String): KeyStore {
        val stream = checkNotNull(javaClass.getResourceAsStream("/tls/$name.p12")) { "missing $name" }
        return stream.use { KeyStore.getInstance("PKCS12").apply { load(it, secret) } }
    }

    /** A client that trusts exactly the certificate in [name], and checks names as the platform does. */
    private fun trusting(name: String): SSLSocketFactory {
        val anchors = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setCertificateEntry("server", store(name).getCertificate("server"))
        }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(anchors) }.trustManagers
        return factory(managers)
    }

    private fun factory(managers: Array<TrustManager>): SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, managers, null) }.socketFactory

    /** Serves one connection with the certificate in [name], greets, and reports the bytes the client sent. */
    private fun <T> serving(name: String, received: StringBuilder = StringBuilder(), use: (InetSocketAddress) -> T): T {
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store(name), secret) }
        val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        context.serverSocketFactory.createServerSocket(0, 1, loopback).use { server ->
            val worker = thread(isDaemon = true) {
                try {
                    server.accept().use { client ->
                        client.soTimeout = 5_000
                        client.outputStream.write("* OK hello\r\n".toByteArray())
                        client.outputStream.flush()
                        while (true) {
                            val b = client.inputStream.read()
                            if (b < 0) break
                            received.append(b.toChar())
                        }
                    }
                } catch (refused: java.io.IOException) {
                    // The client hung up on this certificate, which is what some tests want.
                }
            }
            val result = use(InetSocketAddress(loopback, server.localPort))
            worker.join(5_000)
            return result
        }
    }

    /** Keeps the socket the dialer made, so a test can see how it was set up. */
    private class Watching(private val real: SSLSocketFactory) : SSLSocketFactory() {
        lateinit var socket: SSLSocket
        lateinit var plain: Socket
        var askedFor: String? = null
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
            askedFor = host
            plain = s
            return real.createSocket(s, host, port, autoClose).also { socket = it as SSLSocket }
        }
        override fun getDefaultCipherSuites(): Array<String> = real.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = real.supportedCipherSuites
        override fun createSocket(host: String, port: Int): Socket = error("not this way")
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = error("not this way")
        override fun createSocket(host: InetAddress, port: Int): Socket = error("not this way")
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = error("not this way")
    }

    /** Trusts anything and, being an extended one, also makes the platform skip its own name check. */
    private object NoQuestions : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = Unit
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String, socket: Socket) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String, socket: Socket) = Unit
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String, engine: SSLEngine) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String, engine: SSLEngine) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    @Test
    fun aTrustedCertificateForTheRightNameIsAccepted() {
        val watching = Watching(trusting("right-name"))
        val greeting = serving("right-name") { address ->
            Deadline(5_000).use { deadline ->
                Dialer(watching) { address }.dial(Provider.GMAIL, deadline).use {
                    assertEquals(15_000, watching.socket.soTimeout, "read timeout")
                    it.input.readNBytesAsText(12)
                }
            }
        }
        assertEquals("* OK hello\r\n", greeting, "the line is open")
        assertEquals("imap.gmail.com", watching.askedFor, "the host is given where the socket is made")
        assertEquals(setOf("TLSv1.3", "TLSv1.2"), watching.socket.enabledProtocols.toSet(), "protocols offered")
        assertEquals("HTTPS", watching.socket.sslParameters.endpointIdentificationAlgorithm, "the platform is told to check the name")
    }

    @Test
    fun aTrustedCertificateForAnotherNameIsRefused() {
        val received = StringBuilder()
        serving("wrong-name", received) { address ->
            Deadline(5_000).use { deadline ->
                assertFailsWith<MailFailure.TlsRefused>("trusted, but not for this name") {
                    Dialer(trusting("wrong-name")) { address }.dial(Provider.GMAIL, deadline)
                }
            }
        }
        assertEquals("", received.toString(), "nothing was sent")
    }

    @Test
    fun aRightNameThatIsNotTrustedIsRefused() {
        serving("right-name") { address ->
            Deadline(5_000).use { deadline ->
                assertFailsWith<MailFailure.TlsRefused>("not trusted") { Dialer(trusting("wrong-name")) { address }.dial(Provider.GMAIL, deadline) }
            }
        }
    }

    @Test
    fun theToolsOwnCheckRefusesWhenThePlatformDoesNot() {
        val received = StringBuilder()
        serving("right-name") { address ->
            Deadline(5_000).use { Dialer(factory(arrayOf(NoQuestions))) { address }.dial(Provider.GMAIL, it).close() }
        }
        serving("wrong-name", received) { address ->
            Deadline(5_000).use { deadline ->
                val refused = assertFailsWith<MailFailure.TlsRefused>("only our own check is left") {
                    Dialer(factory(arrayOf(NoQuestions))) { address }.dial(Provider.GMAIL, deadline)
                }
                assertEquals(null, refused.cause, "refused here, not by the platform")
            }
        }
        assertEquals("", received.toString(), "nothing was sent")
        serving("right-name") { address ->
            Deadline(5_000).use { deadline ->
                assertFailsWith<MailFailure.TlsRefused>("Gmail's name is not iCloud's") {
                    Dialer(factory(arrayOf(NoQuestions))) { address }.dial(Provider.ICLOUD, deadline)
                }
            }
        }
    }

    @Test
    fun aRefusedConnectionIsClosed() {
        for (factory in listOf(trusting("wrong-name"), factory(arrayOf(NoQuestions)))) {
            val watching = Watching(factory)
            serving("wrong-name") { address ->
                Deadline(5_000).use { deadline ->
                    assertFailsWith<MailFailure.TlsRefused>("refused") { Dialer(watching) { address }.dial(Provider.GMAIL, deadline) }
                }
            }
            assertTrue(watching.plain.isClosed, "nothing is left open")
        }
    }

    @Test
    fun theDeadlineAndACancelEndASlowNameLookup() {
        fun stuck(deadline: Deadline): MailFailure {
            val release = java.util.concurrent.CountDownLatch(1)
            val started = System.nanoTime()
            try {
                val dialer = Dialer(trusting("right-name")) { release.await(5, java.util.concurrent.TimeUnit.SECONDS); InetSocketAddress(loopback, 1) }
                val failure = assertFailsWith<MailFailure>("no answer") { dialer.dial(Provider.GMAIL, deadline) }
                assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000, "without waiting for the lookup")
                return failure
            } finally {
                release.countDown()
            }
        }
        Deadline(200).use { assertTrue(stuck(it) is MailFailure.TimedOut, "out of time") }
        Deadline(30_000).use { deadline ->
            thread(isDaemon = true) { Thread.sleep(200); deadline.cancel() }
            stuck(deadline)
        }
    }

    @Test
    fun nobodyListeningIsNoConnection() {
        val free = ServerSocket(0, 1, loopback).use { it.localPort }
        Deadline(5_000).use { deadline ->
            assertFailsWith<MailFailure.NoConnection>("refused") { Dialer(trusting("right-name")) { InetSocketAddress(loopback, free) }.dial(Provider.GMAIL, deadline) }
            assertFailsWith<MailFailure.NoConnection>("no such host") {
                Dialer(trusting("right-name")) { InetSocketAddress.createUnresolved("nowhere.invalid", 993) }.dial(Provider.GMAIL, deadline)
            }
        }
    }

    @Test
    fun theDeadlineEndsAHandshakeThatNeverAnswers() {
        ServerSocket(0, 1, loopback).use { silent ->
            val started = System.nanoTime()
            Deadline(200).use { deadline ->
                assertFailsWith<MailFailure.TimedOut>("a server that accepts and says nothing") {
                    Dialer(trusting("right-name")) { InetSocketAddress(loopback, silent.localPort) }.dial(Provider.GMAIL, deadline)
                }
            }
            assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000, "well before the read timeout")
        }
    }

    @Test
    fun theDeadlineEndsARead() {
        serving("right-name") { address ->
            Deadline(400).use { deadline ->
                val connection = Dialer(trusting("right-name")) { address }.dial(Provider.GMAIL, deadline)
                connection.input.readNBytesAsText(12)
                assertFailsWith<java.io.IOException>("a blocked read ends") { connection.input.read() }
                assertTrue(deadline.expired, "because the time ran out")
            }
        }
    }

    private fun java.io.InputStream.readNBytesAsText(count: Int): String {
        val out = StringBuilder()
        repeat(count) { out.append(read().toChar()) }
        return out.toString()
    }
}
