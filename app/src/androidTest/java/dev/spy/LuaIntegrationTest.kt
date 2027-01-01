package dev.spy

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.spy.ui.MainActivity
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LuaIntegrationTest {
    private val id = "test-" + UUID.randomUUID()
    private val file = "$id.lua"

    @Before fun setup() {
        require(Spy.state == "idle")
        Spy.clearLogs()
    }

    @After fun teardown() {
        Spy.stop()
        idle()
        if (file in Spy.scripts()) Spy.delete(file)
    }

    private fun idle() {
        val end = SystemClock.elapsedRealtime() + 5000
        while (Spy.state != "idle" && SystemClock.elapsedRealtime() < end) SystemClock.sleep(20)
        assertEquals("idle", Spy.state)
    }

    private fun run(code: String): String {
        Spy.run("测试.lua", code)
        idle()
        return Spy.logs().joinToString("\n")
    }

    @Test fun interpreterAndModule() {
        Spy.save(file, "return { n = 21 }")
        val text = run("""
            local mod = require("$id")
            assert(mod == require("$id"))
            assert(io == nil and os == nil and debug == nil and _host == nil)
            assert(load == nil and loadfile == nil and package == nil)
            print(_VERSION, "中文🙂", mod.n * 2)
        """.trimIndent())
        assertTrue(text, text.contains("Lua 5.4\t中文🙂\t42"))
    }

    @Test fun launcherSurvivesRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.recreate()
            activity.onActivity { assertNotNull(it.window.decorView) }
        }
    }

    @Test fun dailyAlarmTracksRenamesAndDeletion() {
        org.junit.Assume.assumeTrue(Spy.scheduleName.isEmpty())
        val newName = "renamed-" + file
        try {
            Spy.save(file, "return")
            Spy.schedule(file, "12:15")
            assertEquals(file, Spy.scheduleName)
            Spy.rename(file, newName)
            assertEquals(newName, Spy.scheduleName)
            assertEquals("12:15", Spy.scheduleTime)
            Spy.delete(newName)
            assertTrue(Spy.scheduleName.isEmpty())
        } finally {
            if (newName in Spy.scripts()) Spy.delete(newName)
            if (Spy.scheduleName in listOf(file, newName)) Spy.schedule("", "")
        }
    }

    @Test fun errorsReportFileAndLine() {
        val text = run("local n = 2\nerror('预期错误')")
        assertTrue(text, text.contains("测试.lua:2: 预期错误"))
        assertTrue(run("log('recovered')").contains("recovered"))
    }

    @Test fun noPathTraversalOrBinaryLoader() {
        val text = run("require('../escape')")
        assertTrue(text, text.contains("文件名"))
        assertTrue(run("log('ok')").contains("ok"))
    }

    @Test fun stopPureLuaEvenWithProtectedCalls() {
        Spy.run(file, "while true do pcall(function() while true do end end) end")
        SystemClock.sleep(180)
        Spy.pause()
        assertEquals("paused", Spy.state)
        Spy.resume()
        Spy.stop()
        idle()
        assertTrue(Spy.logs().any { it.contains("已停止") })
    }

    @Test fun pauseSleepAndStopWhilePaused() {
        Spy.run(file, "sleep(5000)")
        SystemClock.sleep(100)
        Spy.pause()
        assertThrows(IllegalStateException::class.java) { Spy.run(file, "return") }
        Spy.stop()
        idle()
    }

    @Test fun memoryLimitRecovers() {
        val text = run("local s = string.rep('X', 32 * 1024 * 1024)")
        assertTrue(text, text.contains("memory"))
        assertTrue(run("log('memory recovered')").contains("memory recovered"))
    }

    @Test fun wirelessStatusWithoutAnyGrant() {
        val result = run("""
            local p = system.permissions()
            local bt, network = bluetooth.status(), wifi.status()
            assert(type(bt.supported) == "boolean" and type(network.connected) == "boolean")
            if not p.bluetoothConnect then
                assert(not bt.canConnect and not pcall(bluetooth.paired))
            end
            if not p.location then
                assert(not network.canScan and not pcall(wifi.scan, 500))
            end
            assert(not pcall(bluetooth.serialRead, 1, 500))
            assert(not pcall(wifi.add, ""))
            log("radio ok")
        """.trimIndent())
        assertTrue(result, "radio ok" in result)
    }

    @Test fun profileAndSensorsDoNotNeedAccessibility() {
        val result = run("""
            assert(device.info().sdk >= 30)
            assert(type(device.battery().percent) == "number")
            assert(device.storage().totalBytes > 0)
            assert(type(device.network().type) == "string")
            assert(type(device.sensors()) == "table")
            assert(not pcall(device.sensor, 99999, 100))
            assert(device.mediaVolume().level >= 0)
            assert(type(app.list()) == "table")
            assert(type(app.info("com.android.settings").visible) == "boolean")
            assert(clock.now() > 0 and clock.elapsed() > 0)
            assert(#clock.format("yyyy-MM-dd", clock.now()) == 10)
            log("profile ok")
        """.trimIndent())
        assertTrue(result, "profile ok" in result)
    }

    @Test fun jsonRoundTripAndErrors() {
        val result = run("""
            local src = {name="无线🌙", n=9007199254740993, values={1, false, json.null}, obj=json.object()}
            local t = json.decode(json.encode(src))
            assert(t.name == src.name and t.n == src.n)
            assert(t.values[2] == false and t.values[3] == json.null)
            assert(json.encode(t.obj) == "{}" and json.encode({}) == "[]")
            assert(json.decode("null") == json.null)
            assert(not pcall(json.decode, "1,2"))
            assert(not pcall(json.encode, {[2]="hole"}))
            local loop = {}
            loop.link = loop
            assert(not pcall(json.encode, loop))
            log("json ok")
        """.trimIndent())
        assertTrue(result, "json ok" in result)
    }

    @Test fun luaFileWorkflow() {
        val result = run("""
            local root = "$id"
            local path = root .. "/message.txt"
            assert(file.mkdir(root))
            assert(file.write(path, "你好"))
            assert(not pcall(file.write, path, "overwrite"))
            assert(file.append(path, "🌙"))
            assert(file.read(path) == "你好🌙")
            assert(file.stat(path).size == 10)
            assert(#file.list(root) == 1)
            assert(file.zip(root, root .. ".zip"))
            local dest = root .. "-restored"
            assert(file.unzip(root .. ".zip", dest))
            assert(file.read(dest .. "/message.txt") == "你好🌙")
            assert(not pcall(file.delete, root))
            assert(not pcall(file.read, "../scripts/private.lua"))
            for _, name in ipairs({path, root, root .. ".zip", dest .. "/message.txt", dest}) do
                assert(file.delete(name))
            end
            log("files ok")
        """.trimIndent())
        assertTrue(result, "files ok" in result)
    }
}
