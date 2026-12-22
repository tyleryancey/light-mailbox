package dev.tyler.mailbox.ui

import java.io.File

/** What is needed of the SDK's player, which only the phone can make. */
interface Player {
    val position: Long
    val duration: Long
    val isPlaying: Boolean
    val hasEnded: Boolean
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun release()
}

/**
 * What the file screen holds: one file, and its sound if it is one. Once it has ended it keeps nothing and does nothing,
 * whoever still asks: the old screen can be touched until the next one is drawn. Only for the main thread.
 */
class Opened {
    private var file: File? = null
    private var player: Player? = null
    private var hasEnded = false

    fun keep(stored: File) {
        file?.delete()
        if (hasEnded) stored.delete() else file = stored
    }

    fun keep(made: Player) {
        player?.release()
        if (hasEnded) made.release() else player = made
    }

    fun press() {
        val player = player ?: return
        if (player.isPlaying) return player.pause()
        if (player.hasEnded) player.seekTo(0)
        player.play()
    }

    fun jump(by: Long) {
        val player = player ?: return
        val length = player.duration
        if (length <= 0) return
        // At its end it still wants to play, and would at once.
        if (player.hasEnded) player.pause()
        player.seekTo((player.position + by).coerceIn(0, length))
    }

    fun pause() {
        player?.pause()
    }

    fun end() {
        hasEnded = true
        player?.release()
        player = null
        file?.delete()
        file = null
    }

    companion object {
        private var last: Opened? = null

        /** For a new file screen. There is only ever one, so an earlier one was lost without a word. */
        fun next(): Opened {
            endLast()
            return Opened().also { last = it }
        }

        fun endLast() {
            last?.end()
            last = null
        }
    }
}
