package dev.tyler.mailbox.engine.mime

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.imap.Part

/** The one part of a message worth fetching, and how to read it. */
class BodyChoice(
    val section: String,
    val isHtml: Boolean,
    val charset: String?,
    val encoding: String,
    /** Bytes in all, as declared, before decoding. */
    val size: Long,
    val flowed: Boolean,
    val delSp: Boolean,
) {
    /** HTML gets more, because a page of markup can come before its first word. */
    val fetchBytes: Int get() = if (isHtml) Limits.HTML_FETCH_BYTES else Limits.PLAIN_FETCH_BYTES
}

/** [choice] is null when the message has nothing that can be shown as text. */
class BodyPlan(val choice: BodyChoice?, val attachments: Int)

/** Decides from the structure alone, before any content is fetched. */
fun planBody(root: Part): BodyPlan {
    val leaf = pick(root)
    val choice = leaf?.let {
        val isHtml = it.subtype == "html"
        BodyChoice(
            section = it.section,
            isHtml = isHtml,
            charset = it.parameters["charset"],
            encoding = it.encoding,
            size = it.size,
            flowed = !isHtml && it.parameters["format"].equals("flowed", ignoreCase = true),
            delSp = it.parameters["delsp"].equals("yes", ignoreCase = true),
        )
    }
    return BodyPlan(choice, countAttachments(root, leaf))
}

private fun pick(part: Part): Part.Leaf? {
    if (part.disposition == "attachment") return null
    return when (part) {
        is Part.Leaf -> part.takeIf { it.type == "text" && (it.subtype == "plain" || it.subtype == "html") && isReadableTransfer(it.encoding) }
        is Part.Multi -> when (part.subtype) {
            "encrypted" -> null
            "alternative" -> pickAlternative(part.children.mapNotNull(::pick))
            else -> {
                val found = part.children.mapNotNull(::pick)
                found.find { !isBlank(it) } ?: found.firstOrNull()
            }
        }
        is Part.Message, is Part.Unknown -> null
    }
}

/** Nothing in it but line ends, which are two bytes each. */
private fun isBlank(part: Part.Leaf): Boolean = part.size == 0L || (part.lines != null && part.size <= part.lines * 2)

/** Plain text wins, unless it is only a stub that says to look at the HTML. */
private fun pickAlternative(found: List<Part.Leaf>): Part.Leaf? {
    val plain = found.find { it.subtype == "plain" }
    val html = found.find { it.subtype == "html" }
    if (plain == null || html == null) return plain ?: html
    val isStub = isBlank(plain) || (plain.size < STUB_BYTES && html.size > plain.size * STUB_FACTOR)
    return if (isStub) html else plain
}

/**
 * Parts that are attached or have a file name, without [shown]. What is inside a forwarded message is not counted, nor
 * are the pictures of a page: those come [withPage], in one "related" group. That a part calls itself "inline" says
 * nothing, since phones send real photos so.
 */
private fun countAttachments(part: Part, shown: Part?, withPage: Boolean = false): Int = when {
    part === shown -> 0
    part.disposition == "attachment" -> 1
    withPage && part.type == "image" -> 0
    part.hasFileName -> 1
    part is Part.Multi -> part.children.sumOf { countAttachments(it, shown, withPage = part.subtype == "related") }
    else -> 0
}

private const val STUB_BYTES = 200
private const val STUB_FACTOR = 10
