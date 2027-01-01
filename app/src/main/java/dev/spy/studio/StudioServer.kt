package dev.spy.studio

import android.app.KeyguardManager
import android.graphics.Bitmap
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Base64
import dev.spy.Spy
import dev.spy.automation.AutomationService
import dev.spy.automation.Device
import dev.spy.runtime.LuaMachine
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.SecureRandom
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** No TCP listener on the phone. Only adbd may connect to this local abstract socket. */
internal class StudioServer {
    private class Session(val server: LocalServerSocket, val token: String) {
        val expires = SystemClock.elapsedRealtime() + 30 * 60_000L
        val failures = AtomicInteger()
    }

    private val random = SecureRandom()
    private val slots = Semaphore(4)
    private val screenSlot = Semaphore(1)
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var active: Session? = null
    val code: String get() = active?.takeIf { it.expires > SystemClock.elapsedRealtime() }?.token.orEmpty()

    @Synchronized fun open() {
        close()
        val server = LocalServerSocket("spy_lua_studio_v1")
        val session = Session(server, random.nextInt(100_000_000).toString().padStart(8, '0'))
        active = session
        handler.postDelayed({ expire(session) }, 30 * 60_000L)
        thread(name = "Spy-ADB") {
            try {
                while (active === session) {
                    val socket = server.accept()
                    if (active !== session || !slots.tryAcquire()) { socket.close(); continue }
                    thread(name = "Spy-Request") {
                        try { socket.use { serve(session, it) } }
                        catch (_: Exception) { /* peer disconnected */ }
                        finally { slots.release() }
                    }
                }
            } catch (_: Exception) {
                if (active === session) handler.post { expire(session) }
            }
        }
    }

    @Synchronized private fun expire(session: Session) {
        if (active !== session) return
        close()
        Spy.refresh()
    }

    @Synchronized fun close() {
        val server = active?.server ?: return
        active = null
        runCatching { Os.shutdown(server.fileDescriptor, OsConstants.SHUT_RDWR) }
        runCatching { server.close() }
    }

    private fun readFrame(input: InputStream): String {
        val data = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (data.size() < 2_100_000) {
            val n = input.read(buffer)
            require(n > 0) { "请求不完整" }
            val newline = (0 until n).firstOrNull { buffer[it] == 10.toByte() }
            data.write(buffer, 0, newline ?: n)
            if (newline != null) return data.toString("UTF-8")
        }
        error("请求过大")
    }

    private fun verify(session: Session) {
        check(active === session && code.isNotEmpty()) { "配对已过期" }
        check(!Spy.context.getSystemService(KeyguardManager::class.java).isDeviceLocked) { "请先解锁手机" }
    }

    private fun serve(session: Session, socket: LocalSocket) {
        if (socket.peerCredentials.uid !in setOf(0, 2000)) return
        socket.soTimeout = 8_000
        val response = try {
            val req = JSONObject(readFrame(socket.inputStream))
            verify(session)
            if (session.token != req.optString("token")) {
                if (session.failures.incrementAndGet() >= 5) expire(session)
                error("配对码不正确，连续五次错误将关闭配对")
            }
            val out = execute(session, req)
            verify(session)
            out.put("ok", true)
        } catch (_: org.json.JSONException) {
            JSONObject().put("ok", false).put("error", "调试请求格式有误")
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message?.take(256) ?: "设备请求失败")
        }
        socket.outputStream.write((response.toString() + "\n").encodeToByteArray())
    }

    private fun execute(session: Session, req: JSONObject): JSONObject {
        val out = JSONObject()
        val op = req.getString("op")
        val device by lazy {
            val service = AutomationService.current ?: error("无障碍服务已断开")
            Device(service, Spy.target) { verify(session) }
        }
        when (op) {
            "status" -> synchronized(Spy) {
                out.put("state", Spy.state).put("name", Spy.name)
                    .put("breakLine", Spy.breakLine).put("breakSequence", Spy.breakSequence)
                    .put("variables", Spy.variables)
                    .put("logs", JSONArray(Spy.logs())).put("accessible", Spy.accessible).put("target", Spy.target)
            }
            "syntax" -> {
                val problem = LuaMachine.syntax(req.getString("name"), req.getString("code"))
                out.put("problem", problem.orEmpty())
            }
            "list" -> out.put("names", JSONArray(Spy.scripts())).put("images", JSONArray(Spy.images()))
            "read" -> out.put("code", Spy.read(req.getString("name")))
            "nodes" -> out.put("nodes", device.nodes())
            "screen" -> {
                check(screenSlot.tryAcquire()) { "正在截图，请稍后重试" }
                try {
                    val bitmap = device.screenshot()
                    try {
                        val bytes = ByteArrayOutputStream()
                        val format = if (req.optBoolean("lossless")) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                        check(bitmap.compress(format, 88, bytes)) { "截图编码失败" }
                        check(bytes.size() < 20_000_000) { "截图过大" }
                        out.put("width", bitmap.width).put("height", bitmap.height)
                            .put("data", Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP))
                    } finally { bitmap.recycle() }
                } finally { screenSlot.release() }
            }
            else -> synchronized(Spy) {
                verify(session)
                when (op) {
                    "run" -> Spy.run(req.getString("name"), req.getString("code"), origin = "电脑")
                    "debug" -> {
                        val lines = req.getJSONArray("breaks")
                        require(lines.length() in 1..64) { "请设定 1 到 64 个断点" }
                        Spy.run(req.getString("name"), req.getString("code"), "电脑调试",
                            (0 until lines.length()).map { lines.getInt(it) }.toSet())
                    }
                    "step" -> Spy.resume(step = true)
                    "save" -> {
                        val name = req.getString("name")
                        check(!Spy.isScheduled(name)) { "请先取消该脚本的定时任务，再从电脑覆盖" }
                        Spy.save(name, req.getString("code"))
                    }
                    "image" -> {
                        val data = req.getString("data")
                        require(data.length <= 2_000_000) { "图片超过传输上限" }
                        Spy.saveImage(req.getString("name"), Base64.decode(data, Base64.NO_WRAP))
                    }
                    "stop" -> Spy.stop()
                    "pause" -> Spy.pause()
                    "resume" -> Spy.resume()
                    else -> error("不支持的指令")
                }
            }
        }
        return out
    }
}
