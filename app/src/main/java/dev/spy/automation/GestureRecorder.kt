package dev.spy.automation

import android.annotation.SuppressLint
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.*
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.spy.Spy
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** A visible, opt-in layer collects one gesture at a time. It is removed before replay. */
internal object GestureRecorder {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Spy-Recorder") }
    fun prepare(service: AutomationService, target: String) {
        check(service.recorder == null && service === AutomationService.current && target.isNotBlank())
        Spy.setRecorder(true)
        try {
            service.recorder = Session(service, target)
            service.recorder!!.start()
        } catch (e: Exception) {
            finish()
            throw e
        }
    }

    fun finish() {
        val service = AutomationService.current
        val session = service?.recorder
        service?.recorder = null
        try { session?.close() } finally { Spy.setRecorder(false) }
    }

    internal class Session(val service: AutomationService, val target: String) {
        val manager = service.getSystemService(WindowManager::class.java)
        val main = Handler(Looper.getMainLooper())
        val density = service.resources.displayMetrics.density
        val bar = LinearLayout(service)
        val surface = View(service)
        val mode = TextView(service)
        val counter = TextView(service)
        val started = SystemClock.elapsedRealtime()
        val guard = service.getSystemService(KeyguardManager::class.java)
        val power = service.getSystemService(PowerManager::class.java)
        var script: RecordedScript? = null
        var frame: Rect? = null
        @Volatile var recording = false
        var sending = false
        var lastDispatch = 0L
        var firstAt = 0L
        var windowId = -1
        private var sequence: TouchSequence? = null
        @Volatile var closed = false

        fun dp(value: Int) = (density * value).roundToInt()
        fun message(text: String) = Toast.makeText(service, text, Toast.LENGTH_SHORT).show()
        @SuppressLint("RtlHardcoded") // MotionEvent.rawX and recorded pixel coordinates are left-relative.
        fun params(w: Int, h: Int) = WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.LEFT }

        fun button(view: TextView, label: String, color: Int, onTap: () -> Unit) {
            view.text = label
            view.gravity = Gravity.CENTER
            view.setTextColor(color)
            view.textSize = 14f
            view.setPadding(dp(10), 0, dp(10), 0)
            view.minimumHeight = dp(48)
            view.setOnClickListener { onTap() }
            bar.addView(view)
        }

