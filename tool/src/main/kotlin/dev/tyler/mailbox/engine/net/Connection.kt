package dev.tyler.mailbox.engine.net

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/** An open line to a server that has proved who it is. */
class Connection(val input: InputStream, val output: OutputStream, private val hangUp: Closeable) : Closeable {
    override fun close() = hangUp.close()
}
