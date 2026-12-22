package dev.tyler.mailbox.engine.mime

import kotlin.test.Test
import kotlin.test.assertEquals

/** What a file is called says nothing sure of what is in it, so its first bytes are asked. */
class SoundInTest {
    private fun hex(text: String) = text.split(' ').map { it.toInt(16).toByte() }.toByteArray()
    private fun number(value: Long, bytes: Int) = ByteArray(bytes) { (value shr (8 * (bytes - 1 - it))).toByte() }
    private fun box(type: String, vararg inside: ByteArray): ByteArray = inside.fold(ByteArray(0)) { all, one -> all + one }.let { number(it.size + 8L, 4) + type.toByteArray(Charsets.ISO_8859_1) + it }
    private fun track(handler: String, entry: String) = box(
        "trak", box("tkhd", ByteArray(84)),
        box(
            "mdia", box("mdhd", ByteArray(24)), box("hdlr", ByteArray(8), handler.toByteArray(), ByteArray(13)),
            box("minf", box("smhd", ByteArray(8)), box("stbl", box("stsd", ByteArray(4), number(1, 4), box(entry, ByteArray(28))))),
        ),
    )
    private val start = box("ftyp", "M4A ".toByteArray(), ByteArray(4))

    private fun said(bytes: ByteArray): String = when (soundIn(bytes.size.toLong()) { at, count ->
        check(at >= 0) { "before the start" }
        if (at >= bytes.size) ByteArray(0) else bytes.copyOfRange(at.toInt(), minOf(at + count, bytes.size.toLong()).toInt())
    }) {
        null -> "nothing"
        SoundIn(canJump = true) -> "jumps"
        else -> "plays"
    }

    @Test
    fun recordingsOfPhones() {
        assertEquals("jumps", said(start + box("moov", box("mvhd", ByteArray(100)), track("soun", "mp4a")) + box("mdat", ByteArray(50))), "the usual one")
        assertEquals("jumps", said(start + box("free") + box("mdat", ByteArray(5_000)) + box("moov", track("soun", "samr"))), "its table at the end")
        assertEquals("jumps", said(start + number(1, 4) + "mdat".toByteArray() + number(66, 8) + ByteArray(50) + box("moov", track("soun", "mp4a"))), "a long size")
        assertEquals("plays", said(start + box("moov", track("soun", "mp4a"), box("mvex", ByteArray(32))) + box("moof")), "in pieces there is no table to jump by")
        assertEquals("jumps", said(start + box("moov", track("vide", "avc1"), track("soun", "mp4a"))), "with pictures beside it")
    }

    /** The player says nothing about these. It counts the seconds and is silent. */
    @Test
    fun whatWouldPlayInSilence() {
        assertEquals("nothing", said(start + box("moov", track("vide", "avc1"))), "only pictures")
        assertEquals("nothing", said(start + box("moov", track("soun", "ac-3"))), "sound this phone cannot read")
        assertEquals("nothing", said(start + box("moov", track("soun", "alac"))), "lossless")
        assertEquals("nothing", said(hex("1A 45 DF A3 01 00 00 00 00 00 00 23")), "a web video")
        assertEquals("nothing", said("RIFF....AVI LIST".toByteArray()), "an old video")
        assertEquals("nothing", said("Dear all, see below.".toByteArray()), "a text")
        assertEquals("nothing", said(ByteArray(0)), "no bytes")
        assertEquals("nothing", said(ByteArray(9_000)), "only zeros")
    }

    @Test
    fun theOthers() {
        assertEquals("jumps", said(hex("FF FB 90 64 00 00 00 00")), "MP3")
        assertEquals("jumps", said("ID3".toByteArray() + hex("04 00 00 00 00 01 02") + ByteArray(130) + ByteArray(700) + hex("FF FB 90 64")), "behind its names and some zeros")
        assertEquals("plays", said(hex("FF F1 50 80 02 1F FC 21")), "an AAC stream")
        assertEquals("plays", said("ID3".toByteArray() + hex("04 00 00 00 00 00 05") + ByteArray(5) + hex("FF F1 50 80")), "also behind names")
        assertEquals("plays", said("#!AMR\n".toByteArray() + ByteArray(20)), "AMR")
        assertEquals("jumps", said("RIFF....WAVEfmt ".toByteArray()), "WAV")
        assertEquals("jumps", said("OggS".toByteArray() + ByteArray(20)), "OGG")
        val about = hex("10 00 10 00 00 00 00 00 00 00 0A C4 42")
        assertEquals("jumps", said("fLaC".toByteArray() + hex("80 00 00 22") + about.copyOf(13) + hex("F0 00 01 00 00") + ByteArray(16)), "FLAC of a known length")
        assertEquals("plays", said("fLaC".toByteArray() + hex("80 00 00 22") + about.copyOf(13) + hex("F0 00 00 00 00") + ByteArray(16)), "and of none")
    }

    /** Made by strangers, so any of it can be a lie. */
    @Test
    fun brokenBoxesEnd() {
        assertEquals("nothing", said(start + number(3, 4) + "moov".toByteArray() + ByteArray(40)), "a box smaller than its own head")
        assertEquals("nothing", said(start + number(4, 4) + box("moov", track("soun", "mp4a"))), "with a good one inside its head")
        assertEquals("nothing", said(start + number(1, 4) + "mdat".toByteArray() + number(Long.MAX_VALUE, 8) + ByteArray(40)), "larger than anything")
        assertEquals("nothing", said(start + number(1, 4) + "mdat".toByteArray() + number(-5, 8) + ByteArray(40)), "less than nothing")
        assertEquals("nothing", said(start + number(900, 4) + "moov".toByteArray() + ByteArray(10)), "cut off")
        assertEquals("nothing", said((1..60_000).fold(java.io.ByteArrayOutputStream().apply { write(start) }) { all, _ -> all.apply { write(box("free")) } }.toByteArray() + box("moov", track("soun", "mp4a"))), "more boxes than any real file")
        var deep = track("soun", "mp4a")
        repeat(2_000) { deep = box("trak", deep) }
        assertEquals("nothing", said(start + box("moov", deep)), "boxes in boxes")
    }
}
