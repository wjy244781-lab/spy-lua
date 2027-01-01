package dev.spy.runtime

import android.graphics.Bitmap
import android.net.Uri
import dev.spy.Spy
import dev.spy.automation.Device
import dev.spy.system.*
import org.json.JSONArray
import java.io.ByteArrayOutputStream

internal class AdvancedTools(
    target: String,
    private val checkpoint: () -> Unit,
    grants: NetworkGrants,
    private val device: () -> Device
) {
    private val profile = DeviceTools(Spy.context, checkpoint)
    private val system = SystemTools(Spy.context, target, checkpoint)
    private val wireless = lazy { Wireless(Spy.context, checkpoint) }
    private val sqlite by lazy { ScriptDatabase(Spy.context, checkpoint) }
    private val http by lazy { ScriptHttp(grants::authorize, checkpoint) { files } }
    private val files by lazy {
        val tree = Spy.prefs.getString("sharedTree", null)?.let { Uri.parse(it) }
        ScriptFiles(Spy.context, tree, checkpoint)
    }

    fun call(op: String, args: JSONArray): JSONArray = when (op.substringBefore('.')) {
        "file" -> if (op == "file.screenshot") saveScreenshot(args) else files.call(op, args)
        "bluetooth", "wifi" -> wireless.value.call(op, args)
        "http" -> http.call(op, args)
        "db" -> sqlite.call(op, args)
        "system", "clipboard", "clock", "app" -> system.call(op, args)
        "device" -> profile.call(op, args)
        "json" -> when (op) {
            "json.encode" -> JSONArray().put(JsonCodec.encode(args.get(0)))
            "json.decode" -> JSONArray().put(JsonCodec.decode(args.getString(0)))
            else -> error("无效的 JSON 指令")
        }
        else -> error("未知工具 $op")
    }

    private fun saveScreenshot(args: JSONArray): JSONArray {
        val path = args.getString(0)
        require(path.endsWith(".png", ignoreCase = true)) { "截图文件名需要以 .png 结尾" }
        val overwrite = args.opt(1) == true
        val bitmap = device().screenshot()
        val data = try {
            val stream = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "PNG 编码失败" }
            require(stream.size() <= 8 * 1024 * 1024) { "PNG 超过 8 MiB" }
            stream.toByteArray()
        } finally {
            bitmap.recycle()
        }
        checkpoint()
        files.writeBytes(path, data, overwrite)
        return JSONArray().put(true)
    }

    fun close(cancelled: Boolean) {
        if (wireless.isInitialized()) runCatching { wireless.value.close() }
        profile.close(cancelled)
    }
}
