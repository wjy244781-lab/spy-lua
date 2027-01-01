package dev.spy.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class DeviceTools(private val context: Context, private val checkpoint: () -> Unit) {
    private val sensors by lazy { context.getSystemService(SensorManager::class.java) }
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private var torchId: String? = null
    private var vibration: Vibrator? = null

    fun call(op: String, args: JSONArray): JSONArray {
        val value = when (op) {
            "device.info" -> JSONObject().apply {
                put("brand", Build.BRAND)
                put("manufacturer", Build.MANUFACTURER)
                put("model", Build.MODEL)
                put("android", Build.VERSION.RELEASE)
                put("sdk", Build.VERSION.SDK_INT)
                put("abi", Build.SUPPORTED_ABIS.firstOrNull().orEmpty())
                put("language", context.resources.configuration.locales.get(0).toLanguageTag())
                put("density", context.resources.displayMetrics.density.toDouble())
                put("interactive", context.getSystemService(PowerManager::class.java).isInteractive)
                put("locked", context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
            }
            "device.battery" -> battery()
            "device.network" -> network()
            "device.storage" -> StatFs(context.filesDir.path).let {
                JSONObject().put("totalBytes", it.totalBytes).put("availableBytes", it.availableBytes)
            }
            "device.sensors" -> JSONArray().apply {
                for (s in sensors.getSensorList(Sensor.TYPE_ALL).take(256)) {
                    put(JSONObject().put("name", s.name).put("type", s.type).put("id", s.stringType)
                        .put("readable", s.type in supportedTypes))
                }
            }
            "device.sensor" -> sample(args)
            "device.vibrate" -> vibrate(intArg(args, 0, 1..5000))
            "device.torch" -> torch(args.opt(0) as? Boolean ?: error("手电筒开关需要 true 或 false"))
            "device.mediaVolume", "device.setMediaVolume" -> {
                val stream = AudioManager.STREAM_MUSIC
                val max = audio.getStreamMaxVolume(stream)
                val min = audio.getStreamMinVolume(stream)
                if (op == "device.setMediaVolume") {
                    check(!audio.isVolumeFixed) { "设备固定了音量" }
                    audio.setStreamVolume(stream, intArg(args, 0, min..max), AudioManager.FLAG_SHOW_UI)
                }
                JSONObject().put("level", audio.getStreamVolume(stream)).put("max", max).put("min", min)
                    .put("fixed", audio.isVolumeFixed)
            }
            else -> error("未知设备指令 $op")
        }
        return JSONArray().put(value)
    }

    private fun battery(): JSONObject {
        val data = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = data?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = data?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val manager = context.getSystemService(BatteryManager::class.java)
        return JSONObject().apply {
            put("percent", if (level >= 0 && scale > 0) level * 100 / scale else -1)
            put("charging", manager.isCharging)
            put("powerSave", context.getSystemService(PowerManager::class.java).isPowerSaveMode)
            put("plugged", (data?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
            put("voltageMv", data?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1)
            if (data?.hasExtra(BatteryManager.EXTRA_TEMPERATURE) == true)
                put("temperatureC", data.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0)
        }
    }

    private fun network(): JSONObject {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val caps = manager.getNetworkCapabilities(manager.activeNetwork)
        val type = when {
            caps == null -> "none"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "bluetooth"
            else -> "other"
        }
        return JSONObject().put("type", type).put("connected", caps != null)
            .put("validated", caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
            .put("metered", caps != null && manager.isActiveNetworkMetered)
    }

    private val supportedTypes = setOf(
        Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD,
        Sensor.TYPE_GRAVITY, Sensor.TYPE_LIGHT, Sensor.TYPE_PROXIMITY, Sensor.TYPE_PRESSURE,
        Sensor.TYPE_AMBIENT_TEMPERATURE, Sensor.TYPE_RELATIVE_HUMIDITY, Sensor.TYPE_ROTATION_VECTOR
    )

    private fun sample(args: JSONArray): JSONObject {
        val type = intArg(args, 0, 1..65535)
        require(type in supportedTypes) { "仅支持运动、环境与距离传感器" }
        val timeout = if (args.length() > 1) intArg(args, 1, 100..10000) else 2000
        val sensor = sensors.getDefaultSensor(type) ?: error("本机没有此传感器")
        val latch = CountDownLatch(1)
        var sample: JSONObject? = null
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                if (sample != null || event.values.any { !it.isFinite() }) return
                val raw = JSONArray()
                event.values.forEach { raw.put(it.toDouble()) }
                sample = JSONObject().put("type", type).put("values", raw).put("accuracy", event.accuracy)
                latch.countDown()
            }
        }
        check(sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL,
            Handler(Looper.getMainLooper()))) { "传感器注册失败" }
        try {
            val end = SystemClock.elapsedRealtime() + timeout
            while (!latch.await(50, TimeUnit.MILLISECONDS)) {
                checkpoint()
                if (SystemClock.elapsedRealtime() >= end) error("等待传感器数据超时，试试在前台执行")
            }
            return checkNotNull(sample)
        } finally {
            sensors.unregisterListener(listener)
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate(duration: Int): Boolean {
        val motor = if (Build.VERSION.SDK_INT >= 31)
            context.getSystemService(VibratorManager::class.java).defaultVibrator
        else context.getSystemService(Vibrator::class.java)
        if (!motor.hasVibrator()) return false
        motor.vibrate(VibrationEffect.createOneShot(duration.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
        vibration = motor
        return true
    }

    @SuppressLint("MissingPermission")
    private fun torch(enabled: Boolean): Boolean {
        val cameras = context.getSystemService(CameraManager::class.java)
        if (!enabled && torchId == null) return false
        check(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            "请先在工具页授予手电筒所需的相机权限"
        }
        val id = torchId ?: cameras.cameraIdList.firstOrNull {
            cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return false
        cameras.setTorchMode(id, enabled)
        torchId = if (enabled) id else null
        return true
    }

    fun close(cancelled: Boolean) {
        if (torchId != null) runCatching { torch(false) }
        if (cancelled) runCatching { vibration?.cancel() }
    }
}

internal fun intArg(args: JSONArray, index: Int, range: IntRange): Int {
    val value = (args.opt(index) as? Number)?.toDouble()
    require(value != null && value.toInt() in range && value == value.toInt().toDouble()) {
        "第 " + (index + 1) + " 个参数需为 " + range.first + " 到 " + range.last + " 之间的整数"
    }
    return value.toInt()
}
