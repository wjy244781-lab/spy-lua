package dev.spy.ui

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

private fun caption(value: Any?, label: String, limit: Int = 40): String {
    require(value is String && value.isNotBlank() && value.length <= limit && !value.any(Char::isISOControl)) {
        "$label 应为 1 到 $limit 个字符的单行文字"
    }
    return value
}

private fun choices(value: Any?, label: String, minimum: Int): List<String> {
    require(value is JSONArray && value.length() in minimum..32) {
        "$label 应为包含 $minimum 到 32 项的数组"
    }
    val options = List(value.length()) { caption(value.opt(it), "$label 第 ${it + 1} 项", 64) }
    require(options.distinct().size == options.size) { "$label 不能有重复项" }
    return options
}

/** Preserve integer results through the Lua wire and avoid silently rounding large integers. */
internal class NumericRule(private val name: String, spec: JSONObject) {
    private val integer = (spec.opt("integer") ?: false).also {
        require(it is Boolean) { "「$name」的 integer 应为布尔值" }
    } == true
    private val min = spec.opt("min")?.let { numeric(it, "min") }
    private val max = spec.opt("max")?.let { numeric(it, "max") }
    init {
        require(min == null || max == null || min.toDouble() <= max.toDouble()) {
            "「$name」的 min 不能大于 max"
        }
    }

    val allowsDecimal get() = !integer
    val allowsNegative get() = min == null || min.toDouble() < 0
    val hint = listOfNotNull(
        if (integer) "整数" else "数值",
        min?.let { "最小 ${display(it)}" },
        max?.let { "最大 ${display(it)}" }
    ).joinToString(" · ")

    fun display(value: Number): String = BigDecimal.valueOf(value.toDouble()).stripTrailingZeros().toPlainString()

    private fun numeric(value: Any, label: String): Number {
        require(value is Number && value.toDouble().isFinite()) { "「$name」的 $label 应为有限数字" }
        val n = value.toDouble()
        if (!integer) return n
        require(n % 1.0 == 0.0 && n in -9007199254740991.0..9007199254740991.0) {
            "「$name」的 $label 应为整数，绝对值不能超过 9007199254740991"
        }
        return n.toLong()
    }

    fun validate(value: Any): Number {
        val n = numeric(value, "值")
        min?.let { require(n.toDouble() >= it.toDouble()) { "「$name」不得低于 ${display(it)}" } }
        max?.let { require(n.toDouble() <= it.toDouble()) { "「$name」不得高于 ${display(it)}" } }
        return n
    }

    fun read(text: String): Number {
        val raw = text.trim().replace(',', '.')
        require(raw.isNotEmpty()) { "请填写「$name」" }
        if (integer) return validate(raw.toLongOrNull() ?: errorInput("整数"))
        require(Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)").matches(raw)) {
            "「$name」请输入整数或小数"
        }
        val n = raw.toDoubleOrNull() ?: errorInput("数值")
        require(n != 0.0 || raw.none { it in '1'..'9' }) { "「$name」的数值太小" }
        return validate(n)
    }

    private fun errorInput(type: String): Nothing = throw IllegalArgumentException("「$name」请输入有效的$type")
}

internal class FormField(spec: JSONObject, position: Int) {
    val name = caption(spec.opt("name"), "第 $position 个参数的 name")
    val type = (spec.opt("type") ?: "input") as? String ?: error("「$name」的 type 应为字符串")
    val numeric = if (type == "number") NumericRule(name, spec) else null
    val options = if (type == "select" || type == "multi") choices(spec.opt("options"), "「$name」的 options", 1) else emptyList()
    val initial: Any?

    init {
        require(numeric != null || listOf("min", "max", "integer").none(spec::has)) {
            "「$name」只有 number 可设置 min、max 或 integer"
        }
        require(options.isNotEmpty() || !spec.has("options")) { "「$name」只有 select 和 multi 可设置 options" }
        val value = spec.opt("default")
        initial = when (type) {
            "input" -> validate(when (value) {
                null, false -> ""
                is String, is Number, true -> value.toString()
                else -> error("「$name」的 default 应为文字或数字")
            })
            "switch" -> validate(value ?: false)
            "number" -> value?.let { validate(it) }
            "select" -> validate(value ?: options.first())
            "multi" -> validate(value ?: JSONArray())
            else -> error("「$name」的 type 仅支持 input、switch、number、select、multi")
        }
    }

    private fun validate(value: Any): Any = when (type) {
        "input" -> {
            require(value is String && value.length <= 256) { "「$name」的文字最多 256 个字符" }
            value
        }
        "switch" -> {
            require(value is Boolean) { "「$name」的 default 应为布尔值" }
            value
        }
        "number" -> requireNotNull(numeric).validate(value)
        "select" -> {
            require(value is String && value in options) { "「$name」的 default 必须是 options 中的文字" }
            value
        }
        else -> {
            val labels = choices(value, "「$name」的 default", 0)
            require(labels.all { it in options }) { "「$name」的 default 含有 options 以外的选项" }
            JSONArray(options.filter { it in labels })
        }
    }

    /** Never carry a stale value into a different kind of field, or one with changed constraints. */
    fun restore(saved: JSONObject?): Any? {
        val item = saved?.optJSONObject(name) ?: return initial
        if (item.opt("type") != type) return initial
        val value = item.opt("value") ?: return initial
        return try { validate(value) } catch (_: IllegalArgumentException) { initial }
    }
}

internal class FormSpec(items: JSONArray) {
    val kind = items.optString(0)
    val fields: List<FormField>
    val title: String
    val message: String
    val initial: String
    val preset: String?

    init {
        if (kind == "form") {
            val rows = items.optJSONArray(1)
            require(rows != null && rows.length() in 1..12) { "请配置 1 到 12 个参数" }
            fields = List(rows.length()) {
                FormField(rows.optJSONObject(it) ?: error("第 ${it + 1} 个参数应含有 name"), it + 1)
            }
            require(fields.distinctBy { it.name }.size == fields.size) { "参数名不能重复" }
            val settings = items.opt(2) ?: JSONObject()
            require(settings is JSONObject) { "showConfig 的第二个参数应为选项表" }
            for (key in settings.keys()) require(key in setOf("title", "preset", "remember")) { "未知的表单选项 $key" }
            val remember = settings.opt("remember") ?: false
            require(remember is Boolean) { "remember 应为布尔值" }
            preset = if (remember) caption(settings.opt("preset"), "开启记忆时的 preset", 64) else null
            title = settings.opt("title")?.let { caption(it, "title", 60) }.orEmpty()
            message = ""
            initial = ""
        } else {
            require(kind in setOf("alert", "confirm", "input")) { "未知的对话框类型" }
            fields = emptyList()
            preset = null
            val text = items.opt(1)
            require(text is String && text.isNotBlank() && text.length <= 4096) { "消息应为 1 到 4096 个字符" }
            message = text
            title = if (items.opt(2) == "") "" else caption(items.opt(2), "title", 60)
            val value = items.opt(3) ?: ""
            require(value is String && value.length <= 256) { "dialog.input 的默认文字最多 256 个字符" }
            initial = value
        }
    }

    fun key(script: String): String? = preset?.let { "${script.length}:$script:$it" }

    fun save(result: JSONObject): String {
        val record = JSONObject()
        for (field in fields) {
            record.put(field.name, JSONObject().put("type", field.type).put("value", result.get(field.name)))
        }
        return record.toString()
    }
}
