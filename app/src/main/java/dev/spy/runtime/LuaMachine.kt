package dev.spy.runtime

import android.os.SystemClock
import dev.spy.Spy
import dev.spy.automation.AutomationService
import dev.spy.automation.Device
import dev.spy.ui.ScriptForm
import dev.spy.system.AdvancedCatalog
import dev.spy.system.NetworkGrants
import dev.spy.storage.Library
import org.json.JSONArray
import java.util.concurrent.CancellationException

/** Every run owns one interpreter. Lua never receives a Java reference. */
internal class LuaMachine(private val target: String, private val breakpoints: Set<Int> = emptySet()) {
    companion object {
        init { System.loadLibrary("spylua") }
        @Synchronized fun syntax(name: String, code: String): String? {
            Library.validate(name)
            return LuaMachine("").execute(null, name.encodeToByteArray(), Library.codeBytes(code), false)
                ?.decodeToString()?.substringBefore("\nstack traceback:")?.take(512)
        }
    }

    @Volatile private var stopped = false
    @Volatile private var paused = false
    private var lines = 0
    private var lastWindow = 0L

    @Volatile private var step = false
    private val hardware = lazy {
        Device(AutomationService.current ?: error("请先在工具页开启无障碍服务"), target, ::checkpoint)
    }
    private val device get() = hardware.value
    private lateinit var grants: NetworkGrants
    private val advanced = lazy { AdvancedTools(target, ::checkpoint, grants) { device } }

    private external fun execute(boot: ByteArray?, name: ByteArray, source: ByteArray, debug: Boolean): ByteArray?

    fun run(name: String, code: String) {
        grants = NetworkGrants(name, code, target)
        val boot = Spy.context.assets.open("runtime.lua").use { it.readBytes() }
        checkpoint()
        try {
            val err = execute(boot, name.encodeToByteArray(), code.encodeToByteArray(), breakpoints.isNotEmpty())
            checkpoint()
            if (err != null) error(err.decodeToString())
        } finally {
            if (hardware.isInitialized()) device.close()
            if (advanced.isInitialized()) advanced.value.close(stopped)
        }
    }

    fun pause(value: Boolean) { paused = value }
    fun stop() { stopped = true }
    fun nextLine() { step = true; paused = false }

    @Suppress("unused")
    private fun shouldBreak(line: Int) = !stopped && (step || line in breakpoints)

    @Suppress("unused")
    private fun lineReached(line: Int, data: ByteArray?) {
        step = false
        Spy.breakAt(this, line, data?.decodeToString().orEmpty())
    }

    // Called by the native instruction hook. Do not throw across JNI.
    @Suppress("unused")
    private fun poll(): Boolean {
        while (paused && !stopped) SystemClock.sleep(25)
        return !stopped
    }

    private fun checkpoint() {
        if (!poll()) throw CancellationException()
    }

    @Suppress("unused")
    private fun dispatch(data: ByteArray): ByteArray = try {
        checkpoint()
        Wire.call(data, ::handle)
    } catch (e: Exception) {
        Wire.encode((e.message ?: "执行中断").take(2048))
    }

    private fun handle(op: String, args: JSONArray): JSONArray {
        when (op) {
            "exports" -> return JSONArray().put(AdvancedCatalog.exports(Spy.context))
            "config" -> return ScriptForm.request(args.getJSONArray(0), ::checkpoint)
            "sleep" -> {
                val ms = args.getLong(0)
                require(ms in 0..86_400_000L) { "等待时间应为 0 到 86400000 毫秒" }
                var remaining = ms
                while (remaining > 0) {
                    checkpoint()
                    val start = SystemClock.elapsedRealtime()
                    SystemClock.sleep(minOf(remaining, 40))
                    remaining -= SystemClock.elapsedRealtime() - start
                }
            }
            "log" -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastWindow >= 1000) { lastWindow = now; lines = 0 }
                when (++lines) {
                    in 1..60 -> Spy.log(args.getString(0))
                    61 -> Spy.log("本秒日志过多，已省略后续输出")
                }
            }
            "module" -> {
                val name = args.getString(0).removeSuffix(".lua") + ".lua"
                val source = Spy.read(name)
                grants.loaded(name, source)
                return JSONArray().put(source).put(name)
            }
            else -> return if ('.' in op && !op.startsWith("widget.")) advanced.value.call(op, args) else device.call(op, args)
        }
        return JSONArray()
    }
}
