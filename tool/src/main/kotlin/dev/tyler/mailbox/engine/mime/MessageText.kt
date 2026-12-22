package dev.tyler.mailbox.engine.mime

import dev.tyler.mailbox.engine.Limits

/** The text of one message as it is kept and shown. [cut] means the message has more than this. */
class MessageText(val text: String, val cut: Boolean)

/** From the bytes of a fetch to text. [bytes] is what came back for [BodyChoice.fetchBytes] of the chosen part. */
fun messageText(bytes: ByteArray, choice: BodyChoice): MessageText {
    val fetchCut = bytes.size >= choice.fetchBytes && choice.size != bytes.size.toLong()
    val decoded = decodeText(decodeTransfer(choice.encoding, bytes) ?: ByteArray(0), choice.charset, fetchCut)
    val text = if (choice.isHtml) {
        htmlToText(decoded, fetchCut)
    } else {
        val lines = decoded.replace("\r\n", "\n").replace('\r', '\n')
        val joined = if (choice.flowed) unflow(lines, choice.delSp) else lines
        joined.filter { it == '\n' || it == '\t' || !(it.isISOControl() || turnsTextAround(it)) }.trim()
    }
    if (text.length <= Limits.TEXT_CHARS) return MessageText(text, fetchCut)
    val end = if (text[Limits.TEXT_CHARS - 1].isHighSurrogate()) Limits.TEXT_CHARS - 1 else Limits.TEXT_CHARS
    return MessageText(text.substring(0, end), cut = true)
}
