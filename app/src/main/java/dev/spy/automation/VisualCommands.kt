package dev.spy.automation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import dev.spy.Spy
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Translates logical Lua coordinates into one consistent frame for a visual operation. */
internal class VisualCommands(private val device: Device, private val check: () -> Unit) {
    private fun JSONArray.rgb(i: Int): Int = integer(i).also {
        require(it in 0..0xffffff) { "颜色须为 0xRRGGBB" }
    }

    private fun JSONArray.tolerance(i: Int, default: Double = 0.9): Int {
        val value = if (i >= length()) default else
            (opt(i) as? Number)?.toDouble() ?: error("相似度须为数字")
        return Pixels.tolerance(value)
    }

    fun call(op: String, args: JSONArray): JSONArray = when (op) {
        "keepScreen" -> {
            val enabled = args.opt(0)
            require(args.length() == 1 && enabled is Boolean) { "keepScreen 需要一个布尔值" }
            device.keepScreen(enabled)
            JSONArray().put(true)
        }
        "saveScreen" -> save(args)
        "saveFilteredScreen" -> {
            val options = VisualOptions(args, 1, "filter", "overwrite")
            val saveArgs = JSONArray().put(args.string(0))
            for (i in 0 until options.region.length()) saveArgs.put(options.region.get(i))
            save(saveArgs.put(options.overwrite), options.filter)
        }
        "findMultiColorEx", "findImageEx", "imageStats" -> advanced(op, args)
        "captureGlyph", "readGlyphs" -> glyphs(op == "captureGlyph", args)
        "getColor", "getPixel", "getColorRGB", "compareColor", "getColors" -> device.readFrame { image ->
            val x = device.horizontal(image.width)
            val y = device.vertical(image.height)
            fun color(px: Int, py: Int) = image.getPixel(x.pixel(px), y.pixel(py)) and 0xffffff
            if (op == "getColors") {
                val points = args.getJSONArray(0)
                require(points.length() <= 1024) { "一次最多读取 1024 个点" }
                val colors = JSONArray()
                for (i in 0 until points.length()) {
                    if (i % 64 == 0) check()
                    val pair = when (val point = points.get(i)) {
                        is JSONArray -> point
                        is JSONObject -> JSONArray().put(point.get("x")).put(point.get("y"))
                        else -> error("坐标应为 {x, y} 或 {x=..., y=...}")
                    }
                    require(pair.length() == 2) { "坐标须为两个数字" }
                    colors.put(color(pair.integer(0), pair.integer(1)))
                }
                JSONArray().put(colors)
            } else {
                val pixel = color(args.integer(0), args.integer(1))
                when (op) {
                    "compareColor" -> JSONArray().put(Pixels.near(pixel, args.rgb(2), args.tolerance(3, 1.0)))
                    "getColorRGB" -> JSONArray().put(pixel ushr 16).put((pixel ushr 8) and 255).put(pixel and 255)
                    else -> JSONArray().put(pixel)
                }
            }
        }
        else -> search(op, args)
    }

    private data class Area(val x: Axis, val y: Axis, val physical: Rect, val logical: Rect)

