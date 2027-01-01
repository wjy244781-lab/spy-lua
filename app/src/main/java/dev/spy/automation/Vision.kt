package dev.spy.automation

import kotlin.math.abs
import kotlin.math.floor

internal enum class ScanOrder(private val reverseX: Boolean, private val reverseY: Boolean) {
    TOP_LEFT(false, false), TOP_RIGHT(true, false), BOTTOM_LEFT(false, true), BOTTOM_RIGHT(true, true);
    fun columns(range: IntRange): IntProgression = if (reverseX) range.reversed() else range
    fun rows(range: IntRange): IntProgression = if (reverseY) range.reversed() else range
}

/** A zero limit counts the complete region without allocating a point per match. */
internal class Matches(private val stopAfter: Int) {
    init {
        require(stopAfter in 0..1001)
    }
    private val found = ArrayList<Point>()
    val points: List<Point> get() = found
    var count: Int = 0
        private set

    fun accept(x: Int, y: Int): Boolean {
        count++
        if (stopAfter == 0) return false
        found.add(Point(x, y))
        return count >= stopAfter
    }
}

/** Owned, row-major ARGB scratch buffer. No Android dependency. */
internal class Pixels(val width: Int, val height: Int, val data: IntArray) {
    init {
        require(width > 0 && height > 0 && width.toLong() * height == data.size.toLong())
    }

    companion object {
        /** Similarity 1.0 or 100 requires an exact match. Alpha is not part of RGB distance. */
        fun tolerance(similarity: Double): Int {
            require(similarity in 0.0..100.0) { "相似度应为 0 至 1 的小数，或 2 至 100 的百分数" }
            val fraction = if (similarity > 1) similarity / 100 else similarity
            return floor((1 - fraction) * 255 + 1e-8).toInt()
        }

        fun near(a: Int, b: Int, tolerance: Int): Boolean =
            abs((a and 255) - (b and 255)) <= tolerance &&
                abs(((a ushr 8) and 255) - ((b ushr 8) and 255)) <= tolerance &&
                abs(((a ushr 16) and 255) - ((b ushr 16) and 255)) <= tolerance

        private fun channels(a: Int, b: Int, deviation: Int): Boolean =
            abs((a and 255) - (b and 255)) <= (deviation and 255) &&
                abs(((a ushr 8) and 255) - ((b ushr 8) and 255)) <= ((deviation ushr 8) and 255) &&
                abs(((a ushr 16) and 255) - ((b ushr 16) and 255)) <= (deviation ushr 16)
    }

    /** All offsets must fall inside the search region, including negative offsets. */
    fun findColor(
        rgb: Int,
        tolerance: Int,
        offsets: List<ColorOffset>,
        check: () -> Unit,
    ): Point? = colorMatches(rgb, tolerance, offsets, 1, check = check).points.firstOrNull()

    fun colorMatches(
        rgb: Int,
        tolerance: Int,
        offsets: List<ColorOffset>,
        stopAfter: Int,
        order: ScanOrder = ScanOrder.TOP_LEFT,
        deviation: Int? = null,
        check: () -> Unit,
    ): Matches {
        check()
        val result = Matches(stopAfter)
        var left = 0
        var top = 0
        var right = width
        var bottom = height
        for ((dx, dy) in offsets) {
            if (dx !in -width..width || dy !in -height..height) return result
            left = maxOf(left, -dx)
            top = maxOf(top, -dy)
            right = minOf(right, width - dx)
            bottom = minOf(bottom, height - dy)
        }
        val relative = IntArray(offsets.size) { offsets[it].dy * width + offsets[it].dx }
        val main = deviation ?: (tolerance * 0x010101)
        val limits = IntArray(offsets.size) { offsets[it].deviation ?: (tolerance * 0x010101) }
        val columns = order.columns(left until right)
        var comparisons = 0
        for (y in order.rows(top until bottom)) {
            if (y and 7 == 0) check()
            val row = y * width
            candidate@ for (x in columns) {
                val index = row + x
                if (!channels(data[index], rgb, main)) continue
                for (i in relative.indices) {
                    if (++comparisons and 0xffff == 0) {
                        check()
                        require(comparisons < 250_000_000) { "多点候选过多，请缩小查找区域或提高相似度" }
                    }
                    if (!channels(data[index + relative[i]], offsets[i].rgb, limits[i])) continue@candidate
                }
                if (result.accept(x, y)) return result
            }
        }
        return result
    }

    /**
     * Search in scan order, comparing every opaque template pixel before accepting a match.
     * The least frequent quantized colour and a contrasting pixel reject flat backgrounds
     * cheaply. Anchors use exactly the same tolerance as the final comparison.
     */
    fun findImage(template: Pixels, tolerance: Int, check: () -> Unit): Point? =
        imageMatches(template, tolerance, 1, check = check).points.firstOrNull()

    fun imageMatches(template: Pixels, tolerance: Int, stopAfter: Int,
                     order: ScanOrder = ScanOrder.TOP_LEFT, check: () -> Unit): Matches {
        check()
        val result = Matches(stopAfter)
        val tw = template.width
        val th = template.height
        if (tw > width || th > height) return result
        val pattern = template.data
        val anchors = template.anchors(check)
        val indices = IntArray(anchors.size) { anchors[it] / tw * width + anchors[it] % tw }
        var comparisons = 0L
        val columns = order.columns(0..width - tw)
        for (y in order.rows(0..height - th)) {
            if (y and 7 == 0) check()
            candidate@ for (x in columns) {
                val index = y * width + x
                for (i in anchors.indices) {
                    if (!near(data[index + indices[i]], pattern[anchors[i]], tolerance)) continue@candidate
                }
                var pos = 0
                for (dy in 0 until th) {
                    val row = index + dy * width
                    for (dx in 0 until tw) {
                        if (++comparisons and 0xffffL == 0L) {
                            check()
                            require(comparisons < 250_000_000L) { "匹配候选过多，请缩小查找区域或提高相似度" }
                        }
                        val pixel = pattern[pos++]
                        if (pixel < 0 && !near(data[row + dx], pixel, tolerance)) continue@candidate
                    }
                }
                if (result.accept(x + tw / 2, y + th / 2)) return result
            }
        }
        return result
    }

    private fun anchors(check: () -> Unit): IntArray {
        val counts = IntArray(4096)
        fun bucket(rgb: Int) = ((rgb ushr 12) and 0xf00) or
            ((rgb ushr 8) and 0xf0) or ((rgb ushr 4) and 0xf)
        var first = -1
        var last = -1
        for (index in data.indices) {
            if (index and 0xffff == 0) check()
            // ARGB values are negative iff alpha >= 128. Lower alpha masks a pixel.
            val pixel = data[index]
            if (pixel >= 0) continue
            if (first < 0) first = index
            counts[bucket(pixel)]++
            last = index
        }
        require(first >= 0) { "模板完全透明，无法匹配" }
        var rare = first
        var common = first
        for (index in first..last) {
            if (index and 0xffff == 0) check()
            if (data[index] >= 0) continue
            val count = counts[bucket(data[index])]
            if (count < counts[bucket(data[rare])]) rare = index
            if (count > counts[bucket(data[common])]) common = index
        }
        return intArrayOf(rare, common, first, last)
    }
}
