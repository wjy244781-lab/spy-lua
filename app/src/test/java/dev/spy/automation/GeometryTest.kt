package dev.spy.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {
    @Test fun distinguishesPixelIndicesFromExclusiveEnd() {
        val axis = Axis(1080, 720)
        assertEquals(0, axis.pixel(0))
        assertEquals(360, axis.pixel(540))
        assertEquals(719, axis.pixel(1079))
        assertEquals(720, axis.toPhysical(1080))
        assertEquals(1080, axis.toLogical(720))
        assertEquals(-200, axis.delta(-300))
        assertThrows(IllegalArgumentException::class.java) { axis.pixel(1080) }
        assertThrows(IllegalArgumentException::class.java) { axis.pixel(-1) }
        assertThrows(IllegalArgumentException::class.java) { axis.toLogical(721) }
    }

    @Test fun monotonicCoordinatesStayInsideScreen() {
        for (width in listOf(1, 16, 720, 1080, 1440, 2560)) {
            val axis = Axis(1080, width)
            for (x in 0 until 1080) {
                val pixel = axis.pixel(x)
                assertTrue(pixel in 0 until width)
                if (x > 0) assertTrue(axis.pixel(x - 1) <= pixel)
                if (width >= 1080) assertEquals(x, axis.toLogical(pixel))
            }
        }
    }
}
