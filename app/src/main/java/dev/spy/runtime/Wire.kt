package dev.spy.runtime

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Data frames use fixed-width big-endian fields and ordinary UTF-8 (including emoji). */
internal object Wire {
    fun call(frame: ByteArray, handle: (String, JSONArray) -> JSONArray): ByteArray {
        val input = DataInputStream(ByteArrayInputStream(frame))
        val op = input.readText(64)
        val args = input.value(0) as? JSONArray ?: error("参数应为数组")
        require(input.available() == 0)
        return encode(handle(op, args))
    }

    private fun DataInputStream.readText(limit: Int): String {
        val size = readInt()
        require(size in 0..minOf(available(), limit)) { "字符串过大" }
        return ByteArray(size).also { readFully(it) }.decodeToString()
    }

    private fun DataInputStream.value(depth: Int): Any = when (readByte().toInt().toChar()) {
        'N' -> JSONObject.NULL
        'I' -> readLong()
        'T' -> true
        'F' -> false
        'S' -> readText(262144)
        'D' -> readDouble().also { require(it.isFinite()) { "数值必须有限" } }
        'A' -> {
            val size = readInt()
            require(depth < 18 && size in 0..1024) { "数组过大或嵌套过深" }
            JSONArray().apply { repeat(size) { put(this@value.value(depth + 1)) } }
        }
        'O' -> {
            val size = readInt()
            require(depth < 18 && size in 0..1024) { "对象过大或嵌套过深" }
            JSONObject().apply {
                repeat(size) {
                    val key = this@value.value(depth + 1) as? String ?: error("对象键无效")
                    put(key, this@value.value(depth + 1))
                }
            }
        }
        else -> error("无法解析参数")
    }

    fun encode(data: Any): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { it.appendValue(data) }
        require(buffer.size() <= 1048576) { "结果过大，请缩小区域" }
        return buffer.toByteArray()
    }

    private fun DataOutputStream.appendValue(value: Any) {
        when (value) {
            JSONObject.NULL -> writeByte('N'.code)
            is String -> {
                writeByte('S'.code)
                val utf = value.encodeToByteArray()
                writeInt(utf.size)
                write(utf)
            }
            is Int, is Long -> { writeByte('I'.code); writeLong((value as Number).toLong()) }
            is Number -> { writeByte('D'.code); writeDouble(value.toDouble()) }
            is Boolean -> writeByte(if (value) 'T'.code else 'F'.code)
            is JSONArray -> {
                writeByte('A'.code)
                writeInt(value.length())
                repeat(value.length()) { appendValue(value.get(it)) }
            }
            is JSONObject -> {
                writeByte('O'.code)
                writeInt(value.length())
                for (key in value.keys()) { appendValue(key); appendValue(value.get(key)) }
            }
            else -> error("不支持的结果类型")
        }
    }
}
