package dev.spy

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.spy.runtime.LuaMachine
import dev.spy.system.AdvancedCatalog
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DebugDeviceTest {
    private val name = "断点检查.lua"

    private fun await(ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 4500
        while (!ready() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(10)
        assertTrue(Spy.logs().joinToString("\n"), ready())
    }

    @After fun stop() {
        Spy.stop()
        await { Spy.state == "idle" }
    }

    @Test fun compileOnlyReportsLineAndDoesNotRun() {
        val before = Spy.logs()
        assertNull(LuaMachine.syntax(name, "log('unexpected')\nerror('unexpected')"))
        assertEquals(before, Spy.logs())
        val issue = LuaMachine.syntax(name, "local a = 0\nlocal = 1")
        assertTrue(issue, issue?.contains(":2:") == true)
        assertThrows(IllegalArgumentException::class.java) { LuaMachine.syntax(name, "x\u0000y") }
    }

    @Test fun allExamplesCompileAndAllPublishedFunctionsArePresent() {
        for (file in Spy.context.assets.list("samples").orEmpty()) {
            val code = Spy.context.assets.open("samples/$file").bufferedReader().use { it.readText() }
            assertNull(file, LuaMachine.syntax(file, code))
        }
        val exported = AdvancedCatalog.exports(Spy.context)
        val checks = (0 until exported.length()).joinToString("\n") { i ->
            val op = exported.getString(i)
            "assert(type($op)=='function', '$op')"
        }
        Spy.run(name, checks + "\nlog('catalog-ok', _VERSION)")
        await { Spy.state == "idle" }
        assertTrue(Spy.logs().any { it.contains("catalog-ok") && it.contains("Lua 5.4") })
    }

    @Test fun breaksBeforeEffectStepsAndResumes() {
        val tag = "debug-step-" + SystemClock.elapsedRealtime()
        val seq = Spy.breakSequence
        Spy.run(name, "local n=2\nlog('$tag-a')\nn=n+1\nlog('$tag-b', n)", breaks = setOf(2,4))
        await { Spy.state == "paused" && Spy.breakLine == 2 }
        assertFalse(Spy.logs().any { it.contains(tag) })
        Spy.resume(step = true)
        await { Spy.state == "paused" && Spy.breakLine == 3 }
        assertTrue(Spy.logs().any { it.contains("$tag-a") })
        Spy.resume()
        await { Spy.state == "paused" && Spy.breakLine == 4 }
        assertEquals(seq + 3, Spy.breakSequence)
        assertFalse(Spy.logs().any { it.contains("$tag-b") })
        Spy.resume()
        await { Spy.state == "idle" }
        assertTrue(Spy.logs().any { it.contains("$tag-b\t3") })
        assertEquals(0, Spy.breakLine)
    }

    @Test fun stopWhileAtBreakpointLeavesNoEffects() {
        Spy.run(name, "log('never-at-breakpoint')", breaks = setOf(1))
        await { Spy.breakLine == 1 }
        Spy.stop()
        await { Spy.state == "idle" }
        assertFalse(Spy.logs().any { it.contains("never-at-breakpoint") })
        assertEquals(0, Spy.breakLine)
    }

    @Test fun localsUseNoMetamethodsAndClearOnResume() {
        Spy.run(name, """
            local function example(input)
                local t = setmetatable({}, {__tostring=function() error("hidden") end})
                local n = input + 1
                return n, t
            end
            local label = "中文"
            example(10)
        """.trimIndent(), breaks = setOf(4))
        await { Spy.breakLine == 4 }
        val snapshot = Spy.variables
        for (text in listOf("input = 10", "n = 11", "t = table", "#1", "label = \"中文\"")) {
            assertTrue(snapshot, text in snapshot)
        }
        assertFalse(snapshot in Spy.logs())
        Spy.resume()
        await { Spy.state == "idle" }
        assertEquals("", Spy.variables)
    }

    @Test fun historyStoresMetadataOnly() {
        val enabled = Spy.prefs.getBoolean("historyEnabled", true)
        try {
            Spy.prefs.edit().putBoolean("historyEnabled", true).apply()
            Spy.run(name, "log('test-private-data')", "手机调试")
            await { Spy.state == "idle" }
            val rows = RunHistory.list()
            val row = rows.getJSONObject(rows.length() - 1)
            assertFalse(row.toString().contains("test-private-data"))
            assertEquals("手机调试", row.getString("source"))
            assertEquals("完成", row.getString("result"))
            Spy.prefs.edit().putBoolean("historyEnabled", false).apply()
            Spy.run(name, "return")
            await { Spy.state == "idle" }
            assertEquals(rows.toString(), RunHistory.list().toString())
        } finally { Spy.prefs.edit().putBoolean("historyEnabled", enabled).apply() }
    }
}
