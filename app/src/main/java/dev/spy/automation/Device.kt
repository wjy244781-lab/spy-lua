package dev.spy.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import org.json.JSONArray
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** One worker-thread instance per Lua run or Studio inspection request. */
class Device(
    private val service: AutomationService,
    private val target: String,
    private val check: () -> Unit,
) {
    private val access = WindowAccess(service, target, check)
    private val displayManager = requireNotNull(service.getSystemService(DisplayManager::class.java))
    private val frames = ScreenFrames(::liveScreenshot, ::frameIdentity, Bitmap::recycle)
    private val visual = VisualCommands(this, check)
    private var logicalWidth: Int? = null
    private var logicalHeight: Int? = null

    internal fun horizontal(width: Int) = Axis(logicalWidth ?: width, width)
    internal fun vertical(height: Int) = Axis(logicalHeight ?: height, height)

    fun toScriptX(px: Int, width: Int) = horizontal(width).toLogical(px)
    fun toScriptY(py: Int, height: Int) = vertical(height).toLogical(py)
    fun toScreenX(x: Int, width: Int) = horizontal(width).toPhysical(x)
    fun toScreenY(y: Int, height: Int) = vertical(height).toPhysical(y)

    @Suppress("DEPRECATION") // Must match physical screenshot pixels, not the foreground Activity bounds.
    private fun displayBounds(): Rect {
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: error("无法获取主屏幕")
        val size = android.graphics.Point()
        display.getRealSize(size)
        return Rect(0, 0, size.x, size.y)
    }

    private fun ready() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "设备操作必须在后台线程执行" }
        try {
            check()
            access.requireUnlocked()
        } catch (e: Exception) {
            frames.invalidate()
            throw e
        }
    }

    internal data class FrameIdentity(
        val bounds: Rect, val rotation: Int, val scope: Scope?, val window: Int?, val pkg: String?,
    )

    internal fun frameIdentity(): FrameIdentity {
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: error("无法获取主屏幕")
        val scope = access.scope()
        val root = if (scope == null) service.rootInActiveWindow else null
        val window = scope?.id ?: root?.windowId ?: service.windows.firstOrNull { it.isActive }?.id
        return FrameIdentity(displayBounds(), display.rotation, scope, window, root?.packageName?.toString())
    }

    internal fun keepScreen(enabled: Boolean) = frames.keep(enabled)
    internal fun <T> readFrame(block: (Bitmap) -> T): T = frames.read(block)
    fun close() = frames.close()

    internal fun liveScreenshot(): Bitmap {
        ready()
        return service.captures.capture(access, ::displayBounds, check)
    }

    /** The caller owns and must recycle the full-resolution, software-backed bitmap. */
    fun screenshot(): Bitmap {
        ready()
        return frames.owned { it.copy(Bitmap.Config.ARGB_8888, false) ?: error("无法复制固定帧") }
    }

    fun nodes(): JSONArray {
        ready()
        return access.inspect()
    }

    fun call(op: String, args: JSONArray): JSONArray {
        ready()
        if (op.startsWith("widget.")) {
            val bounds = displayBounds()
            return Widgets(access, horizontal(bounds.width()), vertical(bounds.height()), check).call(op, args) { point, id ->
                dispatch(listOf(point to point), 60L, bounds, id)
            }
        }
        val result = when (op) {
            "currentPackage" -> access.activePackage()
            "runApp" -> launch(args.string(0))
            "home", "back", "recents" -> {
                val action = when (op) {
                    "home" -> AccessibilityService.GLOBAL_ACTION_HOME
                    "back" -> AccessibilityService.GLOBAL_ACTION_BACK
                    else -> AccessibilityService.GLOBAL_ACTION_RECENTS
                }
                access.requireActive()
                service.performGlobalAction(action)
            }
            "tap", "longPress", "swipe", "multitouch" -> gesture(op, args)
            "gestureTracks" -> {
                require(args.length() == 1) { "请提供一个轨迹数组" }
                val bounds = displayBounds()
                val x = horizontal(bounds.width())
                val y = vertical(bounds.height())
                val rows = args.getJSONArray(0)
                require(rows.length() in 1..minOf(10, GestureDescription.getMaxStrokeCount())) { "轨迹数量超过手机支持范围" }
                val paths = List(rows.length()) { i ->
                    val row = rows.getJSONArray(i)
                    require(row.length() == 3) { "请提供起始时间、持续时长和坐标点数组" }
                    val points = row.getJSONArray(2)
                    require(points.length() in 1..256) { "每条轨迹支持 1 至 256 个点" }
                    TimedTrack(row.integer(0).toLong(), row.integer(1).toLong(), List(points.length()) { j ->
                        val p = points.getJSONArray(j)
                        require(p.length() == 2) { "轨迹点须为两个坐标" }
                        Point(x.pixel(p.integer(0)), y.pixel(p.integer(1)))
                    })
                }
                dispatchTimed(paths, bounds)
            }
            "gesture" -> {
                val points = args.getJSONArray(0)
                val bounds = displayBounds()
                val x = horizontal(bounds.width())
                val y = vertical(bounds.height())
                require(points.length() in 2..256) { "轨迹需要 2 至 256 个点" }
                val track = List(points.length()) { i ->
                    val p = points.getJSONArray(i)
                    require(p.length() == 2) { "轨迹点须为两个坐标" }
                    Point(x.pixel(p.integer(0)), y.pixel(p.integer(1)))
                }
                dispatchTracks(listOf(track), args.integer(1, 450).toLong(), bounds)
            }
            "inputText" -> access.input(args.string(0))
            "existsText", "existsId", "existsDesc" -> access.find(op.removePrefix("exists"), args.string(0)) != null
            "clickText", "clickId", "clickDesc" -> {
                val node = access.find(op.removePrefix("click"), args.string(0))
                node != null && access.click(node) { center, window ->
                    dispatch(listOf(center to center), 60L, displayBounds(), window)
                }
            }
            "waitText", "waitId", "waitDesc" ->
                awaitNode(op.removePrefix("wait"), args.string(0), args.integer(1, 5000))
            "getScreenSize" -> {
                val bounds = displayBounds()
                return JSONArray().put(logicalWidth ?: bounds.width()).put(logicalHeight ?: bounds.height())
            }
            "setScreenSize" -> {
                val width = args.integer(0)
                val height = args.integer(1)
                require(width in 1..65535 && height in 1..65535) { "屏幕尺寸须为 1 至 65535" }
                logicalWidth = width
                logicalHeight = height
                true
            }
            "captureGlyph", "readGlyphs", "findImageEx", "findMultiColorEx", "saveFilteredScreen", "imageStats",
            "keepScreen", "saveScreen", "getColorRGB", "getColors",
            "getColor", "getPixel", "compareColor", "findColor", "findMultiColor", "findImage",
            "findAllColor", "findAllMultiColor", "findAllImage", "countColor", "countMultiColor", "countImage" ->
                return visual.call(op, args)
            "ocr", "ocrEx", "clickOcr" -> {
                val window = service.rootInActiveWindow?.windowId
                val ocr = Ocr(this, check)
                return ocr.call(op, args) { point, bounds ->
                    if (window == null) false else dispatch(listOf(point to point), 60L, bounds, window)
                }
            }
            else -> error("不支持的设备操作 $op")
        }
        return JSONArray().put(result)
    }

    private fun launch(pkg: String): Boolean {
        require(pkg.length <= 255 && pkg.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)*"))) {
            "应用包名无效"
        }
        require(target.isEmpty() || target == pkg) { "禁止打开目标范围外的应用" }
        val intent = service.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        check()
        access.requireUnlocked()
        return try {
            service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun awaitNode(kind: String, query: String, timeout: Int): Boolean {
        require(timeout in 0..3_600_000) { "等待时间须为 0 至 3600000 毫秒" }
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (true) {
            check()
            if (access.find(kind, query) != null) return true
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) return false
            Thread.sleep(minOf(120L, remaining))
        }
    }

    private fun gesture(op: String, args: JSONArray): Boolean {
        val bounds = displayBounds()
        val x = horizontal(bounds.width())
        val y = vertical(bounds.height())
        fun point(a: JSONArray, start: Int) = Point(x.pixel(a.integer(start)), y.pixel(a.integer(start + 1)))
        val strokes = ArrayList<Pair<Point, Point>>()
        val ms = when (op) {
            "multitouch" -> {
                val tracks = args.getJSONArray(0)
                require(tracks.length() in 1..GestureDescription.getMaxStrokeCount()) { "手势数量超过设备支持范围" }
                for (i in 0 until tracks.length()) {
                    val track = tracks.getJSONArray(i)
                    require(track.length() == 4) { "手势须由四个坐标组成" }
                    strokes += point(track, 0) to point(track, 2)
                }
                args.integer(1, 350)
            }
            "swipe" -> {
                strokes += point(args, 0) to point(args, 2)
                args.integer(4, 350)
            }
            else -> {
                val tap = point(args, 0)
                strokes += tap to tap
                if (op == "tap") 60 else args.integer(2, 800)
            }
        }
        require(ms in 1..10_000) { "手势时长须为 1 至 10000 毫秒" }
        return dispatch(strokes, ms.toLong(), bounds)
    }

    private fun dispatch(
        strokes: List<Pair<Point, Point>>,
        ms: Long,
        bounds: Rect,
        window: Int? = null,
    ) = dispatchTracks(strokes.map { listOf(it.first, it.second) }, ms, bounds, window)

    private fun dispatchTracks(
        tracks: List<List<Point>>,
        ms: Long,
        bounds: Rect,
        window: Int? = null,
    ) = dispatchTimed(tracks.map { TimedTrack(0L, ms, it) }, bounds, window)

    internal fun dispatchTimed(
        tracks: List<TimedTrack>,
        bounds: Rect,
        window: Int? = null,
    ): Boolean {
        require(tracks.size in 1..GestureDescription.getMaxStrokeCount()) { "轨迹数量超过手机支持范围" }
        val ms = tracks.maxOf { it.start + it.duration }
        ready()
        check()
        val scope = access.scope(window)
        val builder = GestureDescription.Builder()
        for ((start, duration, track) in tracks) {
            var prev = track.first()
            val path = Path().apply { moveTo(prev.x.toFloat(), prev.y.toFloat()) }
            for (p in track) {
                if (!bounds.contains(p.x, p.y)) return false
                scope?.requireInside(prev, p)
                if (p != prev) path.lineTo(p.x.toFloat(), p.y.toFloat())
                prev = p
            }
            builder.addStroke(GestureDescription.StrokeDescription(path, start, duration))
        }
        val done = CountDownLatch(1)
        var completed = false
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                completed = true
                done.countDown()
            }
            override fun onCancelled(gestureDescription: GestureDescription) = done.countDown()
        }
        check()
        if (bounds != displayBounds() || scope != access.scope(window)) return false
        if (!service.dispatchGesture(builder.build(), callback, null)) return false
        val deadline = SystemClock.elapsedRealtime() + ms + 2000
        while (!done.await(70, TimeUnit.MILLISECONDS)) {
            check()
            if (SystemClock.elapsedRealtime() > deadline && done.count != 0L) return false
        }
        return completed
    }
}

internal fun JSONArray.integer(i: Int, default: Int? = null): Int {
    if (i >= length() && default != null) return default
    val value = (opt(i) as? Number)?.toDouble()
    require(value != null && value >= Int.MIN_VALUE && value <= Int.MAX_VALUE) { "第 ${i + 1} 个参数须为有效数值" }
    return value.roundToInt()
}

internal fun JSONArray.string(i: Int): String =
    opt(i) as? String ?: throw IllegalArgumentException("第 ${i + 1} 个参数须为字符串")
