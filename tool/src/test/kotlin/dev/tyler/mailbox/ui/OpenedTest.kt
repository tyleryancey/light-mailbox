package dev.tyler.mailbox.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpenedTest {
    private class Fake(override var position: Long = 0, override var duration: Long = 60_000) : Player {
        val did = ArrayList<String>()
        override var isPlaying = false
        override var hasEnded = false
        private fun note(what: String) { check("release" !in did) { "used after its release" }; did += what }
        override fun play() { note("play"); isPlaying = true }
        override fun pause() { note("pause"); isPlaying = false }
        override fun seekTo(ms: Long) { note("to $ms"); position = ms; hasEnded = false }
        override fun release() = note("release")
    }

    private fun file() = File.createTempFile("opened", null).apply { deleteOnExit() }

    @Test
    fun oneButtonPlaysAndPauses() {
        val player = Fake()
        val opened = Opened().apply { keep(player) }
        assertEquals(emptyList(), player.did, "never by itself")
        opened.press(); opened.press()
        player.hasEnded = true
        opened.press()
        assertEquals(listOf("play", "pause", "to 0", "play"), player.did, "and at its end it starts over")
    }

    @Test
    fun aJumpStaysWithin() {
        val player = Fake(position = 50_000)
        val opened = Opened().apply { keep(player) }
        opened.jump(15_000); opened.jump(-15_000)
        player.position = 4_000
        opened.jump(-15_000)
        assertEquals(listOf("to 60000", "to 45000", "to 0"), player.did, "its start and its end")
        player.did.clear(); player.hasEnded = true; player.position = 60_000
        opened.jump(-15_000)
        assertEquals(listOf("pause", "to 45000"), player.did, "from its end it goes back without a sound")
        player.did.clear(); player.duration = 0
        opened.jump(15_000)
        assertEquals(emptyList(), player.did, "no length, no jump")
    }

    /** The bar can be touched until the next picture of the screen is drawn. */
    @Test
    fun nothingHappensOnceItIsLeft() {
        val player = Fake()
        val file = file()
        val opened = Opened().apply { keep(file); keep(player) }
        opened.end(); opened.end(); opened.press(); opened.jump(15_000); opened.pause()
        assertEquals(listOf("release"), player.did, "once, and nothing after it")
        assertFalse(file.exists(), "and the file is gone")
    }

    @Test
    fun whatComesTooLateIsNotKept() {
        val opened = Opened().apply { end() }
        val player = Fake()
        val file = file()
        opened.keep(file); opened.keep(player)
        assertEquals(listOf("release"), player.did, "the sound")
        assertFalse(file.exists(), "the file")
    }

    @Test
    fun aSecondTakesThePlaceOfTheFirst() {
        val (one, two) = file() to file()
        val (first, second) = Fake() to Fake()
        val opened = Opened().apply { keep(one); keep(first); keep(two); keep(second) }
        assertFalse(one.exists(), "only one file")
        assertTrue(two.exists(), "the newer one")
        assertEquals(listOf("release"), first.did, "and one sound")
        opened.pause()
        assertEquals(listOf("pause"), second.did, "that is stopped when it is left")
    }

    /** The system can close the tool's window without a word to its screens. */
    @Test
    fun onlyOneIsEverOpen() {
        val lost = Fake()
        Opened.next().keep(lost)
        val player = Fake()
        Opened.next().keep(player)
        assertEquals(listOf("release"), lost.did, "the next one ends it")
        Opened.endLast()
        assertEquals(listOf("release"), player.did, "and so does a new start")
    }
}
