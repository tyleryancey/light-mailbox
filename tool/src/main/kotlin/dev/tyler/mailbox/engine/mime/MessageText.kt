package dev.tyler.mailbox.engine.mime

import dev.tyler.mailbox.engine.Limits

/** The text of one message as it is kept and shown. [cut] means the message has more than this. */
class MessageText(val text: String, val cut: Boolean)

/** A line of nothing but one sign, long enough to need a second line on the phone. */
private fun isRule(line: String): Boolean = line.length > 10 && line[0] in "*-_=#~+" && line.all { it == line[0] }

/** From the bytes of a fetch to text. [bytes] is what came back for [BodyChoice.fetchBytes] of the chosen part. */
fun messageText(bytes: ByteArray, choice: BodyChoice): MessageText {
    val fetchCut = isCut(bytes, choice)
    val decoded = decoded(bytes, choice)
    val text = if (choice.isHtml) {
        htmlToText(decoded, fetchCut)
    } else {
        val lines = decoded.replace("\r\n", "\n").replace('\r', '\n')
        val joined = if (choice.flowed) unflow(lines, choice.delSp) else lines
        val shown = joined.filter { it == '\n' || it == '\t' || !(it.isISOControl() || turnsTextAround(it)) }
        shortAddresses(shown.lineSequence().joinToString("\n") { if (isRule(it.trim())) "---" else it }).trim()
    }
    return upTo(Limits.TEXT_CHARS, text, fetchCut)
}

/** A text file, as its author left it. [bytes] are its first ones, all of them if [isWhole]. */
fun fileText(bytes: ByteArray, charset: String?, isWhole: Boolean): MessageText {
    val isWide = bytes.size > 1 && (bytes[0].toInt() to bytes[1].toInt()).let { it == (-1 to -2) || it == (-2 to -1) }
    val text = decodeText(bytes, if (isWide) "utf-16" else charset, cut = !isWhole).replace("\r\n", "\n").replace('\r', '\n').replace("\t", "  ")
    return upTo(Limits.FILE_CHARS, text.filter { it == '\n' || !(it.isISOControl() || turnsTextAround(it)) }.trimEnd(), !isWhole)
}

private fun upTo(most: Int, text: String, isCut: Boolean): MessageText {
    if (text.length <= most) return MessageText(text, isCut)
    return MessageText(text.substring(0, if (text[most - 1].isHighSurrogate()) most - 1 else most), cut = true)
}

/** Whether the text in [bytes] is little but links, so that the page beside it says more. */
fun isMostlyAddresses(bytes: ByteArray, choice: BodyChoice): Boolean = isMostlyAddresses(decoded(bytes, choice))

/** Whether [page] has at least half as many words as the plain text it would replace. Its pictures may hold the rest, undescribed. */
fun saysEnough(page: MessageText, bytes: ByteArray, choice: BodyChoice): Boolean =
    lettersIn(page.text).let { it > 0 && it * 2 >= lettersIn(decoded(bytes, choice)) }

private fun isCut(bytes: ByteArray, choice: BodyChoice): Boolean = bytes.size >= choice.fetchBytes && choice.size != bytes.size.toLong()

private fun decoded(bytes: ByteArray, choice: BodyChoice): String =
    decodeText(decodeTransfer(choice.encoding, bytes) ?: ByteArray(0), choice.charset, isCut(bytes, choice))