        @SuppressLint("ClickableViewAccessibility")
        fun start() {
            val location = params(-2, -2).apply { x = dp(10); y = dp(54) }
            bar.background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xff162e46.toInt()) }
            button(counter, "⠿  0 步", Color.WHITE) {}
            var dx = 0
            var dy = 0
            counter.contentDescription = "拖动录制条"
            counter.setOnTouchListener { _, motion ->
                if (motion.actionMasked == MotionEvent.ACTION_DOWN) {
                    dx = location.x - motion.rawX.toInt()
                    dy = location.y - motion.rawY.toInt()
                } else if (motion.actionMasked == MotionEvent.ACTION_MOVE) {
                    val rect = manager.currentWindowMetrics.bounds
                    location.x = (motion.rawX.toInt() + dx).coerceIn(0, (rect.width() - bar.width).coerceAtLeast(0))
                    location.y = (motion.rawY.toInt() + dy).coerceIn(0, (rect.height() - bar.height - dp(64)).coerceAtLeast(0))
                    if (bar.isAttachedToWindow) manager.updateViewLayout(bar, location)
                }
                true
            }
            button(mode, "开始", 0xff62e8ce.toInt()) {
                if (recording) pause() else if (!sending) arm()
            }
            button(TextView(service), "完成", 0xffffbbb4.toInt()) { finish() }
            surface.background = GradientDrawable().apply {
                setColor(0x06ff3333)
                setStroke(dp(3), 0xffec5757.toInt())
            }
            surface.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            surface.visibility = View.GONE
            surface.setOnTouchListener { _, event -> touch(event); true }
            manager.addView(surface, params(-1, -1))
            manager.addView(bar, location)
            main.post(watch)
        }

        private fun targetWindow(): Int? {
            if (closed || !power.isInteractive || guard.isKeyguardLocked || service !== AutomationService.current) return null
            val node = service.rootInActiveWindow ?: return null
            return node.windowId.takeIf { node.packageName?.toString() == target }
        }

        private fun bounds() = Rect(manager.maximumWindowMetrics.bounds)
        private val watch = object : Runnable {
            override fun run() {
                if (closed) return
                if (!power.isInteractive || guard.isKeyguardLocked || SystemClock.elapsedRealtime() - started >= 600_000) {
                    finish()
                    return
                }
                if (recording && (targetWindow() == null || frame != bounds())) pause()
                main.postDelayed(this, 450)
            }
        }

        private fun arm() {
            if (closed) return
            if (targetWindow() == null) { pause(); message("请先进入 $target"); return }
            val size = bounds()
            if (frame != null && frame != size) { pause(); message("请恢复原屏幕方向或完成录制"); return }
            if (script == null) script = RecordedScript(target, size.width(), size.height())
            frame = size
            recording = true
            mode.text = "暂停"
            mode.setTextColor(0xffffa7a3.toInt())
            surface.visibility = View.VISIBLE
        }

        private fun pause() {
            recording = false
            sequence = null
            surface.visibility = View.GONE
            lastDispatch = 0L
            mode.text = "开始"
            mode.setTextColor(0xff62e8ce.toInt())
        }

        private fun touch(ev: MotionEvent) {
            if (!recording || sending) return
            val action = ev.actionMasked
            if (action == MotionEvent.ACTION_CANCEL ||
                (Build.VERSION.SDK_INT >= 33 && ev.flags and MotionEvent.FLAG_CANCELED != 0)) {
                sequence = null
                return
            }
            if (action == MotionEvent.ACTION_DOWN) {
                windowId = targetWindow() ?: run { pause(); return }
                firstAt = ev.eventTime
                sequence = TouchSequence(dp(4).coerceAtLeast(1), minOf(10, GestureDescription.getMaxStrokeCount()))
            }
            val current = sequence ?: return
            val at = ev.eventTime - firstAt
            if (at !in 0L..10000L) { pause(); message("手势超过 10 秒，已暂停"); return }
            try {
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                    current.down(ev.getPointerId(ev.actionIndex), at)
                }
                for (index in 0 until ev.pointerCount) {
                    val up = index == ev.actionIndex && (action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP)
                    val point = Point(ev.getRawX(index).roundToInt(), ev.getRawY(index).roundToInt())
                    current.sample(ev.getPointerId(index), point, if (up) at else null)
                }
                if (action != MotionEvent.ACTION_UP) return
                sequence = null
                if (windowId != targetWindow() || frame != bounds()) {
                    pause(); message("窗口已改变，已暂停"); return
                }
                val tracks = current.finish()
                if (tracks.any { t -> t.points.any { !requireNotNull(frame).contains(it.x, it.y) } }) {
                    pause(); message("手势超出屏幕，已暂停"); return
                }
                if (!requireNotNull(script).fits(tracks)) {
                    message("已达轨迹容量限制，本步未执行")
                    finish()
                    return
                }
                val gap = if (lastDispatch == 0L) 400L else firstAt - lastDispatch
                sending = true
                mode.text = "执行中"
                surface.visibility = View.GONE
                main.postDelayed({ send(tracks, gap) }, 80)
            } catch (e: IllegalArgumentException) {
                pause()
                message(e.message ?: "无法录制手势，已暂停")
            }
        }

        private fun send(tracks: List<TimedTrack>, gap: Long) {
            if (closed) return
            if (!recording || targetWindow() != windowId || bounds() != frame) {
                sending = false
                pause()
                return
            }
            val expected = windowId
            val rect = requireNotNull(frame)
            worker.execute {
                val device = Device(service, target) { check(!closed && recording) { "录制已停止" } }
                val result = runCatching { device.dispatchTimed(tracks, rect, expected) }
                device.close()
                main.post {
                    if (closed) return@post
                    sending = false
                    if (result.getOrNull() != true) {
                        pause()
                        message(result.exceptionOrNull()?.message ?: "动作未完成，已暂停")
                        return@post
                    }
                    val recordingScript = requireNotNull(script)
                    recordingScript.append(tracks, gap)
                    lastDispatch = SystemClock.uptimeMillis()
                    counter.text = service.getString(dev.spy.R.string.recorder_steps, recordingScript.size)
                    if (recordingScript.size >= 100) finish()
                    else if (recording) arm()
                }
            }
        }

        fun close() {
            closed = true
            main.removeCallbacksAndMessages(null)
            for (view in listOf(surface, bar)) runCatching { manager.removeViewImmediate(view) }
            val data = script?.takeIf { it.size > 0 } ?: return
            val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now())
            runCatching {
                val names = Spy.scripts()
                var file = "录制-$stamp.lua"
                var index = 2
                while (file in names) file = "录制-$stamp-${index++}.lua"
                Spy.save(file, data.source(), overwrite = false)
                Spy.log("已保存 ${data.size} 步 · $file")
                message("已保存到脚本库 · $file")
            }.onFailure { message("保存录制失败，请检查存储空间") }
        }
    }
}
