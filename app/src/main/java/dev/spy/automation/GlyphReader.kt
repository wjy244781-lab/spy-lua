package dev.spy.automation

internal class Glyph(val text: String, rows: List<String>) {
    val width = rows.firstOrNull()?.length ?: 0
    val height = rows.size
    val bits: LongArray
    val mask: LongArray
    val enabled: Int
    val minority: Int
    val order: IntArray

    init {
        require(text.length in 1..32 && text.none { it.isISOControl() }) { "点阵标签须为 1～32 个可打印字符" }
        require(width in 1..64 && height in 1..64 && rows.all { it.length == width }) { "点阵须为等宽行，宽高均为 1～64" }
        bits = LongArray(height)
        mask = LongArray(height)
        for ((y, row) in rows.withIndex()) for ((x, bit) in row.withIndex()) {
            require(bit in "01?") { "点阵只能使用 0、1 和 ?" }
            if (bit == '1') bits[y] = bits[y] or (1L shl x)
            if (bit != '?') mask[y] = mask[y] or (1L shl x)
        }
        enabled = mask.sumOf { it.countOneBits() }
        val ink = bits.sumOf { it.countOneBits() }
        minority = minOf(ink, enabled - ink)
        require(minority > 0) { "点阵至少需要一个前景点和一个背景点" }
        // Check high-contrast rows first to reject flat screen regions quickly.
        order = rows.indices.filter { mask[it] != 0L }.sortedByDescending {
            minOf(bits[it].countOneBits(), (mask[it] xor bits[it]).countOneBits())
        }.toIntArray()
    }
}

internal data class GlyphHit(val glyph: Glyph, val x: Int, val y: Int, val errors: Int) {
    val right get() = x + glyph.width
    val bottom get() = y + glyph.height
    val score get() = 1.0 - errors.toDouble() / glyph.enabled
}

internal data class GlyphResult(val text: String, val hits: List<GlyphHit>, val more: Boolean)

internal class GlyphReader(
    frame: Pixels, color: Int?, tolerance: Int, threshold: Int, invert: Boolean,
    private val check: () -> Unit
) {
    private val width = frame.width
    private val height = frame.height
    private val samples: LongArray

    init {
        require(frame.data.size <= 1_500_000) { "点阵区域最多 150 万像素" }
        samples = LongArray(frame.data.size)
        if (color == null) PixelFilter("binary", threshold, invert = invert).apply(frame, check)
        for (y in 0 until height) {
            if (y and 15 == 0) check()
            // Each entry encodes up to 64 consecutive pixels, low bit on the left.
            var strip = 0L
            for (x in width - 1 downTo 0) {
                val i = y * width + x
                val ink = if (color == null) frame.data[i] and 255 == 0 else
                    Pixels.near(frame.data[i], color, tolerance) xor invert
                strip = (strip shl 1) or if (ink) 1L else 0L
                samples[i] = strip
            }
        }
    }

    fun rows(): List<String> {
        require(width <= 64 && height <= 64) { "采集区域宽高均不得超过 64 个实际像素" }
        return List(height) { y ->
            buildString { for (x in 0 until width) append(if (samples[y * width + x] and 1L != 0L) '1' else '0') }
        }
    }

    fun read(dictionary: List<Glyph>, maxErrors: Int, limit: Int): GlyphResult {
        require(dictionary.size in 1..64 && maxErrors in 0..64 && limit in 1..256) { "字库、误差或条数超限" }
        require(dictionary.all { maxErrors < it.minority }) { "误差须小于每个点阵中的前景点数和背景点数" }
        val candidates = ArrayList<GlyphHit>()
        var work = 0
        for (glyph in dictionary) {
            check()
            if (glyph.width > width || glyph.height > height) continue
            for (y in 0..height - glyph.height) {
                next@ for (x in 0..width - glyph.width) {
                    var errors = 0
                    val base = y * width + x
                    for (dy in glyph.order) {
                        if (++work and 0x7fff == 0) {
                            check()
                            require(work < 50_000_000) { "点阵计算量过大，请缩小区域或精简字库" }
                        }
                        errors += ((samples[base + dy * width] xor glyph.bits[dy]) and glyph.mask[dy]).countOneBits()
                        if (errors > maxErrors) continue@next
                    }
                    require(candidates.size < 8192) { "点阵候选过多，请缩小区域或提高匹配要求" }
                    candidates.add(GlyphHit(glyph, x, y, errors))
                }
            }
        }
        check()
        // Exact matches win against adjacent shifted windows, then prefer more evidence.
        candidates.sortWith(compareByDescending<GlyphHit> { it.score }.thenByDescending { it.glyph.enabled })
        val occupied = BooleanArray(samples.size)
        val selected = ArrayList<GlyphHit>()
        next@ for ((index, hit) in candidates.withIndex()) {
            if (index and 63 == 0) check()
            for (y in hit.y until hit.bottom) for (x in hit.x until hit.right) {
                if (occupied[y * width + x]) continue@next
            }
            for (y in hit.y until hit.bottom) occupied.fill(true, y * width + hit.x, y * width + hit.right)
            selected.add(hit)
        }
        selected.sortWith(compareBy<GlyphHit> { it.y }.thenBy { it.x })
        val text = StringBuilder()
        val hits = ArrayList<GlyphHit>()
        var start = 0
        while (start < selected.size && hits.size < limit) {
            val line = selected[start]
            var end = start + 1
            while (end < selected.size && selected[end].y <= line.y + line.glyph.height / 2) end++
            if (start != 0) text.append('\n')
            for (hit in selected.subList(start, end).sortedBy { it.x }) {
                if (hits.size == limit) break
                hits.add(hit)
                text.append(hit.glyph.text)
            }
            start = end
        }
        check()
        return GlyphResult(text.toString(), hits, selected.size > limit)
    }
}