    private fun glyphs(capture: Boolean, args: JSONArray): JSONArray {
        val index = if (capture) 0 else 1
        val raw = args.opt(index) as? JSONObject ?: error("请指定点阵选项和 region 区域")
        val fields = mutableListOf("threshold", "invert", "color", "tolerance")
        if (!capture) fields.addAll(listOf("maxErrors", "limit"))
        val options = VisualOptions(args, index, *fields.toTypedArray())
        require(options.region.length() == 4) { "点阵须指定 region 区域" }
        fun number(key: String, default: Int, range: IntRange): Int {
            if (!raw.has(key)) return default
            val n = (raw.get(key) as? Number)?.toDouble() ?: error("$key 应为整数")
            require(n == n.toInt().toDouble() && n.toInt() in range) { "$key 应为 $range 范围内的整数" }
            return n.toInt()
        }
        val color = if (raw.has("color")) number("color", 0, 0..0xffffff) else null
        require(if (color == null) !raw.has("tolerance") else !raw.has("threshold")) {
            "请使用 threshold，或使用 color 和 tolerance"
        }
        val tolerance = number("tolerance", 0, 0..255)
        val errors = number("maxErrors", 0, 0..64)
        val limit = number("limit", 100, 1..256)
        val dictionary = if (capture) emptyList() else {
            val entries = args.getJSONArray(0)
            require(entries.length() in 1..64) { "字库需要 1～64 个条目" }
            List(entries.length()) { i ->
                val entry = entries.getJSONObject(i)
                val rows = entry.getJSONArray("rows")
                require(rows.length() in 1..64) { "点阵行数须为 1～64" }
                Glyph(entry.opt("text") as? String ?: error("点阵标签须为字符串"), List(rows.length()) { rows.string(it) })
            }
        }
        val (region, frame) = device.readFrame { image ->
            val region = area(image, options.region, 0, true)
            val bounds = region.physical
            require(bounds.width().toLong() * bounds.height() <= 1_500_000) { "点阵区域最多 150 万像素" }
            require(!capture || bounds.width() <= 64 && bounds.height() <= 64) { "点阵宽高最多 64 个实际像素" }
            region to image.pixels(bounds)
        }
        val end = SystemClock.currentThreadTimeMillis() + 5000
        val reader = GlyphReader(frame, color, tolerance, options.filter.threshold, options.filter.invert) {
            check()
            require(SystemClock.currentThreadTimeMillis() <= end) { "点阵识别超时，请缩小区域" }
        }
        if (capture) {
            val rows = reader.rows()
            return JSONArray().put(JSONArray(rows)).put(rows.any { '1' in it } && rows.any { '0' in it })
        }
        val result = reader.read(dictionary, errors, limit)
        val (x, y, bounds) = region
        fun sx(px: Int) = x.toLogical(bounds.left + px)
        fun sy(py: Int) = y.toLogical(bounds.top + py)
        val hits = JSONArray(result.hits.map { hit ->
            JSONObject().put("text", hit.glyph.text).put("errors", hit.errors).put("score", hit.score)
                .put("x", sx((hit.x + hit.right) / 2)).put("y", sy((hit.y + hit.bottom) / 2))
                .put("left", sx(hit.x)).put("top", sy(hit.y)).put("right", sx(hit.right)).put("bottom", sy(hit.bottom))
        })
        return JSONArray().put(result.text).put(hits).put(result.more)
    }

    private fun area(image: Bitmap, args: JSONArray, start: Int, cropped: Boolean): Area {
        val x = device.horizontal(image.width)
        val y = device.vertical(image.height)
        val logical = if (cropped) Rect(
            args.integer(start), args.integer(start + 1), args.integer(start + 2), args.integer(start + 3)
        ) else Rect(0, 0, x.logical, y.logical)
        val physical = Rect(
            x.pixel(logical.left), y.pixel(logical.top), x.toPhysical(logical.right), y.toPhysical(logical.bottom)
        )
        require(!physical.isEmpty) { "区域为空" }
        return Area(x, y, physical, logical)
    }

