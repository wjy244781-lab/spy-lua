package dev.spy.automation

import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject

/** Parses the optional trailing Lua options table before any screenshot is taken. */
internal class VisualOptions(args: JSONArray, index: Int, vararg allow: String) {
    private val options = when (val value = args.opt(index)) {
        null -> JSONObject()
        is JSONObject -> value
        is JSONArray -> if (value.length() == 0) JSONObject() else error("选项应为键值表")
        else -> error("选项应为键值表")
    }

    init {
        require(args.length() in index..index + 1) { "参数数量错误" }
        val supported = allow.toMutableSet()
        supported.add("region")
        if (supported.remove("filter")) supported.addAll(listOf("mode", "threshold", "invert", "radius", "bias"))
        for (key in options.keys()) require(key in supported) { "无效识图选项 $key" }
    }

    private fun number(key: String, default: Double): Double = if (!options.has(key)) default else
        (options.get(key) as? Number)?.toDouble() ?: error("$key 须为数字")

    private fun integer(key: String, default: Int): Int {
        val n = number(key, default.toDouble())
        require(n == n.toInt().toDouble()) { "$key 须为整数" }
        return n.toInt()
    }

    private fun flag(key: String): Boolean = if (!options.has(key)) false else
        options.get(key) as? Boolean ?: error("$key 须为布尔值")

    val region = if (!options.has("region")) JSONArray() else options.getJSONArray("region").also {
        require(it.length() == 4) { "region 须为 {左, 上, 右, 下}" }
    }
    val order = when (options.opt("direction") ?: "tl") {
        "tl" -> ScanOrder.TOP_LEFT
        "tr" -> ScanOrder.TOP_RIGHT
        "bl" -> ScanOrder.BOTTOM_LEFT
        "br" -> ScanOrder.BOTTOM_RIGHT
        else -> throw IllegalArgumentException("direction 须为 tl、tr、bl 或 br")
    }
    val filter = PixelFilter(
        if (options.has("mode")) options.getString("mode") else "rgb",
        integer("threshold", 127), integer("radius", 8), integer("bias", 6), flag("invert")
    )
    val overwrite = flag("overwrite")
    val tolerance = Pixels.tolerance(number("similarity", 0.9))
    val deviation = if (!options.has("deviation")) null else integer("deviation", 0).also {
        require(it in 0..0xffffff) { "主点偏色须为 0xRRGGBB" }
    }
    val zoom = number("zoom", 1.0).also { require(it in 1.0..3.0) { "OCR 放大倍数须为 1 至 3" } }
    val scales = if (!options.has("scales")) listOf(1.0) else options.getJSONArray("scales").let { list ->
        require(list.length() in 1..12) { "请提供 1 至 12 个模板倍率" }
        List(list.length()) {
            val scale = (list.opt(it) as? Number)?.toDouble()
            require(scale != null && scale in 0.25..4.0) { "模板倍率须为 0.25 至 4" }
            scale
        }
    }
}

internal fun PixelFilter.render(output: Bitmap, check: () -> Unit) {
    if (identity) return
    val w = output.width
    val h = output.height
    val pixels = Pixels(w, h, IntArray(w * h))
    output.getPixels(pixels.data, 0, w, 0, 0, w, h)
    apply(pixels, check)
    output.setPixels(pixels.data, 0, w, 0, 0, w, h)
}
