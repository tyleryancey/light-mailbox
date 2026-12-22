package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.mime.fileName

/**
 * One part of a message, as the server describes it. Types, encodings and parameter names are in lower case.
 * [section] is the number a FETCH uses for the part's content.
 */
sealed class Part(
    val section: String,
    val type: String,
    val subtype: String,
    val disposition: String?,
    /** Null without one. */
    val fileName: String?,
) {
    val hasFileName: Boolean get() = fileName != null

    class Leaf(
        section: String,
        type: String,
        subtype: String,
        disposition: String?,
        fileName: String?,
        val parameters: Map<String, String>,
        val encoding: String,
        /** Bytes before decoding, as declared. */
        val size: Long,
        /** Lines, which only a text has. */
        val lines: Long?,
    ) : Part(section, type, subtype, disposition, fileName)

    class Multi(section: String, subtype: String, disposition: String?, fileName: String?, val children: List<Part>) :
        Part(section, "multipart", subtype, disposition, fileName)

    /** A part whose description cannot be read. It keeps its place, so that the numbers of the others hold. */
    class Unknown(section: String) : Part(section, "", "", null, null)

    /** A forwarded message. [body] is null when its inside is not described, or not readably. */
    class Message(section: String, subtype: String, disposition: String?, fileName: String?, val body: Part?, val size: Long = 0) :
        Part(section, "message", subtype, disposition, fileName)
}

/** Null when the structure cannot be read or has too many parts: the message then has no text to show. */
internal fun readBodyStructure(value: Value): Part? = StructureReader().run {
    whole(value, section = "").takeIf { parts <= Limits.BODY_PARTS }
}

private class StructureReader {
    var parts = 0
        private set

    /** A whole message: a multipart's children are numbered from [section] itself, a single part is number 1 in it. */
    fun whole(value: Value, section: String): Part? {
        val isMulti = (value as? Value.Group)?.items?.firstOrNull() is Value.Group
        return part(value, if (isMulti) section else child(section, 1))
    }

    private fun child(section: String, number: Int): String = if (section.isEmpty()) "$number" else "$section.$number"

    private fun part(value: Value, section: String): Part? {
        val items = (value as? Value.Group)?.items ?: return null
        parts += 1
        if (parts > Limits.BODY_PARTS) return null
        return if (items.firstOrNull() is Value.Group) multipart(items, section) else single(items, section)
    }

    private fun multipart(items: List<Value>, section: String): Part? {
        val bodies = items.takeWhile { it is Value.Group }
        val children = ArrayList<Part>()
        for ((i, body) in bodies.withIndex()) children.add(part(body, child(section, i + 1)) ?: Part.Unknown(child(section, i + 1)))
        val subtype = (items.getOrNull(bodies.size) as? Value.Text)?.latin1()?.lowercase() ?: return null
        val (disposition, named) = disposition(items.getOrNull(bodies.size + 2))
        return Part.Multi(section, subtype, disposition, named.or(fileName(parameters(items.getOrNull(bodies.size + 1)), "name")), children)
    }

    /** Type, subtype, parameters, id, description, encoding, size; then fields that depend on the type; then extensions. */
    private fun single(items: List<Value>, section: String): Part? {
        if (items.size < 7) return null
        val type = items[0].asText()?.lowercase() ?: return null
        val subtype = items[1].asText()?.lowercase() ?: return null
        val parameters = parameters(items[2])
        val isMessage = type == "message" && (subtype == "rfc822" || subtype == "global")
        val described = isMessage && items.getOrNull(7) is Value.Group && items.getOrNull(8) is Value.Group
        // Extensions start with an MD5, then the disposition.
        val extensions = when {
            described -> 10
            type == "text" && items.getOrNull(7)?.asNumber() != null -> 8
            else -> 7
        }
        val (disposition, named) = disposition(items.getOrNull(extensions + 1))
        val fileName = named.or(fileName(parameters, "name"))
        if (isMessage) {
            val body = if (described) whole(items[8], section) else null
            return Part.Message(section, subtype, disposition, fileName, body, items[6].asNumber() ?: 0)
        }
        val encoding = items[5].asText()?.lowercase() ?: "7bit"
        return Part.Leaf(section, type, subtype, disposition, fileName, parameters, encoding, items[6].asNumber() ?: 0, lines = if (extensions == 8) items[7].asNumber() else null)
    }

    private fun disposition(value: Value?): Pair<String?, String?> {
        val items = (value as? Value.Group)?.items ?: return null to null
        return items.firstOrNull()?.asText()?.lowercase() to fileName(parameters(items.getOrNull(1)), "filename")
    }

    private fun parameters(value: Value?): Map<String, String> {
        val items = (value as? Value.Group)?.items ?: return emptyMap()
        val found = LinkedHashMap<String, String>()
        for (i in 0 until items.size - 1 step 2) {
            val name = items[i].asText()?.lowercase() ?: continue
            found.putIfAbsent(name, items[i + 1].asText() ?: continue)
        }
        return found
    }

    /** The other name counts when this one is missing or says nothing. */
    private fun String?.or(other: String?): String? = this?.ifEmpty { null } ?: other ?: this
}
