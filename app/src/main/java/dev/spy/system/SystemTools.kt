package dev.spy.system

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import dev.spy.R
import dev.spy.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal class SystemTools(
    private val context: Context, private val target: String, private val checkpoint: () -> Unit
) {
    private val ui = Handler(Looper.getMainLooper())
    private val notices by lazy { context.getSystemService(NotificationManager::class.java) }
    private var lastToast = -5000L
    private var lastNotification = -5000L

    fun call(op: String, args: JSONArray): JSONArray {
        fun text(index: Int, max: Int = 512) =
            (args.opt(index) as? String)?.takeIf { it.length <= max } ?: error("需要不超过 $max 个字符的文本")
        val result = when (op) {
            "clock.now" -> System.currentTimeMillis()
            "clock.elapsed" -> SystemClock.elapsedRealtime()
            "clock.format" -> {
                val pattern = if (args.length() == 0) "yyyy-MM-dd HH:mm:ss" else text(0, 100)
                require(!pattern.contains('p')) { "不支持补齐占位符 p" }
                val instant = if (args.length() >= 2) Instant.ofEpochMilli(args.getLong(1)) else Instant.now()
                DateTimeFormatter.ofPattern(pattern).withZone(ZoneId.systemDefault()).format(instant)
            }
            "app.list" -> applications()
            "app.info" -> appInfo(text(0, 255))
            "app.settings" -> {
                val pkg = if (args.length() > 0) text(0, 255) else context.packageName
                checkTarget(pkg)
                SystemPrompt.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
            }
            "system.permissions" -> permissions()
            "system.panel" -> SystemPrompt.open(Intent(when (text(0, 40)) {
                "wifi" -> Settings.Panel.ACTION_WIFI
                "internet" -> Settings.Panel.ACTION_INTERNET_CONNECTIVITY
                "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                "volume" -> Settings.Panel.ACTION_VOLUME
                "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
                "display" -> Settings.ACTION_DISPLAY_SETTINGS
                "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
                "nfc" -> Settings.Panel.ACTION_NFC
                else -> error("未知的系统面板")
            }))
            "system.toast" -> {
                val message = text(0, 160)
                val now = SystemClock.elapsedRealtime()
                if (now - lastToast < 2000L) false else {
                    lastToast = now
                    ui.post { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
                }
            }
            "system.notify" -> notify(text(0, 80), text(1))
            "system.clearNotification" -> { notices.cancel(11); true }
            "clipboard.write" -> {
                val value = text(0, 65536)
                SystemPrompt.inForeground {
                    it.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Spy Lua", value))
                    true
                }
            }
            "clipboard.read" -> {
                if (!SystemPrompt.confirm("读取剪贴板？", "脚本可以使用当前剪贴板中的文本，请确认不含密码或验证码。", checkpoint))
                    return JSONArray().put("").put(false)
                val data = SystemPrompt.inForeground {
                    val clip = it.getSystemService(ClipboardManager::class.java).primaryClip
                    if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString().orEmpty() else ""
                }
                require(data.length <= 65536) { "剪贴板文字过长" }
                return JSONArray().put(data).put(true)
            }
            else -> error("未知指令 $op")
        }
        return JSONArray().put(result)
    }

    private fun permissions(): JSONObject {
        fun granted(permission: String) =
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        return JSONObject().apply {
            put("camera", granted(Manifest.permission.CAMERA))
            put("location", granted(Manifest.permission.ACCESS_FINE_LOCATION))
            put("notifications", notices.areNotificationsEnabled())
            put("bluetoothScan", if (Build.VERSION.SDK_INT >= 31)
                granted(Manifest.permission.BLUETOOTH_SCAN) else granted(Manifest.permission.ACCESS_FINE_LOCATION))
            put("bluetoothConnect", Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT))
            val tree = dev.spy.Spy.prefs.getString("sharedTree", null)
            val grant = context.contentResolver.persistedUriPermissions.firstOrNull { it.uri.toString() == tree }
            put("sharedFolder", grant?.isReadPermission == true)
            put("sharedWritable", grant?.isWritePermission == true)
            put("accessibility", dev.spy.Spy.accessible)
        }
    }

    private fun checkTarget(pkg: String) {
        require(pkg.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)*"))) { "无效的包名" }
        require(target.isEmpty() || pkg == target) { "超出目标应用范围" }
    }

    @Suppress("DEPRECATION")
    private fun applications(): JSONArray {
        val pm = context.packageManager
        val entries = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val seen = mutableSetOf<String>()
        val result = JSONArray()
        for (entry in entries) {
            checkpoint()
            val pkg = entry.activityInfo.packageName
            if ((target.isEmpty() || target == pkg) && seen.add(pkg)) {
                result.put(JSONObject().put("packageName", pkg).put("label", entry.loadLabel(pm).toString().take(128)))
            }
            if (result.length() >= 1000) break
        }
        return result
    }

    @Suppress("DEPRECATION")
    private fun appInfo(pkg: String): JSONObject {
        checkTarget(pkg)
        val pm = context.packageManager
        val result = JSONObject().put("packageName", pkg)
        try {
            val info = pm.getPackageInfo(pkg, 0)
            result.put("visible", true).put("versionName", info.versionName.orEmpty())
                .put("versionCode", info.longVersionCode).put("label", info.applicationInfo?.loadLabel(pm).toString())
                .put("launchable", pm.getLaunchIntentForPackage(pkg) != null)
        } catch (_: PackageManager.NameNotFoundException) {
            result.put("visible", false)
        }
        return result
    }

    private fun notify(title: String, message: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotification < 1000 || !notices.areNotificationsEnabled()) return false
        val channel = "script_messages"
        notices.createNotificationChannel(NotificationChannel(channel, "脚本消息", NotificationManager.IMPORTANCE_DEFAULT))
        if (notices.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val open = PendingIntent.getActivity(context, 11, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(context, channel)
            .setContentTitle("脚本 · $title").setContentText(message)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setSmallIcon(R.drawable.ic_run)
            .setContentIntent(open).setAutoCancel(true).build()
        notices.notify(11, note)
        lastNotification = now
        return true
    }
}
