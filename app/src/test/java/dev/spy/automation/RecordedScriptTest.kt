package dev.spy.automation

import org.junit.Test
import org.junit.Assert.*

class RecordedScriptTest {
    @Test fun recordsSingleFingerActionsAndPauses() {
        val script = RecordedScript("com.example.app", 480, 800)
        script.add(listOf(Point(50, 100)), 60L, 0)
        script.add(listOf(Point(200, 300)), 550L, 12)
        script.add(listOf(Point(200, 300), Point(220, 480), Point(250, 650)), 380L, 60000)
        val src = script.source()
        assertEquals(3, script.size)
        assertTrue(src.contains("currentPackage() == target"))
        assertTrue(src.contains("width == 480 and height == 800"))
        assertTrue(src.contains("tap(50, 100)"))
        assertTrue(src.contains("sleep(120)"))
        assertTrue(src.contains("longPress(200, 300, 550)"))
        assertTrue(src.contains("sleep(30000)"))
        assertTrue(src.contains("gesture({{200,300},{220,480},{250,650}}, 380)"))
    }

    @Test fun rejectsInvalidTracksPackagesAndLimits() {
        assertThrows(IllegalArgumentException::class.java) { RecordedScript("a\"\"", 480, 800) }
        val data = RecordedScript("com.example.app", 480, 800)
        assertThrows(IllegalArgumentException::class.java) { data.add(listOf(Point(480, 700)), 100L, 0) }
        assertThrows(IllegalArgumentException::class.java) { data.add(emptyList(), 100L, 0) }
        repeat(100) { data.add(listOf(Point(200, 200)), 60L, 120L) }
        assertThrows(IllegalArgumentException::class.java) { data.add(listOf(Point(100, 200)), 60L, 120L) }
    }
}
