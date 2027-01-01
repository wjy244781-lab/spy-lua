package dev.spy

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.spy.automation.AutomationService
import dev.spy.runtime.LuaMachine
import dev.spy.storage.Library
import dev.spy.studio.StudioServer
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

class SpyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Spy.init(this)
    }
}

/** Single source of truth shared by the launcher, scheduler, overlay and paired IDE. */
object Spy {
    internal lateinit var context: Application
        private set
    internal lateinit var prefs: SharedPreferences
        private set
    private lateinit var library: Library
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Spy-Lua") }
    private val main = Handler(Looper.getMainLooper())
    private var machine: LuaMachine? = null
    private val logBuffer = ArrayDeque<String>()
    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val bridge = StudioServer()
    private val control by lazy { Controls(context) }

    @Volatile var state = "idle"
        private set
    @Volatile var name = ""
        private set
    @Volatile var breakLine = 0
        private set
    @Volatile var breakSequence = 0L
        private set
    @Volatile var variables = ""
        private set
    @Volatile var recording = false
        private set
    val accessible get() = AutomationService.current != null
    val pairCode get() = bridge.code
    val scheduleTime get() = TaskReceiver.schedules().firstOrNull()?.time.orEmpty()
    val scheduleName get() = TaskReceiver.schedules().firstOrNull()?.script.orEmpty()
    fun isScheduled(name: String) = TaskReceiver.schedules().any { it.script == name }
    var overlay: Boolean
        get() = prefs.getBoolean("overlay", true)
        set(value) { prefs.edit().putBoolean("overlay", value).apply(); refresh() }
    var target: String
        get() = prefs.getString("target", "").orEmpty()
        @Synchronized set(value) {
            check(state == "idle" && !recording) { "请先停止脚本或录制再切换目标" }
            require(value.isEmpty() || value.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)*"))) {
                "请填写正确的应用包名"
            }
            if (value != target) pair(false)
            prefs.edit().putString("target", value).apply()
        }

    internal fun init(app: Application) {
        context = app
        prefs = app.getSharedPreferences("spy", Context.MODE_PRIVATE)
        library = Library(app.filesDir, if (BuildConfig.STANDALONE) app.assets else null)
        // Do not resurrect deleted examples or overwrite users' edits during upgrades.
        val seeded = prefs.getInt("sampleRevision", if (prefs.getBoolean("seeded", false)) 1 else 0)
        if (!BuildConfig.STANDALONE && seeded < 4) {
            val firstNew = when (seeded) {
                1 -> 6
                2 -> 10
                3 -> 14
                else -> 1
            }
            app.assets.list("samples").orEmpty().filter {
                val index = it.substringBefore(' ').toIntOrNull() ?: 0
                index >= firstNew
            }.forEach { file ->
                if (file !in scripts()) save(file, app.assets.open("samples/$file").bufferedReader().use { it.readText() })
            }
            prefs.edit().putInt("sampleRevision", 4).apply()
        }
        TaskReceiver.restore(app)
    }

    fun scripts() = library.names()
    fun read(name: String) = library.read(name)
    fun save(name: String, code: String, overwrite: Boolean = true) = library.save(name, code, overwrite)
    fun images() = library.names(true)
    fun image(name: String) = library.image(name)
    fun saveImage(name: String, data: ByteArray, overwrite: Boolean = true) = library.saveImage(name, data, overwrite)
    fun deleteImage(name: String) = library.delete(name, true)

    @Synchronized fun delete(name: String) {
        library.delete(name)
        TaskReceiver.scriptChanged(name, null)
    }

    @Synchronized fun rename(old: String, new: String) {
        library.rename(old, new)
        TaskReceiver.scriptChanged(old, new)
    }

    fun logs() = synchronized(logBuffer) { logBuffer.toList() }
    fun clearLogs() = synchronized(logBuffer) { logBuffer.clear() }

    internal fun log(message: String) = synchronized(logBuffer) {
        if (logBuffer.size >= 200) logBuffer.removeFirst()
        logBuffer.addLast("[${LocalTime.now().format(clock)}] ${message.take(2048)}")
    }

    @Synchronized internal fun setRecorder(active: Boolean) {
        if (active) check(!recording && state == "idle" && pairCode.isEmpty()) { "请先停止脚本、录制并断开配对" }
        recording = active
        refresh()
    }

    @Synchronized fun run(name: String, code: String, origin: String = "手机", breaks: Set<Int> = emptySet()) {
        check(state == "idle") { "已有脚本在运行" }
        check(!recording) { "请先结束录制" }
        if (BuildConfig.STANDALONE) check(name == "main.lua" && code == read(name)) { "只允许运行内置主脚本" }
        Library.validate(name)
        Library.codeBytes(code)
        require(code.isNotBlank()) { "请先输入脚本内容" }
        require(breaks.size <= 64 && breaks.all { it in 1..262145 }) { "断点行号无效或超过 64 个" }
        val current = LuaMachine(target, breaks.toSet())
        this.name = name
        machine = current
        state = "running"
        log("开始 · $name")
        refresh()
        worker.execute {
            val started = System.currentTimeMillis()
            val startTick = SystemClock.elapsedRealtime()
            var outcome = "完成"
            try {
                current.run(name, code)
                log("完成 · $name")
            } catch (_: CancellationException) {
                outcome = "已停止"
                log("已停止 · $name")
            } catch (e: Exception) {
                outcome = "错误"
                log("错误 · ${e.message ?: e.javaClass.simpleName}")
            } finally {
                runCatching { RunHistory.record(name, origin, started, SystemClock.elapsedRealtime() - startTick, outcome) }
                synchronized(this) {
                    machine = null
                    variables = ""
                    breakLine = 0
                    state = "idle"
                    refresh()
                }
            }
        }
    }

    @Synchronized fun stop() {
        if (state == "idle" || state == "stopping") return
        state = "stopping"
        variables = ""
        breakLine = 0
        machine?.stop()
        refresh()
    }

    @Synchronized fun pause() {
        if (state != "running") return
        machine?.pause(true)
        state = "paused"
        log("已暂停")
        refresh()
    }

    @Synchronized internal fun breakAt(current: LuaMachine, line: Int, snapshot: String) {
        if (machine !== current || state == "stopping") return
        current.pause(true)
        variables = snapshot
        breakLine = line
        breakSequence++
        state = "paused"
        log("断点 · $name 第 $line 行")
        refresh()
    }

    @Synchronized fun resume(step: Boolean = false) {
        if (state != "paused") return
        require(!step || breakLine > 0) { "请先停在调试断点" }
        variables = ""
        breakLine = 0
        state = "running"
        log(if (step) "单步执行" else "继续运行")
        if (step) machine?.nextLine() else machine?.pause(false)
        refresh()
    }

    fun serviceChanged() {
        if (!accessible) {
            pair(false)
            stop()
        }
        refresh()
    }

    @Synchronized fun pair(enable: Boolean) {
        if (enable) {
            check(!BuildConfig.STANDALONE) { "独立应用不支持电脑配对" }
            check(!recording) { "请先结束录制" }
            check(accessible) { "请先开启无障碍服务" }
            bridge.open()
        } else bridge.close()
        refresh()
    }

    internal fun refresh() { main.post { control.update() } }
    fun schedule(name: String, time: String) = TaskReceiver.set(context, name, time)
}
