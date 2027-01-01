package dev.spy.system

import java.util.UUID

/** Validate Lua values before any Android action. Never include credentials in failures. */
internal object WirelessRules {
    private val hardwareAddress = Regex("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}")
    private val uuidFormat = Regex("[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}")
    const val SPP = "00001101-0000-1000-8000-00805f9b34fb"

    fun address(raw: String): String {
        val value = raw.uppercase()
        require(hardwareAddress.matches(value) && value != "00:00:00:00:00:00" &&
            value != "FF:FF:FF:FF:FF:FF") { "请输入形如 AA:BB:CC:DD:EE:FF 的蓝牙地址" }
        return value
    }

    fun uuid(value: String): UUID {
        require(uuidFormat.matches(value)) { "蓝牙服务 UUID 须为完整的 36 位格式" }
        return UUID.fromString(value)
    }

    fun number(raw: Any?, default: Int, range: IntRange = 500..30_000, label: String = "超时毫秒数"): Int {
        if (raw == null) return default
        val value = (raw as? Number)?.toDouble()
        require(value != null && value.toInt().toDouble() == value && value.toInt() in range) {
            "$label 须为 ${range.first} 至 ${range.last} 的整数"
        }
        return value.toInt()
    }

    fun credentials(ssid: String, password: String) {
        require(ssid.isNotEmpty() && ssid.toByteArray().size <= 32 && ssid.none(Char::isISOControl)) {
            "Wi-Fi 名称须为 1 至 32 个 UTF-8 字节，不能包含控制字符"
        }
        require(password.isEmpty() || (password.length in 8..63 && password.all { it.code in 32..126 })) {
            "WPA2 密码须为 8 至 63 个可打印 ASCII 字符，开放网络请传空字符串"
        }
    }
}

/** Retain the strongest observation at each address and keep callback memory bounded. */
internal class WirelessSamples<T>(private val limit: Int = 256) {
    private data class Entry<T>(val rssi: Int, val value: T)
    private val seen = mutableMapOf<String, Entry<T>>()

    @Synchronized fun add(address: String, rssi: Int, value: T) {
        if (address.isBlank()) return
        val key = address.uppercase()
        val old = seen[key]
        if (old == null && seen.size >= limit) return
        if (old == null || old.rssi < rssi) seen[key] = Entry(rssi, value)
    }

    @Synchronized fun sorted(): List<T> = seen.values.sortedByDescending { it.rssi }.map { it.value }
}
