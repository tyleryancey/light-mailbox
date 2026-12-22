package dev.tyler.mailbox.engine.sync

import dev.tyler.mailbox.engine.Limits
import java.time.Instant

/*
 * Mail comes when it is asked for, and at most every fifteen minutes for each account. The times here are of
 * successful checks, so one that failed can be tried again at once. Null means never checked.
 */

/** Positions in [lastChecked] of the accounts that CHECK would connect to now. */
fun dueAccounts(lastChecked: List<Instant?>, now: Instant): List<Int> = lastChecked.indices.filter { isDue(lastChecked[it], now) }

/** When CHECK is next worth pressing, or null if it is now, or if there are no accounts. */
fun nextCheckAt(lastChecked: List<Instant?>, now: Instant): Instant? =
    if (lastChecked.any { isDue(it, now) }) null else lastChecked.filterNotNull().minOrNull()?.plusMillis(Limits.CHECK_INTERVAL_MS)

/** A check that seems to lie ahead means the clock was set back, and nothing can be told from it. */
private fun isDue(last: Instant?, now: Instant): Boolean =
    last == null || now < last || now >= last.plusMillis(Limits.CHECK_INTERVAL_MS)
