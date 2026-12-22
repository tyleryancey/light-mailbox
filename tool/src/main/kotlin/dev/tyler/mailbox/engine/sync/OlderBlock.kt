package dev.tyler.mailbox.engine.sync

import dev.tyler.mailbox.engine.Limits

/** Whether Load 25 more is offered under a list of [listed] messages. [isEnd] means nothing older is left. */
fun canLoadMore(listed: Int, isEnd: Boolean): Boolean = listed in 1 until Limits.LIST_MAX && !isEnd

/**
 * The next older messages, as sequence numbers, or null when there are none. The inbox holds [exists], of which
 * [atOrAbove] are as new as the oldest one listed or newer. Counting on the server, and not here, keeps this
 * right when mail has come or gone since the list was made.
 */
fun olderBlock(exists: Long, atOrAbove: Long, listed: Int): LongRange? {
    val room = minOf(Limits.LIST_STEP, Limits.LIST_MAX - listed)
    val high = exists - atOrAbove
    return if (room < 1 || high < 1) null else maxOf(1, high - room + 1)..high
}
