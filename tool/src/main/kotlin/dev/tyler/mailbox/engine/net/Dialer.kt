package dev.tyler.mailbox.engine.net

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.MailFailure
import dev.tyler.mailbox.engine.Provider
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * The one place that opens a connection. TLS from the first byte, to one of two hosts.
 *
 * A bare SSLSocket checks that a certificate is genuine but not whose it is, on the desktop and on the phone.
 * So the name check is asked for here, and then made again by [covers]. The host is given once, where the
 * TLS socket is made: that is also the name sent to the server. On Android a name set separately would
 * replace the one being checked, so none is ever set.
 *
 * [factory] and [address] are parameters so that a test can prove the refusals against a server of its own.
 */
class Dialer(
    private val factory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val address: (Provider) -> InetSocketAddress = { InetSocketAddress(it.host, IMAPS_PORT) },
) {
    /** Connects, or throws a [MailFailure] with nothing left open. */
    fun dial(provider: Provider, deadline: Deadline): Connection {
        val plain = Socket()
        deadline.guard(plain)
        try {
            connect(plain, lookUp(provider, deadline))
            return secure(plain, provider.host)
        } catch (e: IOException) {
            closeQuietly(plain)
            throw if (deadline.expired) MailFailure.TimedOut(e) else e
        }
    }

    /**
     * Finding the server's address can take as long as the network likes and cannot be interrupted, so it runs on
     * a thread of its own that the deadline can walk away from.
     */
    private fun lookUp(provider: Provider, deadline: Deadline): InetSocketAddress {
        val lookup = FutureTask { address(provider) }
        deadline.guard { lookup.cancel(false) }
        Thread(lookup, "mailbox-lookup").apply { isDaemon = true }.start()
        try {
            return lookup.get()
        } catch (e: CancellationException) {
            throw MailFailure.NoConnection(e)
        } catch (e: ExecutionException) {
            throw MailFailure.NoConnection(e.cause)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw MailFailure.NoConnection(e)
        }
    }

    private fun connect(plain: Socket, to: InetSocketAddress) {
        try {
            plain.connect(to, Limits.CONNECT_TIMEOUT_MS)
            plain.soTimeout = Limits.READ_TIMEOUT_MS
        } catch (e: InterruptedIOException) {
            throw MailFailure.TimedOut(e)
        } catch (e: IOException) {
            throw MailFailure.NoConnection(e)
        }
    }

    private fun secure(plain: Socket, host: String): Connection {
        try {
            val socket = factory.createSocket(plain, host, IMAPS_PORT, true) as SSLSocket
            socket.enabledProtocols = socket.supportedProtocols.filter { it in PROTOCOLS }.toTypedArray()
            val parameters = socket.sslParameters
            parameters.endpointIdentificationAlgorithm = "HTTPS"
            socket.sslParameters = parameters
            socket.startHandshake()
            val certificate = socket.session.peerCertificates.firstOrNull() as? X509Certificate
            if (certificate == null || !covers(host, dnsNames(certificate))) {
                throw MailFailure.TlsRefused("the certificate is for another name")
            }
            return Connection(BufferedInputStream(socket.inputStream), socket.outputStream, socket)
        } catch (e: MailFailure) {
            throw e
        } catch (e: SSLException) {
            throw MailFailure.TlsRefused("the handshake failed", e)
        } catch (e: InterruptedIOException) {
            throw MailFailure.TimedOut(e)
        } catch (e: IOException) {
            throw MailFailure.StreamEnded(e)
        }
    }

    private fun closeQuietly(resource: Closeable) {
        try {
            resource.close()
        } catch (ignored: IOException) {
            // Already failing for a better reason.
        }
    }

    private companion object {
        const val IMAPS_PORT = 993
        val PROTOCOLS = setOf("TLSv1.3", "TLSv1.2")
    }
}