    private fun search(op: String, args: JSONArray): JSONArray {
        val all = op.startsWith("findAll")
        val counting = op.startsWith("count")
        val multi = op.endsWith("MultiColor")
        val similarity = if (multi) 2 else 1
        val tolerance = args.tolerance(similarity)
        val start = similarity + 1
        val extras = (args.length() - start).coerceAtLeast(0)
        val cropped = extras >= 4
        val tail = extras - if (cropped) 4 else 0
        require(tail == 0 || all && tail == 1) { "区域须为左、上、右、下四个坐标，findAll 系列可在末尾加条数" }
        // One extra hit tells the caller whether the list was actually truncated.
        val stopAfter = when {
            counting -> 0
            all -> {
                val limit = if (tail == 1) args.integer(args.length() - 1) else 100
                require(limit in 1..1000) { "返回条数应介于 1 到 1000" }
                limit + 1
            }
            else -> 1
        }
        val (region, frame) = device.readFrame { image ->
            val region = area(image, args, start, cropped)
            region to image.pixels(region.physical)
        }
        val (x, y, bounds) = region
        val deadline = SystemClock.currentThreadTimeMillis() + 8000
        val guard = {
            check()
            require(SystemClock.currentThreadTimeMillis() <= deadline) { "识别耗时过长，请缩小查找区域" }
        }
        val matches = when {
            op.endsWith("Image") -> {
                val template = template(args.string(0), x, y, frame)
                if (template == null) Matches(stopAfter) else frame.imageMatches(template, tolerance, stopAfter, check = guard)
            }
            multi -> {
                val points = args.getJSONArray(1)
                require(points.length() in 1..64) { "多点找色需提供 1 至 64 个偏移点" }
                val offsets = List(points.length()) {
                    val point = points.getJSONArray(it)
                    require(point.length() == 3) { "每个偏移点应为 {dx, dy, color}" }
                    ColorOffset(x.delta(point.integer(0)), y.delta(point.integer(1)), point.rgb(2))
                }
                frame.colorMatches(args.rgb(0), tolerance, offsets, stopAfter, check = guard)
            }
            else -> frame.colorMatches(args.rgb(0), tolerance, emptyList(), stopAfter, check = guard)
        }
        guard()
        if (counting) return JSONArray().put(matches.count)
        fun scriptX(point: Point) = x.toLogical(bounds.left + point.x)
        fun scriptY(point: Point) = y.toLogical(bounds.top + point.y)
        if (!all) {
            val point = matches.points.firstOrNull() ?: return JSONArray().put(-1).put(-1)
            return JSONArray().put(scriptX(point)).put(scriptY(point))
        }
        val list = JSONArray()
        for (point in matches.points.take(stopAfter - 1)) {
            list.put(JSONObject().put("x", scriptX(point)).put("y", scriptY(point)))
        }
        return JSONArray().put(list).put(matches.count == stopAfter)
    }

    private fun advanced(op: String, args: JSONArray): JSONArray {
        val options = when (op) {
            "imageStats" -> VisualOptions(args, 0)
            "findImageEx" -> VisualOptions(args, 1, "filter", "direction", "scales", "similarity")
            else -> VisualOptions(args, 2, "deviation", "direction", "similarity")
        }
        val (region, frame) = device.readFrame { image ->
            val region = area(image, options.region, 0, options.region.length() == 4)
            require(region.physical.width().toLong() * region.physical.height() <= 6_000_000) {
                "高级识图请将查找区域限制在 600 万像素以内"
            }
            region to image.pixels(region.physical)
        }
        val (x, y, bounds) = region
        val deadline = SystemClock.currentThreadTimeMillis() + 8000
        val guard = {
            check()
            require(SystemClock.currentThreadTimeMillis() <= deadline) { "识别超时，请缩小查找区域或减少倍率" }
        }
        fun result(p: Point?) = if (p == null) JSONArray().put(-1).put(-1) else
            JSONArray().put(x.toLogical(bounds.left + p.x)).put(y.toLogical(bounds.top + p.y))
        if (op == "imageStats") {
            val stats = PixelStats().collect(frame, guard)
            return JSONArray().put(JSONObject().apply {
                put("mean", stats.mean)
                put("stddev", stats.deviation)
                put("min", stats.min)
                put("max", stats.max)
                put("threshold", stats.threshold())
                put("r", stats.meanR)
                put("g", stats.meanG)
                put("b", stats.meanB)
            })
        }
        if (op == "findMultiColorEx") {
            val points = args.getJSONArray(1)
            require(points.length() <= 64) { "最多提供 64 个偏移点" }
            val offsets = List(points.length()) {
                val p = points.getJSONArray(it)
                require(p.length() in 3..4) { "每个偏移点应为 {dx, dy, color[, deviation]}" }
                ColorOffset(x.delta(p.integer(0)), y.delta(p.integer(1)), p.rgb(2),
                    if (p.length() == 4) p.rgb(3) else null)
            }
            return result(frame.colorMatches(args.rgb(0), options.tolerance, offsets, 1, options.order,
                options.deviation, guard).points.firstOrNull())
        }
        val source = decode(args.string(0))
        try {
            options.filter.apply(frame, guard)
            val seen = mutableSetOf<Pair<Int, Int>>()
            for (scale in options.scales) {
                guard()
                val w = x.scaledLength(source.width, scale)
                val h = y.scaledLength(source.height, scale)
                if (w > frame.width || h > frame.height || !seen.add(w to h)) continue
                val template = resized(source, w, h)
                options.filter.apply(template, guard)
                val match = frame.imageMatches(template, options.tolerance, 1, options.order, guard)
                guard()
                if (match.count > 0) return result(match.points.first()).put(scale)
            }
            return result(null).put(0)
        } finally {
            source.recycle()
        }
    }

