package dev.spy.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class VisionTest {
    private val red = 0xffff0000.toInt()
    private val green = 0xff00ff00.toInt()
    private val blue = 0xff0000ff.toInt()
    private val black = 0xff000000.toInt()
    private val frame = Pixels(
        4, 3,
        intArrayOf(
            red, black, black, red,
            blue, green, red, black,
            black, red, blue, green,
        ),
    )

    @Test fun similarityUsesWorstChannelAndIgnoresAlpha() {
        assertEquals(25, Pixels.tolerance(0.9))
        assertEquals(25, Pixels.tolerance(90.0))
        assertEquals(0, Pixels.tolerance(100.0))
        assertEquals(0, Pixels.tolerance(1.0))
        assertEquals(255, Pixels.tolerance(0.0))
        assertTrue(Pixels.near(red, 0xff0000, 0))
        assertTrue(Pixels.near(red, 0xe61919, 25))
        assertFalse(Pixels.near(red, 0xe51919, 25))
        assertFalse(Pixels.near(red, 0xff1a00, 25))
        assertFalse(Pixels.near(red, 0xff001a, 25))
        assertThrows(IllegalArgumentException::class.java) { Pixels.tolerance(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { Pixels.tolerance(-0.01) }
        assertThrows(IllegalArgumentException::class.java) { Pixels.tolerance(101.0) }
    }

    @Test fun colorSearchHonoursEdgesAndOffsets() {
        assertEquals(Point(0, 0), frame.findColor(red, 0, emptyList()) {})
        assertEquals(Point(2, 1), frame.findColor(red, 0, listOf(
            ColorOffset(-1, 0, green), ColorOffset(0, 1, blue)
        )) {})
        assertEquals(Point(3, 2), frame.findColor(green, 0, listOf(
            ColorOffset(-1, 0, blue), ColorOffset(-2, 0, red)
        )) {})
        // Red at the right edge must not match blue at the start of the next row.
        assertNull(frame.findColor(red, 0, listOf(ColorOffset(1, 0, blue), ColorOffset(-1, 0, black), ColorOffset(0, 1, black))) {})
        assertNull(frame.findColor(red, 0, listOf(ColorOffset(4, 0, red))) {})
        assertNull(frame.findColor(red, 0, listOf(ColorOffset(-5, 0, red))) {})
        assertNull(frame.findColor(0xabcdef, 1, emptyList()) {})
    }

    @Test fun templateSearchReturnsCenterAndHonoursMaskAndLastCandidate() {
        val repeated = Pixels(2, 2, intArrayOf(red, black, blue, green))
        assertEquals(Point(1, 1), frame.findImage(repeated, 0) {})
        val lastOnly = Pixels(4, 3, frame.data.copyOf().apply { this[0] = blue })
        assertEquals(Point(3, 2), lastOnly.findImage(repeated, 0) {})
        assertEquals(Point(2, 1), frame.findImage(Pixels(2, 2, intArrayOf(black, 0, green, red)), 0) {})
        assertEquals(Point(0, 0), frame.findImage(Pixels(1, 1, intArrayOf(red)), 0) {})
        assertNull(frame.findImage(Pixels(5, 1, IntArray(5) { red }), 0) {})
        assertNull(frame.findImage(Pixels(1, 1, intArrayOf(-1)), 0) {})
        assertThrows(IllegalArgumentException::class.java) {
            frame.findImage(Pixels(1, 1, intArrayOf(0x7fffffff)), 0) {}
        }
    }

    @Test fun candidatePrefilterDoesNotMissOrAcceptWrongMatches() {
        val rng = Random(321)
        val palette = intArrayOf(red, black, green, blue, -1)
        repeat(200) {
            val source = Pixels(6, 5, IntArray(30) { palette.random(rng) })
            val tw = rng.nextInt(1, 7)
            val th = rng.nextInt(1, 6)
            val startX = rng.nextInt(0, 7 - tw)
            val startY = rng.nextInt(0, 6 - th)
            val needle = IntArray(tw * th) { i ->
                when {
                    i != 0 && rng.nextInt(3) == 0 -> 0
                    rng.nextInt(9) == 0 -> palette.random(rng)
                    else -> source.data[(startY + i / tw) * 6 + startX + i % tw]
                }
            }
            val tolerance = rng.nextInt(0, 256)
            var expected: Point? = null
            search@ for (y in 0..5 - th) for (x in 0..6 - tw) {
                if (needle.indices.all { i ->
                        val actual = source.data[(y + i / tw) * 6 + x + i % tw]
                        needle[i] >= 0 || Pixels.near(needle[i], actual, tolerance)
                    }) {
                    expected = Point(x + tw / 2, y + th / 2)
                    break@search
                }
            }
            assertEquals(expected, source.findImage(Pixels(tw, th, needle), tolerance) {})
        }
    }

    @Test fun scanCanBeCancelled() {
        assertThrows(InterruptedException::class.java) {
            frame.findColor(red, 0, emptyList()) { throw InterruptedException() }
        }
        assertThrows(InterruptedException::class.java) {
            frame.findImage(frame, 0) { throw InterruptedException() }
        }
    }
}
