package dev.tyler.mailbox.engine.mime

/** A sound the phone can play. One without a table of its places starts over at every jump, so it gets none. */
data class SoundIn(val canJump: Boolean)

/**
 * What a file of [size] bytes holds, by the bytes themselves; [read] gives fewer than asked for at the end. Null when
 * there is no sound in it that was heard on the phone. The player cannot be asked: with a sound it has no decoder for,
 * or with only pictures, it counts the seconds in silence and reports nothing.
 */
fun soundIn(size: Long, read: (at: Long, count: Int) -> ByteArray): SoundIn? {
    val at = pastNames(read)
    val head = read(at, 42)
    fun says(word: String, from: Int = 0) = head.text(from, word.length) == word
    return when {
        says("fLaC") -> SoundIn(canJump = head.size >= 26 && (head[21].toInt() and 0x0F or head[22].toInt() or head[23].toInt() or head[24].toInt() or head[25].toInt()) != 0)
        says("OggS") -> SoundIn(canJump = true)
        says("RIFF") && says("WAVE", 8) -> SoundIn(canJump = true)
        says("#!AMR") -> SoundIn(canJump = false)
        head.size >= 2 && head[0] == 0xFF.toByte() && head[1].toInt() and 0xE0 == 0xE0 -> SoundIn(canJump = head[1].toInt() and 0x06 != 0)
        head.text(4, 4) in FIRST_BOXES -> Boxes(size, read).sound()
        else -> null
    }
}

/** The names of a song and its singer can stand before it, and be followed by zeros. */
private fun pastNames(read: (Long, Int) -> ByteArray): Long {
    val head = read(0, 10)
    if (head.size < 10 || head.text(0, 3) != "ID3") return 0
    val at = 10 + (6..9).fold(0L) { all, i -> (all shl 7) or (head[i].toLong() and 0x7F) }
    return at + maxOf(0, read(at, 4_096).indexOfFirst { it != 0.toByte() })
}

/** The boxes of an MP4 or 3GP file. Its maker can write any size into them, so only so many are looked at. */
private class Boxes(private val size: Long, private val read: (Long, Int) -> ByteArray) {
    private var left = 2_000

    private class Box(val type: String, val from: Long, val end: Long)

    fun sound(): SoundIn? {
        val table = inside(0, size).firstOrNull { it.type == "moov" } ?: return null
        val parts = inside(table).toList()
        if (parts.none { it.type == "trak" && isHeard(it) }) return null
        return SoundIn(canJump = parts.none { it.type == "mvex" })
    }

    private fun isHeard(track: Box): Boolean {
        val media = inside(track).firstOrNull { it.type == "mdia" } ?: return false
        val kinds = inside(media).firstOrNull { it.type == "minf" }
            ?.let { minf -> inside(minf).firstOrNull { it.type == "stbl" } }
            ?.let { stbl -> inside(stbl).firstOrNull { it.type == "stsd" } } ?: return false
        return read(kinds.from + 12, 4).text(0, 4) in HEARD
    }

    private fun inside(box: Box) = inside(box.from, box.end)

    private fun inside(from: Long, end: Long): Sequence<Box> = sequence {
        var at = from
        while (at + 8 <= end && left-- > 0) {
            val head = read(at, 16)
            if (head.size < 8) break
            val short = head.number(0, 4)
            val isLong = short == 1L
            if (isLong && head.size < 16) break
            val length = if (isLong) head.number(8, 8) else if (short == 0L) end - at else short
            val name = if (isLong) 16 else 8
            if (length < name || length > end - at) break
            yield(Box(head.text(4, 4), at + name, at + length))
            at += length
        }
    }
}

private fun ByteArray.text(from: Int, count: Int): String = if (size < from + count) "" else String(this, from, count, Charsets.ISO_8859_1)
private fun ByteArray.number(from: Int, count: Int): Long = (from until from + count).fold(0L) { all, i -> (all shl 8) or (this[i].toLong() and 0xFF) }

private val FIRST_BOXES = setOf("ftyp", "moov", "mdat", "free", "skip", "wide")

/** AAC and MP3, the two of phone calls, Opus and FLAC. */
private val HEARD = setOf("mp4a", ".mp3", "samr", "sawb", "Opus", "fLaC")
