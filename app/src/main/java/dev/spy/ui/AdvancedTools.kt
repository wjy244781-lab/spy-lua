@file:Suppress("DEPRECATION")
package dev.spy.ui

import android.Manifest.permission as Permission
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import dev.spy.Spy

internal fun MainActivity.advancedShortcuts(): View {
    val strip = card()
    val line = strip.put(row().apply { pad(4, 6) })
    fun shortcut(icon: Icon, title: String, click: () -> Unit) {
        val item = column().apply {
            pad(0, 5)
            gravity = Gravity.CENTER
            put(mark(icon, tones.accent, 23).apply { background = round(tones.soft, 12) }, 39, 39)
            put(label(title, 13, tones.ink, true).apply { gravity = Gravity.CENTER }, top = 5)
            action { guard(click) }
        }
        line.put(item, 0, weight = 1f)
    }
    shortcut(Icon.BLUETOOTH, "蓝牙") { radioSettings(true) }
    shortcut(Icon.WIFI, "Wi-Fi") { radioSettings(false) }
    shortcut(Icon.FOLDER, "文件") { workspace.open() }
    shortcut(Icon.SLIDERS, "更多") { deviceSettings() }
    return strip
}

private enum class Grant(val code: Int, val title: String) {
    BLUETOOTH(221, "附近设备"), LOCATION(222, "精确位置"), TORCH(223, "相机");

    val permissions: Array<String>
        get() = when (this) {
            BLUETOOTH -> if (Build.VERSION.SDK_INT >= 31)
                arrayOf(Permission.BLUETOOTH_CONNECT, Permission.BLUETOOTH_SCAN) else emptyArray()
            LOCATION -> arrayOf(Permission.ACCESS_COARSE_LOCATION, Permission.ACCESS_FINE_LOCATION)
            TORCH -> arrayOf(Permission.CAMERA)
        }

    fun granted(context: Context) = permissions.all {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }
}

private fun MainActivity.appSettings() = guard {
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
}

private fun MainActivity.requestAccess(grant: Grant, description: String) {
    val denied = grant.permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    val asked = getPreferences(0).getBoolean("asked_${grant.name}", false)
    val settings = denied.isEmpty() || (asked && denied.none { shouldShowRequestPermissionRationale(it) })
    if (settings) {
        appSettings()
        return
    }
    AlertDialog.Builder(this)
        .setTitle("允许使用${grant.title}？")
        .setMessage(description + "\n\n已授权的能力可由手机脚本、定时任务和已配对电脑运行的脚本调用。你可以随时到应用设置中撤销权限。")
        .setNegativeButton("取消", null)
        .setPositiveButton("同意并申请") { _, _ ->
            guard {
                check(Spy.state == "idle") { "请先停止正在执行的脚本，再申请权限" }
                getPreferences(0).edit().putBoolean("asked_${grant.name}", true).apply()
                // Request both location permissions together to allow precise selection on Android 12+.
                requestPermissions(grant.permissions, grant.code)
            }
        }.show()
}

internal fun MainActivity.advancedPermissionResult(code: Int) {
    val grant = Grant.entries.find { it.code == code } ?: return
    refreshAdvanced?.let { guard(it) }
    when {
        grant.granted(this) -> toast("已授权${grant.title}")
        grant == Grant.LOCATION -> toast("扫描需精确位置。请在应用权限中选择使用期间允许，并开启精确位置")
        else -> toast("未授权${grant.title}，可在应用权限中修改")
    }
}

private fun MainActivity.systemPanel(action: String, fallback: String? = null) {
    guard {
        try {
            startActivity(Intent(action))
        } catch (e: android.content.ActivityNotFoundException) {
            if (fallback == null) throw IllegalStateException("设备不支持此设置页面")
            startActivity(Intent(fallback))
        }
    }
}

private fun MainActivity.infoDialog(title: String, body: LinearLayout, refresh: () -> Unit) {
    val dialog = AlertDialog.Builder(this).setTitle(title).setView(scroll(body))
        .setNegativeButton("关闭", null).setNeutralButton("应用权限") { _, _ -> appSettings() }
        .create()
    refresh()
    dialog.setOnDismissListener { if (refreshAdvanced === refresh) refreshAdvanced = null }
    dialog.show()
    refreshAdvanced = refresh
}

