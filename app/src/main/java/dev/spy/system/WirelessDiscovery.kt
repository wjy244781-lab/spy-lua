package dev.spy.system

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Prerequisites are checked in Wireless before this worker receives a scanner. */
@SuppressLint("MissingPermission")
internal class WirelessDiscovery(private val app: Context, private val check: () -> Unit) {
    data class Observation(val device: BluetoothDevice, val rssi: Int, val name: String?)

    private fun await(done: CountDownLatch, ms: Int): Boolean {
        val deadline = SystemClock.elapsedRealtime() + ms
        while (true) {
            check()
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) return done.count == 0L
            if (done.await(minOf(75L, left), TimeUnit.MILLISECONDS)) return true
        }
    }

    private fun receiver(vararg names: String, handle: (Intent) -> Unit): BroadcastReceiver {
        val callback = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { handle(intent) }
        }
        val filter = IntentFilter().apply { names.forEach { addAction(it) } }
        // Only protected broadcasts. Bluetooth events can originate from the system Bluetooth app.
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(callback, filter, Context.RECEIVER_EXPORTED)
        else app.registerReceiver(callback, filter)
        return callback
    }

    /** The Lua pause hook may block. Stop our own discovery independently at its deadline. */
    private fun bounded(done: CountDownLatch, ms: Int, stop: () -> Unit) {
        val timer = Executors.newSingleThreadScheduledExecutor()
        val finished = AtomicBoolean()
        fun finish() {
            if (finished.compareAndSet(false, true)) runCatching(stop)
        }
        try {
            timer.schedule({ finish() }, ms.toLong(), TimeUnit.MILLISECONDS)
            await(done, ms)
        } finally {
            finish()
            timer.shutdownNow()
        }
    }

    @Suppress("DEPRECATION")
    fun classic(bt: BluetoothAdapter, ms: Int): List<Observation> {
        check(!bt.isDiscovering) { "系统正在搜索蓝牙设备，请等本轮结束后重试" }
        val done = CountDownLatch(1)
        val samples = WirelessSamples<Observation>()
        val callback = receiver(BluetoothDevice.ACTION_FOUND, BluetoothAdapter.ACTION_DISCOVERY_FINISHED) { event ->
            if (event.action == BluetoothAdapter.ACTION_DISCOVERY_FINISHED) {
                done.countDown()
            } else {
                val device = if (Build.VERSION.SDK_INT >= 33) {
                    event.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else event.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                if (device != null) {
                    val rssi = event.getShortExtra(BluetoothDevice.EXTRA_RSSI, -127).toInt()
                    samples.add(device.address, rssi, Observation(device, rssi, event.getStringExtra(BluetoothDevice.EXTRA_NAME)))
                }
            }
        }
        try {
            check()
            check(bt.startDiscovery()) { "系统拒绝启动蓝牙扫描，请检查权限或稍后重试" }
            bounded(done, ms) { if (done.count != 0L) bt.cancelDiscovery() }
        } finally {
            app.unregisterReceiver(callback)
        }
        return samples.sorted()
    }

    fun ble(bt: BluetoothAdapter, ms: Int): List<Observation> {
        val scanner = bt.bluetoothLeScanner ?: error("低功耗蓝牙扫描器不可用")
        val samples = WirelessSamples<Observation>()
        val done = CountDownLatch(1)
        val failed = AtomicInteger()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device
                samples.add(device.address, result.rssi, Observation(device, result.rssi, result.scanRecord?.deviceName))
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onScanResult(0, it) }
            }

            override fun onScanFailed(errorCode: Int) {
                failed.set(errorCode)
                done.countDown()
            }
        }
        scanner.startScan(callback)
        bounded(done, ms) { scanner.stopScan(callback) }
        check(failed.get() == 0) { "低功耗蓝牙扫描失败，系统错误码 " + failed.get() }
        return samples.sorted()
    }

    @Suppress("DEPRECATION") // startScan is still the public request API. Android may throttle it.
    fun wifi(manager: WifiManager, ms: Int): JSONArray {
        val done = CountDownLatch(1)
        val updated = AtomicBoolean()
        val callback = receiver(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) { event ->
            updated.set(event.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false))
            done.countDown()
        }
        val fresh = try {
            check()
            manager.startScan() && await(done, ms) && updated.get()
        } finally {
            app.unregisterReceiver(callback)
        }
        check()
        val samples = WirelessSamples<JSONObject>()
        for (item in manager.scanResults) {
            val address = item.BSSID.orEmpty()
            samples.add(address, item.level, JSONObject()
                .put("ssid", item.SSID.orEmpty()).put("bssid", address)
                .put("rssi", item.level).put("frequency", item.frequency)
                .put("capabilities", item.capabilities.orEmpty().take(512)))
        }
        return JSONArray().put(JSONArray(samples.sorted())).put(fresh)
    }
}
