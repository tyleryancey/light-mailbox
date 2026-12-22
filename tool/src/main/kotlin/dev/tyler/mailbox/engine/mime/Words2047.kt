package dev.tyler.mailbox.engine.mime

import java.io.ByteArrayOutputStream

/**
 * A header as people are to read it: encoded words such as "=?utf-8?Q?Caf=C3=A9?=" decoded, on one line.
 *
 * Looser than RFC 2047 where real mail is. A word counts wherever it stands, even inside quotes. Neighbours in
 * one character set are joined as bytes first, because senders split words in the middle of a character. Bytes
 * outside any word are read as UTF-8, or else as windows-1252.
 */
fun decodeWords(header: ByteArray): String {
    val text = String(header, Charsets.ISO_8859_1)
    val out = StringBuilder()
    val pending = ByteArrayOutputStream()
    var pendingLabel: String? = null
    fun flush() {
        pendingLabel?.let { out.append(decodeText(pending.toByteArray(), it)) }
        pendingLabel = null
        pending.reset()
    }
    var plainFrom = 0
    while (true) {
        val word = nextWord(text, plainFrom) ?: break
        val between = text.substring(plainFrom, word.start)
        // White space between two words only separates them.
        if (pendingLabel == null || between.isNotBlank()) {
            flush()
            out.append(decodeText(between.toByteArray(Charsets.ISO_8859_1), null))
        }
        if (pendingLabel != word.label) flush()
        pendingLabel = word.label
        pending.write(word.bytes, 0, word.bytes.size)
        plainFrom = word.end
    }
    flush()
    out.append(decodeText(text.substring(plainFrom).toByteArray(Charsets.ISO_8859_1), null))
    return oneLine(out.toString())
}

private class Word(val start: Int, val end: Int, val label: String, val bytes: ByteArray)

/** The first encoded word at or after [from]. Its form is "=?", label, "?", B or Q, "?", text, "?=". */
private fun nextWord(text: String, from: Int): Word? {
    var start = text.indexOf("=?", from)
    while (start >= 0) {
        val labelEnd = text.indexOf('?', start + 2)
        val textFrom = labelEnd + 3
        // Without this end there is no word here and none further on.
        val end = if (labelEnd < 0) -1 else text.indexOf("?=", textFrom)
        if (end < 0) return null
        val label = text.substring(start + 2, labelEnd)
        if (label.length in 1..MAX_LABEL && label.none { it.isWhitespace() } && text[labelEnd + 2] == '?') {
            val body = text.substring(textFrom, end).toByteArray(Charsets.ISO_8859_1)
            when (text[labelEnd + 1]) {
                'Q', 'q' -> return Word(start, end + 2, cleanLabel(label), decodeQ(body))
                'B', 'b' -> return Word(start, end + 2, cleanLabel(label), decodeBase64(body))
            }
        }
        start = text.indexOf("=?", start + 2)
    }
    return null
}

/** Quoted-printable as RFC 2047 has it: an underscore is a space, and there are no lines. */
private fun decodeQ(body: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(body.size)
    var i = 0
    while (i < body.size) {
        val c = body[i].toInt()
        if (c == '='.code && hexValue(body, i + 1) >= 0 && hexValue(body, i + 2) >= 0) {
            out.write(hexValue(body, i + 1) * 16 + hexValue(body, i + 2))
            i += 3
        } else {
            out.write(if (c == '_'.code) ' '.code else c)
            i += 1
        }
    }
    return out.toByteArray()
}

private const val MAX_LABEL = 64
