package dev.tyler.mailbox.engine.net

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One time limit for one session. A blocked read does not notice that nobody is waiting any more; closing
 * the socket under it is what ends it. Everything given to [guard] is closed when the time runs out, or on
 * [cancel]. [close] means the session finished: the timer stops and nothing is touched.
 */
class Deadline(
    millis: Long,
    schedule: (Long, () -> Unit) -> Closeable = ::onTimerThread,
) : Closeable {
    private val lock = Any()
    private val guarded = ArrayList<Closeable>()
    private var finished = false
    private var stopped = false

    /** True once the time has run out. */
    @Volatile
    var expired = false
        private set

    private val timer = schedule(millis) { stop(outOfTime = true) }

    fun guard(resource: Closeable) {
        val tooLate = synchronized(lock) {
            if (!stopped) guarded.add(resource)
            stopped
        }
        if (tooLate) closeQuietly(resource)
    }

    /** Ends the session now, because nobody wants its result any more. */
    fun cancel() {
        timer.close()
        stop(outOfTime = false)
    }

    override fun close() {
        synchronized(lock) { finished = true }
        timer.close()
    }

    private fun stop(outOfTime: Boolean) {
        val all = synchronized(lock) {
            if (finished || stopped) return
            stopped = true
            expired = outOfTime
            guarded.toList()
        }
        all.forEach(::closeQuietly)
    }

    private fun closeQuietly(resource: Closeable) {
        try {
            resource.close()
        } catch (ignored: IOException) {
            // It is being abandoned; there is nobody to tell.
        }
    }
}

/** Counts elapsed time. A java.util.Timer goes by the wall clock, which a phone corrects while it runs. */
private fun onTimerThread(millis: Long, action: () -> Unit): Closeable {
    val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "mailbox-deadline").apply { isDaemon = true } }
    timer.schedule(action, millis, TimeUnit.MILLISECONDS)
    // What is scheduled still runs; the thread ends after it.
    timer.shutdown()
    return Closeable { timer.shutdownNow() }
}
