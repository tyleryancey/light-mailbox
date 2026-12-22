package dev.tyler.mailbox.ui

/**
 * How a picture lies in its place on the screen. It is drawn [width] by [height] in the middle, then made [scale] times
 * larger and moved by [x] and [y]. No edge of it ever comes further in than it was.
 */
data class Zoom(val placeWidth: Float, val placeHeight: Float, val width: Float, val height: Float, val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f) {

    /** [factor] times as large around the point [atX], [atY] of the place, and moved. */
    fun by(factor: Float, atX: Float, atY: Float, moveX: Float, moveY: Float): Zoom {
        val scale = (this.scale * factor).coerceIn(1f, MOST)
        val grown = scale / this.scale
        val fromX = atX - placeWidth / 2
        val fromY = atY - placeHeight / 2
        return copy(
            scale = scale,
            x = kept(fromX - (fromX - x) * grown + moveX, width * scale, placeWidth),
            y = kept(fromY - (fromY - y) * grown + moveY, height * scale, placeHeight),
        )
    }

    fun tapped(atX: Float, atY: Float): Zoom = if (scale > 1f) copy(scale = 1f, x = 0f, y = 0f) else by(TAPPED, atX, atY, 0f, 0f)

    private fun kept(move: Float, size: Float, place: Float): Float = maxOf(0f, (size - place) / 2).let { room -> if (room == 0f) 0f else move.coerceIn(-room, room) }

    private companion object {
        const val MOST = 6f
        const val TAPPED = 2.5f
    }
}

/** The size at which a picture is whole in its place. A small one is not blown up to fill it. */
fun fitted(width: Int, height: Int, placeWidth: Float, placeHeight: Float): Pair<Float, Float> {
    val scale = minOf(placeWidth / width, placeHeight / height, 2f)
    return width * scale to height * scale
}

/**
 * Every how many-th point of a picture is kept, across and down: enough of them to look closer, and few enough to hold
 * and to draw. Null for one that is not even read. Some kinds of picture are held whole while they are read, whatever is
 * kept: the worst of 64 million points took 550 MB on the phone, for a moment.
 */
fun everyNth(width: Int, height: Int): Int? {
    if (width.toLong() * height > 64_000_000) return null
    return generateSequence(1) { it + 1 }.first { (width / it).toLong() * (height / it) <= 9_000_000 && maxOf(width, height) / it <= 8_192 }
}
