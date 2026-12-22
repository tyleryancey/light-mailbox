package dev.tyler.mailbox.engine.imap

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * What one FETCH response said about one message. Null means the server did not say, or said something that
 * could not be read; the caller knows what it asked for. A broken item does not spoil the others.
 */
class FetchedRow(
    val seq: Long,
    val uid: Long? = null,
    /** In lower case. */
    val flags: Set<String>? = null,
    val arrived: Instant? = null,
    val size: Long? = null,
    val envelope: Envelope? = null,
    val structure: Part? = null,
    /** Content by section name, such as "1.2", without the "<0>" that marks a partial fetch. */
    val sections: Map<String, ByteArray> = emptyMap(),
    /** Where in the part each of [sections] begins. */
    val origins: Map<String, Long> = emptyMap(),
) {
    val seen: Boolean? get() = flags?.contains("\\seen")
    val flagged: Boolean? get() = flags?.contains("\\flagged")

    /** This and what a [later] response added about the same message. */
    fun with(later: FetchedRow): FetchedRow = FetchedRow(
        seq = later.seq,
        uid = uid,
        flags = later.flags ?: flags,
        arrived = later.arrived ?: arrived,
        size = later.size ?: size,
        envelope = later.envelope ?: envelope,
        structure = later.structure ?: structure,
        sections = sections + later.sections,
        origins = origins + later.origins,
    )
}

/** [subject] is as sent: it may hold encoded words or bytes in no stated character set. */
class Envelope(val subject: ByteArray?, val from: Address?)

class Address(val name: ByteArray?, val mailbox: ByteArray?, val host: ByteArray?)

internal fun readRow(seq: Long, values: List<Value>): FetchedRow {
    val items = (values.firstOrNull() as? Value.Group)?.items ?: return FetchedRow(seq)
    val named = HashMap<String, Value>()
    val sections = HashMap<String, ByteArray>()
    val origins = HashMap<String, Long>()
    for (i in 0 until items.size - 1 step 2) {
        val name = (items[i] as? Value.Word)?.text?.uppercase() ?: continue
        val value = items[i + 1]
        val section = SECTION.matchEntire(name)
        if (section == null) {
            named[name] = value
        } else {
            sections[section.groupValues[1]] = when (value) {
                is Value.Text -> value.bytes
                Value.Nil -> ByteArray(0)
                else -> continue
            }
            origins[section.groupValues[1]] = section.groupValues[2].ifEmpty { "0" }.toLongOrNull() ?: -1
        }
    }
    return FetchedRow(
        seq = seq,
        uid = named["UID"]?.asNumber(),
        flags = (named["FLAGS"] as? Value.Group)?.items?.mapNotNull { it.asText()?.lowercase() }?.toSet(),
        arrived = named["INTERNALDATE"]?.asText()?.let(::parseInternalDate),
        size = named["RFC822.SIZE"]?.asNumber(),
        envelope = named["ENVELOPE"]?.let(::readEnvelope),
        structure = named["BODYSTRUCTURE"]?.let(::readBodyStructure),
        sections = sections,
        origins = origins,
    )
}

/** Ten fields: date, subject, from, sender, reply-to, to, cc, bcc, in-reply-to, message-id. */
private fun readEnvelope(value: Value): Envelope? {
    val fields = (value as? Value.Group)?.items ?: return null
    if (fields.size < 10) return null
    val senders = (fields[2] as? Value.Group)?.items.orEmpty()
    return Envelope((fields[1] as? Value.Text)?.bytes, senders.firstNotNullOfOrNull(::readAddress))
}

/** Name, route, mailbox, host. The start and the end of a group have no host and are not addresses. */
private fun readAddress(value: Value): Address? {
    val fields = (value as? Value.Group)?.items ?: return null
    if (fields.size < 4 || fields[3] !is Value.Text) return null
    return Address((fields[0] as? Value.Text)?.bytes, (fields[2] as? Value.Text)?.bytes, (fields[3] as Value.Text).bytes)
}

/** The one format of INTERNALDATE: "02-Feb-2026 18:30:00 -0600", its day padded with a zero or a space. */
internal fun parseInternalDate(text: String): Instant? {
    val g = INTERNAL_DATE.matchEntire(text)?.groupValues ?: return null
    val month = MONTHS.indexOf(g[2].lowercase()) + 1
    val offset = (g[8].toInt() * 60 + g[9].toInt()) * if (g[7] == "-") -60 else 60
    return try {
        LocalDateTime.of(g[3].toInt(), month, g[1].trim().toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt())
            .toInstant(ZoneOffset.ofTotalSeconds(offset))
    } catch (impossible: DateTimeException) {
        null
    }
}

private val SECTION = Regex("""BODY\[(.*)](?:<(\d+)>)?""")
private val INTERNAL_DATE = Regex("""([ \d]?\d)-([A-Za-z]{3})-(\d{4}) (\d\d):(\d\d):(\d\d) ([+-])(\d\d)(\d\d)""")
private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