    private fun save(args: JSONArray, filter: PixelFilter = PixelFilter()): JSONArray {
        val name = args.string(0)
        require(name.endsWith(".png", ignoreCase = true)) { "区域模板需要使用 .png 文件名" }
        val overwrite = args.opt(args.length() - 1) as? Boolean
        val end = args.length() - if (overwrite == null) 0 else 1
        require(end == 1 || end == 5) { "请提供模板名、可选区域和可选覆盖开关" }
        // Resolve and validate the filename before allocating or capturing screen contents.
        val file = Spy.image(name)
        check(overwrite == true || !file.exists()) { "同名模板已存在，覆盖需在末尾传入 true" }
        val key = device.frameIdentity()
        val data = device.readFrame { image ->
            val area = area(image, args, 1, end == 5)
            // Store logical dimensions so a subsequent findImage scales the template exactly once.
            val width = area.logical.width()
            val height = area.logical.height()
            require(width in 1..8192 && height in 1..8192 && width.toLong() * height <= 4_000_000) {
                "模板边长不得超过 8192，面积不得超过 400 万像素，请缩小保存区域"
            }
            val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                Canvas(output).drawBitmap(image, area.physical, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
                filter.render(output, check)
                val bytes = CappedPng()
                check(output.compress(Bitmap.CompressFormat.PNG, 100, bytes)) { "模板编码失败" }
                bytes.finish()
            } finally {
                output.recycle()
            }
        }
        check()
        check(key == device.frameIdentity()) { "保存期间目标窗口或屏幕已改变" }
        Spy.saveImage(name, data, overwrite == true)
        return JSONArray().put(true)
    }

    /** Stop allocating after the library size limit. Bitmap.compress may swallow stream exceptions. */
    private class CappedPng : ByteArrayOutputStream() {
        private var overflow = false
        override fun write(value: Int) {
            if (size() >= 2 * 1024 * 1024) overflow = true
            if (!overflow) super.write(value)
        }
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (length > 2 * 1024 * 1024 - size()) overflow = true
            if (!overflow) super.write(buffer, offset, length)
        }
        fun finish(): ByteArray {
            require(!overflow) { "模板超过 2 MiB，请缩小保存区域" }
            return toByteArray()
        }
    }

    private fun Bitmap.pixels(rect: Rect): Pixels {
        val buffer = IntArray(rect.width() * rect.height())
        getPixels(buffer, 0, rect.width(), rect.left, rect.top, rect.width(), rect.height())
        return Pixels(rect.width(), rect.height(), buffer)
    }

    private fun decode(name: String): Bitmap {
        val file = Spy.image(name)
        require(file.isFile) { "未找到模板 $name" }
        return file.inputStream().use { input ->
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFileDescriptor(input.fd, null, info)
            require(info.outWidth > 0 && info.outHeight > 0 && info.outWidth.toLong() * info.outHeight <= 4_000_000) {
                "模板无法解码或超过 400 万像素"
            }
            BitmapFactory.decodeFileDescriptor(input.fd) ?: error("无法解码模板 $name")
        }
    }

    private fun resized(bitmap: Bitmap, w: Int, h: Int): Pixels {
        require(w.toLong() * h <= 4_000_000) { "缩放后模板超过 400 万像素" }
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        try {
            return scaled.pixels(Rect(0, 0, w, h))
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun template(name: String, x: Axis, y: Axis, frame: Pixels): Pixels? {
        val bitmap = decode(name)
        try {
            if (bitmap.width > x.logical || bitmap.height > y.logical) return null
            val w = maxOf(1, x.delta(bitmap.width))
            val h = maxOf(1, y.delta(bitmap.height))
            if (w > frame.width || h > frame.height) return null
            return resized(bitmap, w, h)
        } finally {
            bitmap.recycle()
        }
    }
}
