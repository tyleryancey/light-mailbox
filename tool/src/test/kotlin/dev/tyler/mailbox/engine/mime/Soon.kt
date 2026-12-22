package dev.tyler.mailbox.engine.mime

/**
 * How long [work] takes, in milliseconds: the first of three tries within [limit], or else the best. A busy machine can hold up one of them for longer
 * than the work itself takes, but work that is slow by nature is slow each time.
 */
fun soonest(limit: Long, work: () -> Unit): Long {
    var best = Long.MAX_VALUE
    repeat(3) {
        val started = System.nanoTime()
        work()
        best = minOf(best, (System.nanoTime() - started) / 1_000_000)
        if (best <= limit) return best
    }
    return best
}
