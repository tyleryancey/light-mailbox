package dev.tyler.mailbox.engine.mime

enum class FileKind { PICTURE, SOUND, TEXT, PDF, VIDEO, OTHER }

/** A file that came with a message, as its structure describes it. [inPage]: a picture that the text was written around. */
data class Attached(
    val section: String,
    val name: String,
    /** Such as "image/jpeg", in lower case. */
    val type: String,
    val encoding: String,
    /** As declared, before decoding. Servers have been seen to get it wrong. */
    val encodedSize: Long,
    val charset: String? = null,
    val inPage: Boolean = false,
) {
    /** About how large the file itself is. Base64 has 57 bytes in a line of 78. */
    val bytes: Long get() = if (encoding.trim() == "base64") (encodedSize * 57 + 77) / 78 else encodedSize

    /** By its type. The name counts only when the type says nothing. */
    val kind: FileKind get() = when {
        type.startsWith("image/") -> FileKind.PICTURE
        type.startsWith("audio/") -> FileKind.SOUND
        type in TEXTS -> FileKind.TEXT
        type == "application/pdf" -> FileKind.PDF
        type.startsWith("video/") -> FileKind.VIDEO
        type in UNTOLD -> ENDINGS[ending]?.first ?: FileKind.OTHER
        else -> FileKind.OTHER
    }

    /** Whether this phone can show or play it. Each kind was tried on one. */
    val opens: Boolean get() = isReadableTransfer(encoding) && (type in OPENED || (type in UNTOLD && ENDINGS[ending]?.second == true))

    /** A sound without a table of its places can only be played from its start. */
    val canJump: Boolean get() = type !in STREAMS && !(type in UNTOLD && (ending == "aac" || ending == "amr"))

    private val ending: String get() = name.substringAfterLast('.', "").lowercase()
}

private val TEXTS = setOf("text/plain", "text/csv", "text/calendar", "application/ics")
private val STREAMS = setOf("audio/aac", "audio/x-aac", "audio/aacp", "audio/amr")
private val OPENED = TEXTS + STREAMS +
    setOf("jpeg", "jpg", "pjpeg", "png", "x-png", "gif", "webp", "heic", "heif", "bmp", "x-ms-bmp").map { "image/$it" } +
    setOf("mp4", "x-m4a", "m4a", "mpeg", "mp3", "wav", "x-wav", "wave", "vnd.wave", "ogg", "opus", "flac", "x-flac", "3gpp").map { "audio/$it" }
private val UNTOLD = setOf("application/octet-stream", "binary/octet-stream", "application/binary", "application/x-unknown")

/** What a name says of a file, and whether such a file opens here. */
private val ENDINGS = HashMap<String, Pair<FileKind, Boolean>>().apply {
    fun read(kind: FileKind, opens: Boolean, vararg endings: String) = endings.forEach { put(it, kind to opens) }
    read(FileKind.PICTURE, true, "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp")
    read(FileKind.PICTURE, false, "svg", "tif", "tiff")
    read(FileKind.SOUND, true, "m4a", "mp3", "aac", "wav", "ogg", "opus", "flac", "amr", "3gp")
    read(FileKind.SOUND, false, "aif", "aiff", "caf", "wma", "mid")
    read(FileKind.TEXT, true, "txt", "csv", "ics")
    read(FileKind.PDF, false, "pdf")
    read(FileKind.VIDEO, false, "mp4", "mov", "m4v")
}

/**
 * The file name among [parameters], whose [key] is "filename" or "name". Null when there is none, and empty when there
 * is one that cannot be read. RFC 2231 has two more forms: "name*" with its character set in front, and "name*0",
 * "name*1" and so on for one in pieces, any of which can be in the first form.
 */
internal fun fileName(parameters: Map<String, String>, key: String): String? {
    if (parameters.keys.none { it == key || it.startsWith("$key*") }) return null
    val coded = parameters["$key*"]
    val name = when {
        coded != null -> joined(listOf(coded to true))
        "$key*0" in parameters || "$key*0*" in parameters ->
            joined(generateSequence(0) { it + 1 }.map { i -> parameters["$key*$i*"]?.let { it to true } ?: parameters["$key*$i"]?.let { it to false } }.takeWhile { it != null }.map { it!! }.toList())
        else -> decodeWords(parameters[key].orEmpty().toByteArray(Charsets.ISO_8859_1))
    }
    return shortName(oneLine(name))
}

/** Each piece with whether it is coded. The character set stands in front of the first, as in "utf-8'en'". */
private fun joined(pieces: List<Pair<String, Boolean>>): String {
    val out = java.io.ByteArrayOutputStream()
    var label: String? = null
    pieces.forEachIndexed { i, (piece, isCoded) ->
        var text = piece
        if (i == 0 && isCoded && piece.count { it == '\'' } >= 2) {
            label = piece.substringBefore('\'')
            text = piece.substringAfter('\'').substringAfter('\'')
        }
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        var at = 0
        while (at < bytes.size) {
            val high = if (isCoded && bytes[at].toInt() == '%'.code) hexValue(bytes, at + 1) else -1
            val low = if (high >= 0) hexValue(bytes, at + 2) else -1
            out.write(if (low >= 0) high * 16 + low else bytes[at].toInt())
            at += if (low >= 0) 3 else 1
        }
    }
    // Without a character set it may still hold encoded words, which is wrong but done.
    return if (label.isNullOrEmpty()) decodeWords(out.toByteArray()) else decodeText(out.toByteArray(), label)
}

/** A long name keeps its end, which says what it is. */
private fun shortName(name: String): String {
    if (name.length <= MAX_NAME) return name
    val end = name.takeLast(NAME_END).dropWhile { it.isLowSurrogate() }
    return name.take(MAX_NAME - NAME_END - 1).dropLastWhile { it.isHighSurrogate() } + "\u2026" + end
}

private const val MAX_NAME = 100
private const val NAME_END = 20