private fun MainActivity.radioSettings(bt: Boolean) {
    val modernBt = bt && Build.VERSION.SDK_INT >= 31
    val name = if (bt) "蓝牙" else "Wi-Fi"
    val present = if (bt) packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH) ||
        packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        else packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI)
    val grant = if (modernBt) Grant.BLUETOOTH else Grant.LOCATION
    val details = when {
        modernBt -> "脚本可查找附近的蓝牙设备、读取已配对设备的名称和地址，并发起系统配对请求。"
        bt -> "Android 11 查找蓝牙设备时要求精确位置权限和系统定位开关。脚本可读取附近设备的名称和地址。"
        else -> "Wi-Fi 扫描和读取完整网络名称需要精确位置权限，并开启系统定位。附近网络列表可能反映你所在的位置。"
    } + if (bt) "经你确认后，脚本可以通过已配对设备的蓝牙串口收发数据。" else ""
    val body = column().apply { pad(21, 12) }
    val status = body.put(label("", 14, tones.accent, true).apply {
        background = round(tones.soft, 12)
        pad(14, 12)
    })
    if (present) {
        body.put(label(details, 14), top = 14)
        body.put(label(if (bt) "开关和配对需按系统提示确认。"
            else "添加网络后由系统决定何时连接。请勿在共享脚本中保存 Wi-Fi 密码。", 13, tones.muted), top = 9)
    }
    val ask = body.put(button("") { requestAccess(grant, details) }, top = 16)
    ask.visibility = if (present) View.VISIBLE else View.GONE
    if (present && !modernBt) body.put(button("系统定位设置", fill = tones.page) {
        systemPanel(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
    }, top = 8)
    if (present) body.put(button(if (bt) "蓝牙设置" else "网络连接面板", fill = tones.page) {
        if (bt) systemPanel(Settings.ACTION_BLUETOOTH_SETTINGS)
        else systemPanel(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_WIFI_SETTINGS)
    }, top = 8)
    infoDialog(name, body) {
        if (!present) {
            status.text = if (bt) "当前设备不支持蓝牙" else "当前设备不支持 Wi-Fi"
            return@infoDialog
        }
        val granted = grant.granted(this)
        val enabled = runCatching {
            if (bt) {
                if (Build.VERSION.SDK_INT >= 31 &&
                    checkSelfPermission(Permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) null
                else getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled
            } else applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled
        }.getOrNull()
        val rows = mutableListOf(when (enabled) {
            true -> "$name 已打开"
            false -> "$name 已关闭"
            null -> "$name 状态未知"
        })
        rows.add(grant.title + if (granted) "已授权" else "未授权")
        if (!modernBt) rows.add(if (getSystemService(LocationManager::class.java)?.isLocationEnabled == true)
            "系统定位已打开" else "系统定位已关闭")
        status.text = rows.joinToString("\n")
        ask.text = getString(if (granted) dev.spy.R.string.ui_permission_manage else dev.spy.R.string.ui_permission_request, grant.title)
    }
}

private fun MainActivity.connectionLabel(): String {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return "未知"
    val network = manager.activeNetwork ?: return "未连接"
    val caps = manager.getNetworkCapabilities(network) ?: return "状态未知"
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动网络"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "有线网络"
        else -> "其他网络"
    }
}

private fun MainActivity.deviceSettings() {
    val body = column().apply { pad(21, 12) }
    val info = body.put(label("", 14).apply {
        pad(14, 12)
        background = round(tones.page, 12)
        setLineSpacing(dp(4).toFloat(), 1f)
        setTextIsSelectable(true)
    })
    val torch = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)
    val tip = if (torch) "脚本控制手电筒需要相机权限。Spy Lua 不使用该权限拍照或录像。" else "当前设备没有可用的手电筒。"
    body.put(label(tip, 13, tones.muted), top = 14)
    val ask = body.put(button("") { requestAccess(Grant.TORCH, tip) }, top = 8)
    ask.visibility = if (torch) View.VISIBLE else View.GONE
    body.put(button("声音与音量", fill = tones.page) {
        systemPanel(Settings.Panel.ACTION_VOLUME, Settings.ACTION_SOUND_SETTINGS)
    }, top = 12)
    body.put(button("屏幕与亮度", fill = tones.page) { systemPanel(Settings.ACTION_DISPLAY_SETTINGS) }, top = 8)
    body.put(button("存储空间", fill = tones.page) { systemPanel(Settings.ACTION_INTERNAL_STORAGE_SETTINGS) }, top = 8)
    infoDialog("设备与系统", body) {
        val battery = getSystemService(BatteryManager::class.java)
        val charge = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val free = Formatter.formatFileSize(this, StatFs(filesDir.path).availableBytes)
        val batteryLabel = if (charge != null && charge in 0..100) "$charge%" else "未知"
        val net = runCatching { connectionLabel() }.getOrDefault("未知")
        info.text = listOf(
            "${Build.MANUFACTURER}  ${Build.MODEL}",
            "Android ${Build.VERSION.RELEASE}   ·   API ${Build.VERSION.SDK_INT}",
            "可用空间  $free",
            "电量  $batteryLabel" + if (battery?.isCharging == true) "   ·   充电中" else "",
            "当前连接  $net"
        ).joinToString("\n")
        ask.text = if (Grant.TORCH.granted(this)) "管理相机权限" else "为手电筒授权"
    }
}
