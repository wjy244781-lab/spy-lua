package dev.spy

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.LinearLayout
import android.widget.TextView
import dev.spy.automation.AutomationService
import dev.spy.ui.MainActivity

internal class Controls(private val app: Application) {
    private val notices = app.getSystemService(NotificationManager::class.java)
    private val channel = "script_controls"
    private var box: LinearLayout? = null
    private var wm: WindowManager? = null
    private var x = 0
    private var y = 180

    init {
        notices.createNotificationChannel(NotificationChannel(channel, "运行控制", NotificationManager.IMPORTANCE_LOW))
    }

    fun update() {
        val active = Spy.state != "idle"
        val paired = Spy.pairCode.isNotEmpty()
        if ((active || paired || Spy.recording) && notices.areNotificationsEnabled()) {
            val stop = PendingIntent.getBroadcast(app, 2, Intent(app, TaskReceiver::class.java)
                .setAction(TaskReceiver.STOP), PendingIntent.FLAG_IMMUTABLE)
            val open = PendingIntent.getActivity(app, 3, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val title = if (Spy.recording) "Spy Lua · 手势录制" else if (active) Spy.name else "Spy Studio 已开启配对"
            val detail = when {
                Spy.recording -> "录制已准备或正在执行，点停止保存"
                Spy.state == "paused" -> "已暂停"
                paired -> "允许已配对电脑查看屏幕与运行脚本"
                else -> "脚本运行中"
            }
            val note = Notification.Builder(app, channel)
                .setSmallIcon(R.drawable.ic_run).setOngoing(true).setOnlyAlertOnce(true)
                .setContentTitle(title).setContentText(detail).setContentIntent(open)
                .addAction(Notification.Action.Builder(null, if (paired) "停止并断开" else "停止", stop).build())
                .build()
            runCatching { notices.notify(10, note) }
        } else notices.cancel(10)

        box?.let { runCatching { wm?.removeViewImmediate(it) } }
        box = null
        wm = null
        val service = AutomationService.current ?: return
        if (!active || !Spy.overlay) return
        runCatching { display(service) }.onFailure { Spy.log("无法显示悬浮窗，请在运行页停止") }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun display(service: AutomationService) {
        val manager = service.getSystemService(WindowManager::class.java)
        val dp = service.resources.displayMetrics.density
        val layout = LinearLayout(service).also {
            it.orientation = LinearLayout.HORIZONTAL
            it.background = GradientDrawable().apply { cornerRadius = 22 * dp; setColor(0xF01A2F44.toInt()) }
        }
        val params = WindowManager.LayoutParams(
            -2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = this@Controls.x; y = this@Controls.y }
        fun button(label: String, color: Int, action: () -> Unit) = TextView(service).apply {
            text = label
            textSize = 14f
            setTextColor(color)
            gravity = Gravity.CENTER
            minimumWidth = (48 * dp).toInt()
            minimumHeight = (46 * dp).toInt()
            setOnClickListener { action() }
            layout.addView(this)
        }
        val grip = button("⠿", 0xffb5cad8.toInt()) {}
        grip.contentDescription = "拖动悬浮窗"
        var dx = 0
        var dy = 0
        grip.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = x - e.rawX.toInt(); dy = y - e.rawY.toInt() }
                MotionEvent.ACTION_MOVE -> {
                    val bounds = manager.currentWindowMetrics.bounds
                    x = (e.rawX.toInt() + dx).coerceIn(0, (bounds.width() - layout.width).coerceAtLeast(0))
                    y = (e.rawY.toInt() + dy).coerceIn(0, (bounds.height() - layout.height).coerceAtLeast(0))
                    params.x = x
                    params.y = y
                    if (layout.isAttachedToWindow) manager.updateViewLayout(layout, params)
                }
            }
            true
        }
        val paused = Spy.state == "paused"
        button(if (paused) "继续" else "暂停", 0xff62e8ce.toInt()) { if (paused) Spy.resume() else Spy.pause() }
        button("停止", 0xffffada4.toInt()) { Spy.stop() }
        manager.addView(layout, params)
        wm = manager
        box = layout
    }
}
