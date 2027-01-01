package dev.spy.automation

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class GlyphReaderTest {
    private val zero = Glyph("0", listOf("111", "101", "111"))
    private val one = Glyph("1", listOf("010", "110", "010"))
    private fun source(vararg rows: String): GlyphReader {
        val data = rows.joinToString("").map { if (it == '1') 0xff000000.toInt() else -1 }.toIntArray()
        return GlyphReader(Pixels(rows[0].length, rows.size, data), null, 0, 127, false) {}
    }

    @Test fun sortsByReadingOrderAndClipsAfterMatching() {
        val reader = source("0100111", "1100101", "0100111", "0000000", "1110000", "1010000", "1110000")
        val found = reader.read(listOf(zero, one), 0, 10)
        assertEquals("10\n0", found.text)
        assertEquals(listOf(0, 4, 0), found.hits.map { it.x })
        assertEquals(listOf(0, 0, 4), found.hits.map { it.y })
        assertFalse(found.more)
        val limited = reader.read(listOf(zero, one), 0, 1)
        assertTrue(limited.more)
        assertEquals("1", limited.text)
    }

    @Test fun wildcardsAndHammingDistanceAndBetterOverlappingCandidate() {
        val patched = source("110", "110", "010")
        assertTrue(patched.read(listOf(one), 0, 10).hits.isEmpty())
        val hit = patched.read(listOf(one), 1, 10).hits.single()
        assertEquals(1, hit.errors)
        assertEquals(8.0 / 9.0, hit.score, 0.0001)
        val ignored = Glyph("图标", listOf("?10", "110", "010"))
        assertEquals("图标", patched.read(listOf(one, ignored), 1, 10).text)
    }

    @Test fun full64BitWindowPreservesHighBitAndIgnoresNextRow() {
        val row = "0".repeat(63) + "1"
        val reader = source(row, "1" + "0".repeat(63))
        assertEquals(row, reader.rows()[0])
        assertEquals("X", reader.read(listOf(Glyph("X", listOf(row))), 0, 1).text)
        assertTrue(source("00", "00").read(listOf(zero), 0, 10).hits.isEmpty())
    }

    @Test fun foregroundColourToleranceAndInversion() {
        fun reader(invert: Boolean) = GlyphReader(
            Pixels(3, 1, intArrayOf(0x33cc68, 0x30cc66, 0x33cc69)), 0x33cc66, 2, 127, invert
        ) {}
        assertEquals(listOf("100"), reader(false).rows())
        assertEquals(listOf("011"), reader(true).rows())
    }

    @Test fun validatesPatternsDensityAndCancellation() {
        for (bad in listOf(listOf("111"), listOf("110", "01"), listOf("0!1"), listOf("0" + "1".repeat(64)))) {
            assertThrows(IllegalArgumentException::class.java) { Glyph("x", bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { source("111").read(listOf(zero), 1, 10) }
        val dense = source("01".repeat(8300))
        assertThrows(IllegalArgumentException::class.java) { dense.read(listOf(Glyph("x", listOf("01"))), 0, 10) }
        assertThrows(CancellationException::class.java) {
            GlyphReader(Pixels(1, 1, intArrayOf(0)), null, 0, 127, false) { throw CancellationException() }
        }
    }
}
