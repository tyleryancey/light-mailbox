package dev.tyler.mailbox.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class ZoomTest {
    /** A picture that is twice as wide as high, in a square place: it is drawn 400 by 200. */
    private val whole = Zoom(placeWidth = 400f, placeHeight = 400f, width = 400f, height = 200f)

    @Test
    fun aPictureStartsWholeAndStaysInItsPlace() {
        assertEquals(listOf(1f, 0f, 0f), whole.by(1f, 200f, 200f, 90f, -50f).run { listOf(scale, x, y) }, "what is whole cannot be moved")
        assertEquals(1f, whole.by(0.2f, 200f, 200f, 0f, 0f).scale, "nor made smaller")
        assertEquals(6f, whole.by(50f, 200f, 200f, 0f, 0f).scale, "and only so much larger")
    }

    @Test
    fun whatIsUnderTheFingersStaysThere() {
        val near = whole.by(2f, 300f, 200f, 0f, 0f)
        assertEquals(listOf(2f, -100f, 0f), near.run { listOf(scale, x, y) }, "at 300, which is 100 from the middle")
        assertEquals(listOf(2f, -60f, 0f), near.by(1f, 0f, 0f, 40f, 40f).run { listOf(scale, x, y) }, "it moves sideways; it is not higher than its place yet")
        assertEquals(listOf(200f, -200f), listOf(near.by(1f, 0f, 0f, 999f, 0f).x, near.by(1f, 0f, 0f, -999f, 0f).x), "up to its edges")
        assertEquals(200f, whole.by(4f, 200f, 200f, 0f, 999f).y, "and up and down once it is higher")
        assertEquals(-150f, whole.by(4f, 200f, 250f, 0f, 0f).y, "at 250, which is 50 below the middle")
    }

    @Test
    fun twoTapsGoInAndOut() {
        val near = whole.tapped(300f, 200f)
        assertEquals(listOf(2.5f, -150f), listOf(near.scale, near.x), "in, where it was tapped")
        assertEquals(listOf(1f, 0f, 0f), near.tapped(0f, 0f).run { listOf(scale, x, y) }, "and out")
    }

    @Test
    fun aPictureIsFittedOnce() {
        assertEquals(400f to 200f, fitted(2_000, 1_000, 400f, 400f), "a wide one")
        assertEquals(200f to 400f, fitted(1_000, 2_000, 400f, 400f), "a tall one")
        assertEquals(64f to 32f, fitted(32, 16, 400f, 400f), "a small one grows to twice its size and no more")
    }
}
