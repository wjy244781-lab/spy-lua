package dev.spy.runtime

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.StringReader

/** Keep JSON budget small enough to round-trip through the Lua value bridge. */
internal object JsonCodec {
    fun encode(value: Any): String {
        val wrapped = JSONArray().put(value).toString()
        return wrapped.substring(1, wrapped.length - 1).also {
            require(it.toByteArray().size <= 262144) { "JSON 超过 256 KiB" }
        }
    }

    fun decode(text: String): Any {
        // Android JsonReader expects a container at document level, including for scalar input.
        return JsonReader(StringReader("[$text]")).use { reader ->
            reader.beginArray()
            val data = parse(reader, 0)
            reader.endArray()
            check(reader.peek() == JsonToken.END_DOCUMENT) { "JSON 存在多余数据" }
            data
        }
    }

    private fun parse(reader: JsonReader, depth: Int): Any {
        require(depth <= 16) { "JSON 嵌套超过 16 层" }
        return when (reader.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                val list = JSONArray()
                reader.beginArray()
                while (reader.hasNext()) {
                    require(list.length() < 1024) { "JSON 数组超过 1024 项" }
                    list.put(parse(reader, depth + 1))
                }
                reader.endArray()
                list
            }
            JsonToken.BEGIN_OBJECT -> {
                val obj = JSONObject()
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(!obj.has(key) && obj.length() < 1024) { "JSON 对象有重复键或超过 1024 项" }
                    obj.put(key, parse(reader, depth + 1))
                }
                reader.endObject()
                obj
            }
            JsonToken.NUMBER -> {
                val literal = reader.nextString()
                literal.toLongOrNull() ?: literal.toDouble().also { require(it.isFinite()) }
            }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            JsonToken.STRING -> reader.nextString()
            else -> error("无效的 JSON 数据")
        }
    }
}
