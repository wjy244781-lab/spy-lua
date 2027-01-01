package dev.spy.system

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** One authenticated RFCOMM connection per Lua invocation. No background reconnect or listener. */
internal class WirelessSerial(private val check: () -> Unit) : AutoCloseable {
    @Volatile private var socket: BluetoothSocket? = null
    val connected get() = socket?.isConnected == true

    @SuppressLint("MissingPermission") // Wireless checks BLUETOOTH_CONNECT before calling open.
    fun open(device: BluetoothDevice, uuid: UUID, ms: Int): Boolean {
        check(socket == null) { "请先关闭当前蓝牙串口" }
        val details = "与已配对设备 " + device.address + " 建立蓝牙串口连接。\n服务 UUID\n" +
            uuid + "\n在本次运行中，该脚本可以收发数据。只允许你信任的设备和脚本。"
        if (!SystemPrompt.confirm("蓝牙串口", details, check)) return false
        check()
        check(device.bondState == BluetoothDevice.BOND_BONDED) { "设备配对状态已变化" }
        socket = device.createRfcommSocketToServiceRecord(uuid)
        return io(ms) { it.connect(); true }
    }

    fun write(bytes: ByteArray, ms: Int) = io(ms) {
        it.outputStream.write(bytes)
        it.outputStream.flush()
        bytes.size
    }

    fun read(size: Int, ms: Int) = io(ms) {
        val data = ByteArray(size)
        val count = it.inputStream.read(data)
        if (count < 0) throw IOException("连接已关闭")
        data.copyOf(count)
    }

    private fun <T> io(ms: Int, task: (BluetoothSocket) -> T): T {
        val channel = socket ?: error("请先打开蓝牙串口")
        val timer = Executors.newSingleThreadScheduledExecutor()
        val worker = Executors.newSingleThreadExecutor()
        val timedOut = AtomicBoolean()
        val job = worker.submit<T> { task(channel) }
        // BluetoothSocket.close aborts a pending connect/read/write even if the Lua thread is paused.
        val deadline = timer.schedule({
            if (!job.isDone) {
                timedOut.set(true)
                runCatching { channel.close() }
                job.cancel(true)
            }
        }, ms.toLong(), TimeUnit.MILLISECONDS)
        var success = false
        try {
            while (true) {
                check()
                try {
                    val value = job.get(75, TimeUnit.MILLISECONDS)
                    if (timedOut.get()) error("蓝牙串口超时，连接已关闭")
                    success = true
                    return value
                } catch (_: TimeoutException) {
                    if (timedOut.get()) error("蓝牙串口超时，连接已关闭")
                } catch (_: java.util.concurrent.CancellationException) {
                    error("蓝牙串口超时，连接已关闭")
                } catch (e: ExecutionException) {
                    if (timedOut.get()) error("蓝牙串口超时，连接已关闭")
                    throw IOException("蓝牙串口通信失败，请检查设备、配对状态和服务 UUID", e.cause)
                }
            }
        } finally {
            deadline.cancel(false)
            if (!success) disconnect()
            timer.shutdownNow()
            worker.shutdownNow()
        }
    }

    fun disconnect(): Boolean {
        val current = socket ?: return false
        socket = null
        return runCatching { current.close() }.isSuccess
    }

    override fun close() { disconnect() }
}
