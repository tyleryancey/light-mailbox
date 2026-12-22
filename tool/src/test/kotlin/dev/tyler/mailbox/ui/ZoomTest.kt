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

    /** Every n-th point of it, so that it is sharp enough to look closer and small enough to hold. */
    @Test
    fun aLargePictureIsThinnedOut() {
        assertEquals(listOf(1, 1, 2, 3), listOf(everyNth(800, 600), everyNth(2_401, 1_800), everyNth(4_032, 3_024), everyNth(8_064, 6_048)), "photos")
        assertEquals(listOf(1, 2), listOf(everyNth(1_080, 8_000), everyNth(1_170, 16_000)), "a long picture of a screen keeps its letters")
        assertEquals(13, everyNth(1, 100_000), "no side longer than the phone can draw")
        assertEquals(listOf(3, null, null), listOf(everyNth(8_000, 8_000), everyNth(8_001, 8_000), everyNth(60_000, 60_000)), "and none that takes too much memory to read")
    }
}
