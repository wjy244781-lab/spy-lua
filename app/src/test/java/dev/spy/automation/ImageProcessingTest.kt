package dev.spy.automation

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.random.Random

class ImageProcessingTest {
    private fun gray(level: Int) = -0x1000000 or (level * 0x010101)

    @Test fun scalesAreAppliedBeforeRoundingAndLargerTemplatesCanShrinkToFit() {
        val axis = Axis(5, 8)
        assertEquals(2, axis.scaledLength(3, 0.5))
        assertEquals(8, axis.scaledLength(10, 0.5))
        assertEquals(1, axis.scaledLength(1, 0.25))
    }

    @Test fun statisticsIgnoreTransparentTemplatePixelsAndHandleFlatImages() {
        val values = Pixels(3, 1, intArrayOf(gray(25), gray(225), 0x7f000000))
        val stats = PixelStats().collect(values) {}
        assertEquals(125.0, stats.mean, 0.0)
        assertEquals(100.0, stats.deviation, 0.0)
        assertEquals(25, stats.min)
        assertEquals(225, stats.max)
        assertEquals(25, stats.threshold())
        PixelFilter("otsu").apply(values) {}
        assertArrayEquals(intArrayOf(gray(0), gray(255), 0x7f000000), values.data)
        assertEquals(127, PixelStats().collect(Pixels(1, 1, intArrayOf(-1))) {}.threshold())
        assertThrows(IllegalArgumentException::class.java) {
            PixelStats().collect(Pixels(2, 1, intArrayOf(0, 1))) {}
        }
    }

    @Test fun grayscaleFixedThresholdAndInvertPreserveAlpha() {
        val pixels = Pixels(3, 1, intArrayOf(0xffff0000.toInt(), 0xff00ff00.toInt(), 0x800000ff.toInt()))
        PixelFilter("gray").apply(pixels) {}
        assertArrayEquals(intArrayOf(gray(76), gray(150), 0x801d1d1d.toInt()), pixels.data)
        PixelFilter("binary", threshold = 76, invert = true).apply(pixels) {}
        assertArrayEquals(intArrayOf(-1, gray(0), 0x80ffffff.toInt()), pixels.data)
    }

    @Test fun adaptiveWindowMatchesBruteForceIncludingClippedEdgesAndMasks() {
        val rng = Random(400)
        repeat(70) {
            val w = rng.nextInt(1, 16)
            val h = rng.nextInt(1, 16)
            val input = IntArray(w * h) { if (rng.nextInt(5) == 0) 0 else gray(rng.nextInt(256)) }
            val r = rng.nextInt(1, 10)
            val bias = rng.nextInt(-64, 65)
            val invert = rng.nextBoolean()
            val image = Pixels(w, h, input.copyOf())
            PixelFilter("adaptive", radius = r, bias = bias, invert = invert).apply(image) {}
            val expected = IntArray(w * h) { i ->
                val x = i % w
                val y = i / w
                var sum = 0
                var count = 0
                for (v in maxOf(0, y-r)..minOf(h-1, y+r)) for (u in maxOf(0, x-r)..minOf(w-1, x+r)) {
                    val argb = input[v * w + u]
                    if (argb < 0) {
                        sum += argb and 255
                        count++
                    }
                }
                val white = ((input[i] and 255) + bias) * count > sum
                (input[i] and -0x1000000) or (if (white != invert) 0xffffff else 0)
            }
            assertArrayEquals(expected, image.data)
        }
    }

    @Test fun directionalSearchAndColorDeviationsAreIndependent() {
        val pixels = Pixels(3, 2, IntArray(6) { gray(100) })
        val expected = listOf(Point(0,0), Point(2,0), Point(0,1), Point(2,1))
        for ((idx, order) in ScanOrder.values().withIndex()) {
            val query = Pixels(1, 1, intArrayOf(gray(100)))
            assertEquals(expected[idx], pixels.imageMatches(query, 0, 1, order) {}.points.single())
            assertEquals(expected[idx], pixels.colorMatches(gray(100), 0, emptyList(), 1, order) {}.points.single())
        }
        fun result(main: Int, offset: Int?) = pixels.colorMatches(0x656664, 0,
            listOf(ColorOffset(-1, 0, 0x646469, offset)), 1, ScanOrder.TOP_LEFT, main) {}.points
        assertEquals(listOf(Point(1, 0)), result(0x010200, 0x000005))
        assertEquals(emptyList<Point>(), result(0x010100, 0x000005))
        assertEquals(emptyList<Point>(), result(0x010200, 0x000004))
        assertEquals(emptyList<Point>(), result(0xffffff, null))
    }

    @Test fun invalidOptionsAndStoppedScriptsFailCleanly() {
        assertThrows(IllegalArgumentException::class.java) { PixelFilter("wrong") }
        assertThrows(IllegalArgumentException::class.java) { PixelFilter("binary", threshold = 256) }
        assertThrows(IllegalArgumentException::class.java) { PixelFilter("adaptive", radius = 0) }
        for (mode in listOf("gray", "binary", "otsu", "adaptive")) {
            assertThrows(InterruptedException::class.java) {
                PixelFilter(mode).apply(Pixels(1, 1, intArrayOf(-1))) { throw InterruptedException() }
            }
        }
    }
}
