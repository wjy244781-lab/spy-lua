package dev.spy.automation

import kotlin.math.sqrt

internal class PixelStats {
    private val bins = IntArray(256)
    private var total = 0
    private var sum = 0L
    private var squares = 0L
    private var red = 0L
    private var green = 0L
    private var blue = 0L
    val mean get() = sum.toDouble() / total
    val deviation get() = sqrt((squares.toDouble() / total - mean * mean).coerceAtLeast(0.0))
    val meanR get() = red.toDouble() / total
    val meanG get() = green.toDouble() / total
    val meanB get() = blue.toDouble() / total
    val min get() = bins.indexOfFirst { it > 0 }
    val max get() = bins.indexOfLast { it > 0 }

    // Otsu's maximum between-class variance. Ties keep the lowest separating threshold.
    fun threshold(): Int {
        var score = -1.0
        var split = 127
        var count = 0
        var weight = 0L
        for (v in 0..254) {
            count += bins[v]
            weight += bins[v].toLong() * v
            if (count == 0 || count == total) continue
            val diff = weight.toDouble() / count - (sum - weight).toDouble() / (total - count)
            val candidate = diff * diff * count * (total - count)
            if (candidate > score) {
                score = candidate
                split = v
            }
        }
        return split
    }

    fun collect(pixels: Pixels, check: () -> Unit): PixelStats {
        for (i in pixels.data.indices) {
            if (i and 0xffff == 0) check()
            val p = pixels.data[i]
            if (p >= 0) continue // Ignore masked template pixels.
            val v = luminance(p)
            bins[v]++
            sum += v
            squares += v * v
            red += p ushr 16 and 255
            green += p ushr 8 and 255
            blue += p and 255
            total++
        }
        require(total > 0) { "区域完全透明，无有效像素" }
        return this
    }
}

private fun luminance(p: Int): Int =
    ((p ushr 16 and 255) * 299 + (p ushr 8 and 255) * 587 + (p and 255) * 114 + 500) / 1000

/** Filters only the caller's scratch buffer, never the retained screen. */
internal data class PixelFilter(
    val mode: String = "rgb",
    val threshold: Int = 127,
    val radius: Int = 8,
    val bias: Int = 6,
    val invert: Boolean = false,
) {
    init {
        require(mode in setOf("rgb", "gray", "binary", "otsu", "adaptive")) { "未知滤镜模式" }
        require(threshold in 0..255 && radius in 1..64 && bias in -64..64) { "二值化参数超出范围" }
    }

    val identity get() = mode == "rgb" && !invert

    fun apply(image: Pixels, check: () -> Unit) {
        if (identity) return
        if (mode == "adaptive") {
            adaptive(image, check)
            return
        }
        val cutoff = if (mode == "otsu") PixelStats().collect(image, check).threshold() else threshold
        val flip = if (invert) 0xffffff else 0
        for (i in image.data.indices) {
            if (i and 0xffff == 0) check()
            val p = image.data[i]
            val color = when (mode) {
                "rgb" -> p
                "gray" -> (p and -0x1000000) or (luminance(p) * 0x010101)
                else -> if (luminance(p) > cutoff) p or 0xffffff else p and -0x1000000
            }
            image.data[i] = color xor flip
        }
    }

    // Rolling sums keep this linear even with a large radius. Original luma is needed
    // while the oldest row leaves the window, so keep one byte per input pixel.
    private fun adaptive(image: Pixels, check: () -> Unit) {
        val w = image.width
        val h = image.height
        val data = image.data
        val gray = ByteArray(data.size) { i ->
            if (i and 0xffff == 0) check()
            luminance(data[i]).toByte()
        }
        val sums = IntArray(w)
        val counts = IntArray(w)
        fun row(y: Int, sign: Int) {
            if (y !in 0 until h) return
            for (x in 0 until w) {
                val i = y * w + x
                if (data[i] >= 0) continue
                sums[x] += sign * (gray[i].toInt() and 255)
                counts[x] += sign
            }
        }
        for (y in 0 until radius) row(y, 1)
        for (y in 0 until h) {
            if (y and 7 == 0) check()
            row(y - radius - 1, -1)
            row(y + radius, 1)
            var sum = 0
            var count = 0
            for (x in 0 until minOf(radius, w)) {
                sum += sums[x]
                count += counts[x]
            }
            for (x in 0 until w) {
                if (x > radius) {
                    sum -= sums[x - radius - 1]
                    count -= counts[x - radius - 1]
                }
                if (x + radius < w) {
                    sum += sums[x + radius]
                    count += counts[x + radius]
                }
                val i = y * w + x
                val bright = ((gray[i].toInt() and 255) + bias) * count > sum
                data[i] = if (bright != invert) data[i] or 0xffffff else data[i] and -0x1000000
            }
        }
    }
}
