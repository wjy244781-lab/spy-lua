package dev.spy

import java.time.Instant
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class ScriptScheduleTest {
    private val monday = ZonedDateTime.parse("2026-03-02T09:00:00+08:00[Asia/Shanghai]")
    private fun next(plan: ScriptSchedule, now: ZonedDateTime = monday): ZonedDateTime =
        Instant.ofEpochMilli(plan.rearm(now).nextAt).atZone(now.zone)

    @Test fun dailyAndWeekdayPlanningUsesTheNextFutureMinute() {
        assertEquals(monday.plusMinutes(1), next(ScriptSchedule("a.lua", "09:01")))
        assertEquals(monday.plusDays(1), next(ScriptSchedule("a.lua", "09:00")))
        assertEquals(monday.plusWeeks(1), next(ScriptSchedule("a.lua", "09:00", 1)))
        assertEquals(monday.plusDays(2), next(ScriptSchedule("a.lua", "09:00", 1 or 4)))
        assertEquals(monday.plusDays(5), next(ScriptSchedule("a.lua", "09:00", ScriptSchedule.WEEKEND)))
        assertEquals(0L, ScriptSchedule("a.lua", "09:00", enabled = false).rearm(monday).nextAt)
    }

    @Test fun rejectsInvalidTimesAndEmptyOrOutOfRangeWeekMasks() {
        for (time in listOf("9:00", "24:00", "00:60", "12:45:00")) {
            assertThrows(IllegalArgumentException::class.java) { ScriptSchedule("a.lua", time) }
        }
        for (days in listOf(-1, 0, 128)) {
            assertThrows(IllegalArgumentException::class.java) { ScriptSchedule("a.lua", "12:00", days) }
        }
    }

    @Test fun overlappingActiveMinutesConflictEvenAcrossScripts() {
        val existing = ScriptSchedule("a.lua", "10:00", ScriptSchedule.WEEKDAYS)
        val clash = ScriptSchedule("b.lua", "10:00", 1 or 64)
        val list = listOf(existing)
        assertThrows(IllegalArgumentException::class.java) { clash.validateAgainst(list) }
        clash.copy(enabled = false).validateAgainst(list)
        clash.copy(days = ScriptSchedule.WEEKEND).validateAgainst(list)
        clash.copy(time = "10:01").validateAgainst(list)
        existing.copy(days = ScriptSchedule.EVERY_DAY).validateAgainst(list)
    }

    @Test fun skipKeepsPreviousStartAndAnAlreadyConsumedDateCannotRepeat() {
        val first = ScriptSchedule("a.lua", "09:00").rearm(monday.minusSeconds(1))
        assertTrue(first.dueAt(monday.toInstant().toEpochMilli()))
        val started = first.advance(monday, "已启动", true)
        assertFalse(started.dueAt(monday.toInstant().toEpochMilli()))
        val skipped = started.advance(monday.plusDays(1), "跳过 · 设备未解锁")
        assertEquals(monday.toInstant().toEpochMilli(), skipped.lastStarted)
        assertEquals(monday.plusDays(1).toInstant().toEpochMilli(), skipped.lastAttempt)
        assertEquals(monday.plusDays(2), next(skipped, monday.plusDays(1).minusMinutes(1)))
    }

    @Test fun daylightSavingTransitionsDoNotCreateDuplicateRuns() {
        val spring = ZonedDateTime.parse("2026-03-08T01:30:00-05:00[America/New_York]")
        val gap = next(ScriptSchedule("a.lua", "02:30"), spring)
        assertEquals("03:30", gap.toLocalTime().toString())
        val fall = ZonedDateTime.parse("2026-11-01T01:40:00-04:00[America/New_York]")
        assertEquals(fall.toLocalDate().plusDays(1), next(ScriptSchedule("a.lua", "01:30"), fall).toLocalDate())
    }

    @Test fun editsKeepIdentityAndNewRulesResetPastOutcome() {
        val snapshot = ScriptSchedule("a.lua", "09:00", lastStarted = 12L, result = "已启动")
        val off = snapshot.edit("a.lua", "09:00", 127, false, "", monday)
        assertEquals(12L, off.lastStarted)
        assertEquals(0L, off.nextAt)
        val replacement = snapshot.edit("b.lua", "09:00", 127, true, "dev.demo", monday)
        assertEquals(snapshot.id, replacement.id)
        assertEquals("", replacement.result)
        assertEquals(0L, replacement.lastStarted)
    }
}
