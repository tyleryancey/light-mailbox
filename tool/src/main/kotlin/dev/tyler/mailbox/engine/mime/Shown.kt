package dev.tyler.mailbox.engine.mime

import dev.tyler.mailbox.engine.imap.Address
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The sender's name, or the address when there is none. Empty when the message names nobody. */
fun shownSender(from: Address?): String = from?.name?.let(::decodeWords).orEmpty().ifEmpty { shownAddress(from) }

fun shownAddress(from: Address?): String =
    listOfNotNull(from?.mailbox, from?.host).map { oneLine(decodeText(it, null)) }.filter { it.isNotEmpty() }.joinToString("@")

/** Today as a time, on a 12-hour clock since the SDK does not say which one the phone is set to; the six days before as a weekday, anything else as a month and a day. */
fun shownTime(at: Instant, now: Instant, zone: ZoneId): String {
    val local = at.atZone(zone)
    val daysAgo = ChronoUnit.DAYS.between(local.toLocalDate(), now.atZone(zone).toLocalDate())
    val pattern = when (daysAgo) {
        0L -> "h:mm"
        in 1L..6L -> "EEE"
        else -> "MMM d"
    }
    return DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH).format(local)
}
