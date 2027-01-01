package dev.spy.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ScreenFramesTest {
    private var next = 0
    private var window = 7
    private val released = mutableListOf<Int>()
    private val frames = ScreenFrames({ ++next }, { window }, { released += it })

    @Test fun oneFramePerBatchAndExplicitRefresh() {
        frames.keep(true)
        assertEquals(1, next)
        repeat(10) { assertEquals(1, frames.read { it }) }
        assertEquals(101, frames.owned { it + 100 })
        assertEquals(emptyList<Int>(), released)
        frames.keep(true)
        assertEquals(listOf(1), released)
        assertEquals(2, frames.read { it })
        frames.keep(false)
        assertEquals(3, frames.read { it })
        assertEquals(4, frames.owned { error("temporary should transfer ownership") })
        frames.close()
        assertEquals(listOf(1, 2, 3), released)
    }

    @Test fun changingWindowInvalidatesUntilAnExplicitDecision() {
        frames.keep(true)
        window++
        assertThrows(IllegalStateException::class.java) { frames.read { it } }
        assertEquals(listOf(1), released)
        window--
        assertThrows(IllegalStateException::class.java) { frames.owned { it } }
        assertEquals(1, next)
        frames.keep(true)
        assertEquals(2, frames.read { it })
        frames.close()
        frames.close()
        assertEquals(listOf(1, 2), released)
    }

    @Test fun interruptedCaptureAndTemporaryErrorsReleaseExactlyOnce() {
        val race = ScreenFrames({ window++; ++next }, { window }, { released += it })
        assertThrows(IllegalStateException::class.java) { race.keep(true) }
        assertEquals(listOf(1), released)
        race.close()
        assertThrows(InterruptedException::class.java) {
            race.read<Unit> { throw InterruptedException() }
        }
        assertEquals(listOf(1, 2), released)
    }

    @Test fun revokedAccessWhileReadingReleasesRetainedData() {
        val guarded = ScreenFrames({ ++next }, { check(window > 0); window }, { released += it })
        guarded.keep(true)
        window = 0
        assertThrows(IllegalStateException::class.java) { guarded.read { it } }
        assertEquals(listOf(1), released)
        guarded.close()
        assertEquals(listOf(1), released)
    }
}
