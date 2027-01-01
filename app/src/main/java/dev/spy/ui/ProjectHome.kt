package dev.spy.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import dev.spy.BuildConfig
import dev.spy.R
import dev.spy.Spy

/** Launcher for a packaged project. Opening the app never starts a script. */
internal fun MainActivity.projectHome(): View {
    val list = column().apply { pad(20, 22) }
    val header = list.put(row())
    header.put(ImageView(this).apply { setImageResource(R.drawable.ic_spy) }, 48, 48)
    val heading = header.put(column(), 0, weight = 1f, start = 12)
    heading.put(label(getString(R.string.app_name), 22, tones.ink, true))
    heading.put(label(BuildConfig.VERSION_NAME, 13, tones.muted), top = 3)

    val panel = list.put(column().apply {
        pad(20, 22)
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xff142c46.toInt(), 0xff125054.toInt())).apply {
            cornerRadius = dp(20).toFloat()
        }
    }, top = 24)
    val status = panel.put(label("", 14, 0xff8ff7dd.toInt(), true))
    val description = assets.open("project/description.txt").bufferedReader().use { it.readText() }
    panel.put(label(description, 17, Color.WHITE).apply { setLineSpacing(dp(4).toFloat(), 1f) }, top = 12)
    val run = panel.put(button("运行", Icon.PLAY, 0xff0d3839.toInt(), 0xff68e3cc.toInt()) {
        runSelected()
    }, top = 24)
    val controls = list.put(card().apply { pad(16, 4) }, top = 20)
    fun option(icon: Icon, title: String, click: () -> Unit) = controls.put(row().apply {
        pad(2, 16)
        put(mark(icon, tones.accent, 21), 26, 26)
        put(label(title, 15, tones.ink, true), 0, weight = 1f, start = 10)
        put(mark(Icon.CHEVRON, tones.muted, 17), 22, 22)
        action { guard(click) }
    })
    option(Icon.CLOCK, "定时任务") { scheduleDialog() }
    controls.rule()
    option(Icon.CONSOLE, "查看日志") { navigate(Tab.LOGS) }
    controls.rule()
    option(Icon.TOOLS, "权限与设置") { navigate(Tab.TOOLS) }
    list.put(label(packageName, 12, tones.muted).apply { gravity = Gravity.CENTER }, top = 22)
    tick = {
        status.text = when (Spy.state) {
            "paused" -> "已暂停"
            "stopping" -> "正在停止"
            "running" -> "正在运行"
            else -> "准备就绪"
        }
        run.text = if (Spy.state == "idle") "运行" else "查看运行"
    }
    return scroll(list)
}
