package dev.spy

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.ZonedDateTime
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScheduleDeviceTest {
    private val token = UUID.randomUUID().toString()
    private val first = "test-$token.lua"
    private val other = "test-b-$token.lua"
    private val renamed = "test-c-$token.lua"

    @Before fun setUp() {
        assumeTrue(TaskReceiver.schedules().isEmpty() && Spy.state == "idle" && !Spy.recording)
        Spy.save(first, "return")
        Spy.save(other, "return")
    }

    @After fun cleanUp() {
        for (name in listOf(first, other, renamed)) {
            if (name in Spy.scripts()) Spy.delete(name)
        }
    }

    @Test fun oldConfigurationMigratesExactlyOnce() {
        assertTrue(Spy.prefs.edit().remove(ScheduleStore.KEY)
            .putString("script", first).putString("time", "18:42").commit())
        TaskReceiver.restore(Spy.context)
        TaskReceiver.restore(Spy.context)
        val migrated = TaskReceiver.schedules().single()
        assertEquals(first, migrated.script)
        assertEquals("18:42", migrated.time)
        assertEquals(ScriptSchedule.EVERY_DAY, migrated.days)
        assertTrue(migrated.enabled && migrated.nextAt > 0)
        assertFalse(Spy.prefs.contains("script"))
        assertFalse(Spy.prefs.contains("time"))
        Spy.schedule("", "")
        assertTrue(TaskReceiver.schedules().isEmpty())
    }

    @Test fun enableConflictsAndMultipleReferencesTrackFileChanges() {
        TaskReceiver.save(first, "10:30", ScriptSchedule.WEEKDAYS, true)
        TaskReceiver.save(first, "10:30", ScriptSchedule.WEEKEND, true)
        val secondary = TaskReceiver.save(other, "10:30", 1, false)
        assertTrue(Spy.isScheduled(other))
        assertThrows(IllegalArgumentException::class.java) { TaskReceiver.enable(secondary.id, true) }
        Spy.rename(first, renamed)
        assertEquals(2, TaskReceiver.schedules().count { it.script == renamed })
        assertFalse(Spy.isScheduled(first))
        Spy.delete(renamed)
        assertEquals(secondary.id, TaskReceiver.schedules().single().id)
        TaskReceiver.enable(secondary.id, true)
        assertTrue(TaskReceiver.schedules().single().enabled)
        TaskReceiver.enable(secondary.id, false)
        assertEquals(0L, TaskReceiver.schedules().single().nextAt)
        TaskReceiver.remove(secondary.id)
        assertFalse(Spy.isScheduled(other))
    }

    @Test fun staleOrOutOfScopeDeliveriesAreConsumedWithoutLaunching() {
        val now = ZonedDateTime.now()
        val at = now.toInstant().toEpochMilli()
        val stale = ScriptSchedule(first, "11:00", target = Spy.target, nextAt = at - 3_601_000)
        val changed = ScriptSchedule(other, "12:00", target = Spy.target + ".changed", nextAt = at - 1000)
        synchronized(Spy) {
            ScheduleStore.write(listOf(stale, changed))
            TaskReceiver.deliver(Spy.context, now)
            val result = TaskReceiver.schedules()
            assertTrue(result.all { it.nextAt > at && it.lastStarted == 0L && it.lastAttempt == at })
            assertTrue(result.first().result.contains("延迟"))
            assertTrue(result.last().result.contains("目标应用"))
            assertEquals("idle", Spy.state)
            TaskReceiver.deliver(Spy.context, now)
            assertEquals(result, TaskReceiver.schedules())
        }
    }

    @Test fun recordingPreventsAConcurrentRunAndSkippedTaskDoesNotRetry() {
        synchronized(Spy) {
            assumeTrue(Spy.pairCode.isEmpty() && Spy.state == "idle" && !Spy.recording)
            val now = ZonedDateTime.now()
            val at = now.toInstant().toEpochMilli()
            val plan = ScriptSchedule(first, "08:00", target = Spy.target, nextAt = at - 1)
            Spy.setRecorder(true)
            try {
                ScheduleStore.write(listOf(plan))
                TaskReceiver.deliver(Spy.context, now)
            } finally {
                Spy.setRecorder(false)
            }
            val skipped = TaskReceiver.schedules().single()
            assertTrue(skipped.result.contains("录制"))
            assertTrue(skipped.nextAt > at)
            assertEquals(0L, skipped.lastStarted)
            TaskReceiver.deliver(Spy.context, now)
            assertEquals(skipped, TaskReceiver.schedules().single())
            assertEquals("idle", Spy.state)
        }
    }
}
