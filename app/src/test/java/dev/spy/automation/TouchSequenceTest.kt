package dev.spy.automation

import org.junit.Assert.*
import org.junit.Test

class TouchSequenceTest {
    @Test fun staggeredFingersPreserveEachTimingAndReusedIdCreatesANewStroke() {
        val input = TouchSequence(3, 10)
        input.down(7, 0)
        input.sample(7, Point(100, 200))
        input.down(2, 35)
        input.sample(2, Point(300, 270))
        input.sample(7, Point(90, 210), 170)
        input.down(7, 180)
        input.sample(7, Point(115, 202), 225)
        input.sample(2, Point(320, 253), 250)
        val tracks = input.finish()
        assertEquals(listOf(0L, 35L, 180L), tracks.map { it.start })
        assertEquals(listOf(170L, 215L, 45L), tracks.map { it.duration })
        val script = RecordedScript("test.example", 1080, 1920)
        script.append(tracks, 320)
        val expected = "gestureTracks({{0,170,{{100,200},{90,210}}},{35,215,{{300,270},{320,253}}},{180,45,{{115,202}}}})"
        assertTrue(script.source().contains(expected))
    }

    @Test fun boundedSamplingPreservesStartAndEndAndSingleTapCompatibility() {
        val input = TouchSequence(2, 10)
        input.down(0, 0)
        repeat(2000) { input.sample(0, Point(it, 150)) }
        input.sample(0, Point(1999, 151), 2300)
        val track = input.finish().single()
        assertTrue(track.points.size in 2..64)
        assertEquals(Point(0,150), track.points.first())
        assertEquals(Point(1999,151), track.points.last())
        val tap = TouchSequence(3, 10)
        tap.down(0, 0)
        tap.sample(0, Point(50,50))
        tap.sample(0, Point(51,50), 120)
        assertEquals(TimedTrack(0,60,listOf(Point(50,50))), tap.finish().single())
    }

    @Test fun maximumPointCountAndLongCoordinatesStayWithinLibraryBudget() {
        val script = RecordedScript("a".repeat(255), 65535, 65535)
        val step = List(10) { TimedTrack(4999, 5001, List(12) { Point(65534, 65534) }) }
        repeat(99) { script.append(step, 30000) }
        val tooLarge = List(10) { TimedTrack(0, 1, List(13) { Point(65534, 65534) }) }
        assertFalse(script.fits(tooLarge))
        script.append(step, 30000)
        assertEquals(100, script.size)
        assertTrue(script.source().encodeToByteArray().size < 256 * 1024)
    }

    @Test fun rejectsPartialTimedOutAndExcessStrokes() {
        val input = TouchSequence(1, 2)
        input.down(9, 0)
        input.down(4, 4)
        assertThrows(IllegalArgumentException::class.java) { input.down(3, 8) }
        assertThrows(IllegalArgumentException::class.java) { input.finish() }
        assertThrows(IllegalArgumentException::class.java) { TimedTrack(20, 9981, listOf(Point(1,1))) }
        assertThrows(IllegalArgumentException::class.java) { TimedTrack(-1, 50, listOf(Point(1,1))) }
        assertThrows(IllegalArgumentException::class.java) { TimedTrack(1, 0, listOf(Point(1,1))) }
        assertThrows(IllegalArgumentException::class.java) { TimedTrack(1, 1, emptyList()) }
    }
}
