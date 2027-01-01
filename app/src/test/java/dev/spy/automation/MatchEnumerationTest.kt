package dev.spy.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MatchEnumerationTest {
    private val red = 0xffff0000.toInt()
    private val blue = 0xff0000ff.toInt()
    private val white = -1

    @Test fun denseColorRunsStopAtLookaheadAndCountWithoutCollecting() {
        val data = Pixels(100, 100, IntArray(10000) { red })
        val first = data.colorMatches(red, 0, emptyList(), 1) {}
        assertEquals(listOf(Point(0, 0)), first.points)
        val found = data.colorMatches(red, 0, emptyList(), 1001) {}
        assertEquals(1001, found.count)
        assertEquals(Point(0, 10), found.points.last())
        val all = data.colorMatches(red, 0, emptyList(), 0) {}
        assertEquals(10000, all.count)
        assertTrue(all.points.isEmpty())
        assertEquals(0, data.colorMatches(blue, 0, emptyList(), 0) {}.count)
        assertThrows(IllegalArgumentException::class.java) { Matches(1002) }
    }

    @Test fun overlappingTemplatesCountOncePerOrigin() {
        val data = Pixels(4, 2, IntArray(8) { white })
        val tile = Pixels(2, 2, intArrayOf(white, 0, 0, white))
        val found = data.imageMatches(tile, 0, 4) {}
        assertEquals(listOf(Point(1, 1), Point(2, 1), Point(3, 1)), found.points)
        val count = data.imageMatches(tile, 0, 0) {}
        assertEquals(3, count.count)
        assertTrue(count.points.isEmpty())
        assertEquals(2, data.imageMatches(tile, 0, 2) {}.count)
        assertEquals(0, tile.imageMatches(data, 0, 0) {}.count)
    }

    @Test fun randomOffsetsAgreeWithBruteForce() {
        val rng = Random(504)
        val palette = intArrayOf(red, blue, white)
        repeat(200) {
            val w = rng.nextInt(2, 14)
            val h = rng.nextInt(2, 12)
            val data = Pixels(w, h, IntArray(w * h) { palette.random(rng) })
            val base = palette.random(rng)
            val offsets = List(rng.nextInt(1, 4)) {
                ColorOffset(rng.nextInt(-3, 4), rng.nextInt(-3, 4), palette.random(rng))
            }
            val points = buildList {
                for (y in 0 until h) for (x in 0 until w) {
                    if (data.data[y * w + x] != base) continue
                    val match = offsets.all { (dx, dy, rgb) ->
                        x + dx in 0 until w && y + dy in 0 until h &&
                            data.data[(y + dy) * w + x + dx] == rgb
                    }
                    if (match) add(Point(x, y))
                }
            }
            assertEquals(points, data.colorMatches(base, 0, offsets, 1001) {}.points)
            assertEquals(points.size, data.colorMatches(base, 0, offsets, 0) {}.count)
            assertEquals(points.take(2), data.colorMatches(base, 0, offsets, 2) {}.points)
        }
    }

    @Test fun largeOperationsStayCancellable() {
        val frame = Pixels(512, 512, IntArray(512 * 512) { blue })
        var checkpoints = 0
        assertThrows(InterruptedException::class.java) {
            frame.colorMatches(blue, 0, List(64) { ColorOffset(0, 0, blue) }, 0) {
                if (++checkpoints == 4) throw InterruptedException()
            }
        }
        checkpoints = 0
        assertThrows(InterruptedException::class.java) {
            frame.imageMatches(Pixels(8, 8, IntArray(64) { blue }), 0, 0) {
                if (++checkpoints == 9) throw InterruptedException()
            }
        }
    }
}
