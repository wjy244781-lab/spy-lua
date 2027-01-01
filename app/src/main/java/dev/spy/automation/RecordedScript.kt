package dev.spy.automation

import kotlin.math.abs

internal data class TimedTrack(val start: Long, val duration: Long, val points: List<Point>) {
    init {
        require(start in 0L..9999L && duration in 1L..(10000L - start)) { "单次手势含延时须在 10 秒以内" }
        require(points.size in 1..256) { "轨迹应包含 1 至 256 个点" }
    }
}

/** A pointer ID can be reused as soon as one finger lifts. Keep each contact separately. */
internal class TouchSequence(private val step: Int, private val limit: Int) {
    private class Contact(val start: Long) {
        val points = mutableListOf<Point>()
        var duration = 0L
    }
    private val strokes = mutableListOf<Contact>()
    private val active = mutableMapOf<Int, Contact>()
    fun down(id: Int, at: Long) {
        require(id !in active && strokes.size < limit) { "单次手势的轨迹数超限" }
        val finger = Contact(at)
        strokes.add(finger)
        active[id] = finger
    }
    fun sample(id: Int, point: Point, liftedAt: Long? = null) {
        val finger = requireNotNull(active[id]) { "手势已丢失" }
        val points = finger.points
        val prev = points.lastOrNull()
        if (prev == null || abs(prev.x - point.x) + abs(prev.y - point.y) >= step ||
            liftedAt != null && points.size > 1 && prev != point) {
            if (points.size == 64) {
                val reduced = points.filterIndexed { i, _ -> i % 2 == 0 }
                points.clear()
                points.addAll(reduced)
            }
            points += point
        }
        if (liftedAt != null) {
            finger.duration = (liftedAt - finger.start).coerceAtLeast(1)
            active.remove(id)
        }
    }
    fun finish(): List<TimedTrack> {
        require(strokes.isNotEmpty() && active.isEmpty()) { "手势尚未结束" }
        return strokes.map {
            val tap = strokes.size == 1 && it.points.size == 1 && it.duration < 450
            TimedTrack(it.start, if (tap) 60 else it.duration, it.points.toList())
        }
    }
}

/** Only touch coordinates and relative timing enter the script. No UI labels, typed text or screenshots. */
internal class RecordedScript(private val target: String, private val width: Int, private val height: Int) {
    private val actions = mutableListOf<String>()
    private var coordinates = 0
    val size get() = actions.size
    init {
        require(target.length <= 255 && target.matches(Regex("[A-Za-z][A-Za-z0-9_.]*")) &&
            width in 1..65535 && height in 1..65535)
    }
    fun add(track: List<Point>, duration: Long, gap: Long) {
        append(listOf(TimedTrack(0L, duration, track)), gap)
    }

    // 12,000 coordinates of at most 14 bytes, plus 1,000 track headers and 100 action lines.
    fun fits(tracks: List<TimedTrack>) = size < 100 && tracks.size in 1..10 &&
        coordinates + tracks.sumOf { it.points.size } <= 12000 &&
        tracks.all { t -> t.points.size <= 64 && t.points.all { it.x in 0 until width && it.y in 0 until height } }

    fun append(tracks: List<TimedTrack>, gap: Long) {
        require(fits(tracks))
        val (_, duration, track) = tracks.first()
        val pos = track.first()
        val action = when {
            tracks.size > 1 || tracks.first().start != 0L -> tracks.joinToString(",", "gestureTracks({", "})") { t ->
                val points = t.points.joinToString(",") { "{${it.x},${it.y}}" }
                "{${t.start},${t.duration},{$points}}"
            }
            track.size > 1 -> "gesture({" + track.joinToString(",") { "{${it.x},${it.y}}" } + "}, $duration)"
            duration >= 450 -> "longPress(${pos.x}, ${pos.y}, $duration)"
            else -> "tap(${pos.x}, ${pos.y})"
        }
        coordinates += tracks.sumOf { it.points.size }
        val wait = if (size > 0) "sleep(${gap.coerceIn(120, 30000)})\n" else ""
        actions += wait + "checkTarget()\nassert($action, \"第 ${size + 1} 步未完成\")\n"
    }

    fun source(): String = """
        -- 手势录制 · 请检查操作和页面状态。运行后有 3 秒切到目标页面。
        local target = "$target"
        local function checkTarget()
            assert(currentPackage() == target, "目标应用不在前台，停止回放")
            local width, height = getScreenSize()
            assert(width == $width and height == $height, "屏幕尺寸已改变，请重新录制")
        end
        sleep(3000)
    """.trimIndent() + "\n" + actions.joinToString("")
}
