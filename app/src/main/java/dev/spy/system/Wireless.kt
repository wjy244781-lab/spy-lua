package dev.spy.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.SupplicantState
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/** Each Lua run gets its own serial connection. Radio scans and I/O run off the UI thread. */
@SuppressLint("MissingPermission") // Bluetooth and Wi-Fi prerequisites are checked per call below.
internal class Wireless(context: Context, private val check: () -> Unit) : AutoCloseable {
    private val app = context.applicationContext
    private val serial = WirelessSerial(check)
    private val scans = WirelessDiscovery(app, check)
    private val adapter get() = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val btSupported get() = bleSupported || app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
    private val wifi get() = app.getSystemService(WifiManager::class.java)
    private val locationEnabled get() = app.getSystemService(LocationManager::class.java)?.isLocationEnabled == true
    private val fine get() = granted(Manifest.permission.ACCESS_FINE_LOCATION)
    private val connectAllowed get() = Build.VERSION.SDK_INT < 31 || granted(Manifest.permission.BLUETOOTH_CONNECT)
    private val scanAllowed get() = if (Build.VERSION.SDK_INT >= 31) granted(Manifest.permission.BLUETOOTH_SCAN)
        else fine && locationEnabled
    private val bleSupported get() = app.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
    private val wifiSupported get() = app.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI) && wifi != null

    private fun granted(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    // A phone may revoke a permission between checking it and a system service IPC.
    private inline fun <T> available(read: () -> T): T? = try { read() } catch (_: SecurityException) { null }
    private fun JSONArray.text(index: Int, fallback: String? = null): String {
        if (index >= length() && fallback != null) return fallback
        return opt(index) as? String ?: error("第 ${index + 1} 个参数须为字符串")
    }

    private fun result(value: Any) = JSONArray().put(value)
    private fun action(success: Boolean, reason: String) = result(success).put(reason)

    fun call(op: String, args: JSONArray): JSONArray {
        check()
        try {
            return when (op) {
                "bluetooth.status" -> result(bluetoothStatus())
                "bluetooth.settings" -> result(SystemPrompt.open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)))
                "bluetooth.requestEnable" -> requestEnable()
                "bluetooth.paired" -> {
                    val paired = bluetooth().bondedDevices.sortedBy { it.address }
                    result(JSONArray(paired.map { deviceRow(it) }))
                }
                "bluetooth.pair" -> pair(WirelessRules.address(args.text(0)),
                    WirelessRules.number(args.opt(1), 30_000, 1000..120_000))
                "bluetooth.scan", "bluetooth.bleScan" -> {
                    val ble = op == "bluetooth.bleScan"
                    val bt = bluetooth()
                    require(scanAllowed) {
                        if (Build.VERSION.SDK_INT >= 31) "请在工具中授权附近设备扫描"
                        else "请授予精确位置并打开系统位置服务"
                    }
                    require(!ble || bleSupported) { "设备不支持低功耗蓝牙" }
                    val ms = WirelessRules.number(args.opt(0), if (ble) 5000 else 12000)
                    val samples = if (ble) scans.ble(bt, ms) else scans.classic(bt, ms)
                    check()
                    result(JSONArray(samples.map { deviceRow(it.device, it.rssi, it.name) }))
                }
                "bluetooth.serialOpen" -> {
                    val bt = bluetooth()
                    val address = WirelessRules.address(args.text(0))
                    val device = bt.bondedDevices.firstOrNull { it.address == address }
                        ?: error("串口只允许连接系统中已配对的设备")
                    val uuid = WirelessRules.uuid(args.text(1, WirelessRules.SPP))
                    val ms = WirelessRules.number(args.opt(2), 12000)
                    result(serial.open(device, uuid, ms))
                }
                "bluetooth.serialRead" -> {
                    bluetooth()
                    val size = WirelessRules.number(args.opt(0), 1024, 1..8192, "读取字节上限")
                    val bytes = serial.read(size, WirelessRules.number(args.opt(1), 5000))
                    result(bytes.decodeToString()).put(JSONArray(bytes.map { it.toInt() and 255 }))
                }
                "bluetooth.serialWrite" -> {
                    bluetooth()
                    val bytes = when (val payload = args.opt(0)) {
                        is String -> payload.encodeToByteArray()
                        is JSONArray -> ByteArray(payload.length()) { i ->
                            WirelessRules.number(payload.get(i), 0, 0..255, "每个字节").toByte()
                        }
                        else -> error("串口发送内容须为文本或字节数组")
                    }
                    require(bytes.size in 1..8192) { "单次发送须为 1 到 8192 字节" }
                    result(serial.write(bytes, WirelessRules.number(args.opt(1), 5000)))
                }
                "bluetooth.serialClose" -> result(serial.disconnect())
                "wifi.status" -> result(wifiStatus())
                "wifi.scan" -> {
                    val manager = requireWifi()
                    require(fine && locationEnabled) { "请授予精确位置并打开系统位置服务" }
                    require(manager.isWifiEnabled) { "Wi-Fi 未开启" }
                    scans.wifi(manager, WirelessRules.number(args.opt(0), 10000))
                }
                "wifi.settings" -> result(SystemPrompt.open(Intent(Settings.ACTION_WIFI_SETTINGS)))
                "wifi.add", "wifi.connect" -> addNetwork(args.text(0), args.text(1, ""))
                else -> error("未知无线操作")
            }
        } catch (_: SecurityException) {
            error("系统拒绝无线操作，请检查附近设备或精确位置权限，并保持应用在前台")
        }
    }

    private fun bluetooth(enabled: Boolean = true): BluetoothAdapter {
        val bt = adapter ?: error("设备不支持蓝牙")
        check(connectAllowed) { "请在工具中授予附近设备权限" }
        check(!enabled || bt.isEnabled) { "蓝牙未开启，请先调用 bluetooth.requestEnable()" }
        return bt
    }

    private fun bluetoothStatus(): JSONObject {
        val supported = btSupported
        val bt = if (supported && connectAllowed) available { adapter } else null
        val radioState = bt?.let { available { it.state } }
        val allowed = radioState != null
        val canScan = allowed && scanAllowed
        val enabled = radioState == BluetoothAdapter.STATE_ON
        val state = when {
            !supported -> "unsupported"
            !allowed -> "permissionRequired"
            radioState == BluetoothAdapter.STATE_TURNING_OFF -> "turningOff"
            radioState == BluetoothAdapter.STATE_TURNING_ON -> "turningOn"
            enabled -> "on"
            else -> "off"
        }
        // Android exposes these classic profile indicators, not a universal connection list.
        val audio = enabled && listOf(BluetoothProfile.HEADSET, BluetoothProfile.A2DP).any {
            available { bt.getProfileConnectionState(it) } == BluetoothProfile.STATE_CONNECTED
        }
        return JSONObject()
            .put("supported", supported).put("bleSupported", bleSupported)
            .put("enabled", enabled).put("state", state)
            .put("name", if (allowed && enabled) available { bt?.name }.orEmpty() else "")
            .put("canConnect", allowed).put("canScan", canScan)
            .put("discovering", enabled && canScan && available { bt?.isDiscovering } == true)
            .put("connected", audio || serial.connected).put("serialConnected", serial.connected)
    }

    private fun deviceRow(device: BluetoothDevice, signal: Int = -127, title: String? = null): JSONObject {
        val type = when (device.type) {
            BluetoothDevice.DEVICE_TYPE_CLASSIC -> "classic"
            BluetoothDevice.DEVICE_TYPE_DUAL -> "dual"
            BluetoothDevice.DEVICE_TYPE_LE -> "ble"
            else -> "unknown"
        }
        return JSONObject().put("address", device.address).put("name", title ?: device.name.orEmpty())
            .put("type", type).put("rssi", signal).put("paired", device.bondState == BluetoothDevice.BOND_BONDED)
    }

    private fun requestEnable(): JSONArray {
        val bt = bluetooth(enabled = false)
        if (bt.isEnabled) return action(true, "enabled")
        val answer = SystemPrompt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), check)
        return when {
            bt.isEnabled -> action(true, "enabled")
            answer.code == Activity.RESULT_CANCELED -> action(false, "cancelled")
            else -> action(false, "failed")
        }
    }

    private fun pair(address: String, ms: Int): JSONArray {
        val device = bluetooth().getRemoteDevice(address)
        if (device.bondState == BluetoothDevice.BOND_BONDED) return action(true, "alreadyPaired")
        if (!SystemPrompt.confirm("蓝牙配对", "请求与 $address 配对。请核对设备地址，并在系统页面确认配对信息。", check)) {
            return action(false, "cancelled")
        }
        check()
        if (!device.createBond()) return action(false, "failed")
        // Only the system handles PIN entry and any further confirmation.
        val until = SystemClock.elapsedRealtime() + ms
        var bonding = false
        while (SystemClock.elapsedRealtime() < until) {
            check()
            when (device.bondState) {
                BluetoothDevice.BOND_BONDED -> return action(true, "paired")
                BluetoothDevice.BOND_BONDING -> bonding = true
                BluetoothDevice.BOND_NONE -> if (bonding) return action(false, "failed")
            }
            SystemClock.sleep(120)
        }
        return action(false, "timeout")
    }

    private fun requireWifi(): WifiManager {
        check(wifiSupported) { "设备不支持 Wi-Fi" }
        return wifi ?: error("系统 Wi-Fi 服务不可用")
    }

    @Suppress("DEPRECATION") // Snapshot of primary Wi-Fi, including Android 11 and non-default Wi-Fi networks.
    private fun wifiStatus(): JSONObject {
        val supported = wifiSupported
        val manager = if (supported) wifi else null
        val enabled = available { manager?.isWifiEnabled } == true
        val permission = fine
        val location = locationEnabled
        val info = if (enabled && permission && location) available { manager?.connectionInfo } else null
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val linked = available { cm?.allNetworks?.any { network ->
            cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } } == true
        val connected = enabled && (linked || info?.supplicantState == SupplicantState.COMPLETED)
        val detailed = connected && permission && location
        val ssid = if (detailed) info?.ssid.orEmpty().removeSurrounding("\"") else ""
        val bssid = if (detailed) info?.bssid.orEmpty() else ""
        return JSONObject().put("supported", supported).put("enabled", enabled).put("connected", connected)
            .put("canScan", enabled && permission && location).put("permissionGranted", permission)
            .put("locationEnabled", location)
            .put("ssid", if (ssid == WifiManager.UNKNOWN_SSID) "" else ssid)
            .put("bssid", if (bssid == "02:00:00:00:00:00") "" else bssid)
            .put("rssi", if (connected) info?.rssi ?: -127 else -127)
            .put("frequency", if (connected) info?.frequency ?: -1 else -1)
            .put("linkSpeed", if (connected) info?.linkSpeed ?: -1 else -1)
    }

    @Suppress("DEPRECATION") // Int flags are available on API 30 and above.
    private fun addNetwork(ssid: String, password: String): JSONArray {
        requireWifi()
        WirelessRules.credentials(ssid, password)
        val network = WifiNetworkSuggestion.Builder().setSsid(ssid).apply {
            if (password.isNotEmpty()) setWpa2Passphrase(password)
        }.build()
        // Only the OS settings component may receive credentials, never a third-party intent handler.
        val intent = Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
        val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        val settings = app.packageManager.queryIntentActivities(intent, flags)
            .firstOrNull { it.activityInfo.exported }?.activityInfo
            ?: error("系统未提供保存 Wi-Fi 的入口，请调用 wifi.settings() 手动添加")
        intent.setClassName(settings.packageName, settings.name)
        intent.putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(network))
        val answer = SystemPrompt.launch(intent, check)
        if (answer.code != Activity.RESULT_OK) return action(false, "cancelled")
        val result = answer.data?.getIntegerArrayListExtra(Settings.EXTRA_WIFI_NETWORK_RESULT_LIST)?.firstOrNull()
        return when (result) {
            Settings.ADD_WIFI_RESULT_SUCCESS -> action(true, "added")
            Settings.ADD_WIFI_RESULT_ALREADY_EXISTS -> action(true, "alreadySaved")
            else -> action(false, "failed")
        }
    }

    override fun close() { serial.close() }
}
