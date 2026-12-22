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

/**
 * [choice] is null when the message has nothing that can be shown as text. [instead] is the page beside a chosen plain
 * text, for when that turns out to be little but links.
 */
class BodyPlan(val choice: BodyChoice?, val instead: BodyChoice?, val files: List<Attached>)

/** Decides from the structure alone, before any content is fetched. */
fun planBody(root: Part): BodyPlan {
    val leaf = pick(root)
    val page = leaf?.takeIf { it.subtype == "plain" }?.let { pageBeside(root, it) }
    return BodyPlan(leaf?.let(::choice), page?.let(::choice), files(root, leaf))
}

private fun choice(part: Part.Leaf): BodyChoice {
    val isHtml = part.subtype == "html"
    return BodyChoice(
        section = part.section,
        isHtml = isHtml,
        charset = part.parameters["charset"],
        encoding = part.encoding,
        size = part.size,
        flowed = !isHtml && part.parameters["format"].equals("flowed", ignoreCase = true),
        delSp = part.parameters["delsp"].equals("yes", ignoreCase = true),
    )
}

private fun pageBeside(part: Part, plain: Part.Leaf): Part.Leaf? {
    if (part !is Part.Multi) return null
    val found = if (part.subtype == "alternative") part.children.mapNotNull(::pick) else emptyList()
    return found.takeIf { plain in it }?.find { it.subtype == "html" } ?: part.children.firstNotNullOfOrNull { pageBeside(it, plain) }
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
 * Parts that are attached or have a file name, without [shown]. What is inside a forwarded message is not looked at.
 * The pictures of a page come [withPage], in one "related" group; the smallest are logos and spacers. That a part
 * calls itself "inline" says nothing, since phones send real photos so.
 */
private fun files(part: Part, shown: Part?, withPage: Boolean = false): List<Attached> = when {
    part === shown -> emptyList()
    part.disposition == "attachment" -> listOf(attached(part))
    withPage && part.type == "image" -> listOf(attached(part, inPage = true)).filter { it.bytes >= LOGO_BYTES }
    part.hasFileName -> listOf(attached(part))
    part is Part.Multi -> part.children.flatMap { files(it, shown, withPage = part.subtype == "related") }
    else -> emptyList()
}

private fun attached(part: Part, inPage: Boolean = false): Attached {
    val leaf = part as? Part.Leaf
    val size = leaf?.size ?: (part as? Part.Message)?.size ?: 0
    return Attached(part.section, part.fileName.orEmpty(), "${part.type}/${part.subtype}", leaf?.encoding.orEmpty(), size, leaf?.parameters?.get("charset"), inPage)
}

private const val LOGO_BYTES = 10_000
private const val STUB_BYTES = 200
private const val STUB_FACTOR = 10
