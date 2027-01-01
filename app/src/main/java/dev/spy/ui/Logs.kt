package dev.spy.ui

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import dev.spy.R
import dev.spy.Spy

private class Lines(private val activity: MainActivity) : BaseAdapter() {
    var entries: List<String> = emptyList()
    override fun getCount() = entries.size
    override fun getItem(position: Int) = entries[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, old: View?, parent: ViewGroup): View {
        val label = old as? TextView ?: activity.label("", 13).apply {
            typeface = Typeface.MONOSPACE
            pad(14, 5)
        }
        val line = getItem(position)
        label.text = line
        val issue = line.contains("错误") || line.contains("失败") || line.contains("error", ignoreCase = true)
        label.setTextColor(if (issue) 0xffffa6a5.toInt() else 0xffd5eaf6.toInt())
        return label
    }
}

internal fun MainActivity.logsPage(): View {
    val page = column()
    val top = titleRow("运行日志")
    top.put(iconButton("运行历史", Icon.CLOCK) { showHistory() }, 44, 44)
    top.put(iconButton("复制全部日志", Icon.COPY) {
        val lines = Spy.logs()
        if (lines.isEmpty()) toast("暂无日志") else copy(lines.joinToString("\n"))
    }, 44, 44)
    top.put(iconButton("清空日志", Icon.CLEAR) {
        guard {
            Spy.clearLogs()
            tick()
        }
    }, 44, 44)
    page.put(top)
    val wrap = column().apply { pad(14, 4) }
    val panel = card().apply { pad(14, 12) }
    val heading = row()
    val name = heading.put(label("", 16, tones.ink, true).oneLine(), 0, weight = 1f)
    val status = heading.put(label("", 13, tones.accent, true), -2, start = 8)
    panel.put(heading)
    val controls = row()
    panel.put(controls, top = 12)
    val inspect = panel.put(button("查看局部变量与调用栈", tint = tones.accent, fill = tones.soft) {
        val snapshot = Spy.variables
        if (snapshot.isNotEmpty()) {
            val content = label(snapshot, 14).apply { typeface = Typeface.MONOSPACE; pad(20, 14) }
            android.app.AlertDialog.Builder(this).setTitle("局部变量与调用栈 · 第 " + Spy.breakLine + " 行")
                .setView(scroll(content)).setPositiveButton("关闭", null).show()
        }
    }, top = 8)
    wrap.put(panel)
    val console = column().apply {
        background = round(0xff101f2e.toInt(), 15)
        pad(0, 9)
    }
    val toolbar = row().apply { pad(14, 6) }
    toolbar.put(mark(Icon.CONSOLE, 0xff68dfcb.toInt(), 19), 21, 23)
    toolbar.put(label("控制台", 14, Color.WHITE, true), 0, weight = 1f, start = 7)
    val counter = toolbar.put(label("", 12, 0xffacc7d8.toInt()), -2)
    console.put(toolbar)
    val empty = console.put(label("运行脚本后，日志会显示在这里", 14, 0xffa6c1d3.toInt()).apply {
        gravity = Gravity.CENTER
    }, h = 0, weight = 1f)
    val lines = Lines(this)
    val list = ListView(this).apply {
        divider = null
        adapter = lines
        emptyView = empty
        setOnItemLongClickListener { _, _, pos, _ ->
            copy(lines.getItem(pos))
            true
        }
    }
    console.put(list, h = 0, weight = 1f)
    wrap.put(console, h = 0, weight = 1f, top = 12)
    page.put(wrap, h = 0, weight = 1f)
    var previous = ""
    tick = {
        val state = Spy.state
        val line = Spy.breakLine
        inspect.visibility = if (state == "paused" && line > 0 && Spy.variables.isNotEmpty()) View.VISIBLE else View.GONE
        val active = state != "idle"
        name.text = (if (active) Spy.name else selected).ifEmpty { "选择一个脚本" }
        status.text = when (state) {
            "running" -> "运行中"
            "paused" -> if (line > 0) "断点 · 第 $line 行" else "已暂停"
            "stopping" -> "停止中"
            else -> "空闲"
        }
        status.setTextColor(if (active) tones.accent else tones.muted)
        if ("$state/$line" != previous) {
            previous = "$state/$line"
            controls.removeAllViews()
            when (state) {
                "idle" -> controls.put(button(if (selected.isEmpty()) "选择脚本" else "运行", Icon.PLAY) {
                    runSelected()
                })
                "stopping" -> controls.put(label("正在结束脚本…", 14, tones.muted).apply { gravity = Gravity.CENTER }, h = 44)
                else -> {
                    val paused = state == "paused"
                    controls.put(button(if (paused) "继续" else "暂停", if (paused) Icon.PLAY else Icon.PAUSE) {
                        guard {
                            if (paused) Spy.resume() else Spy.pause()
                            tick()
                        }
                    }, 0, weight = 1f)
                    if (paused && line > 0) controls.put(button("单步", tint = tones.accent, fill = tones.soft) {
                        guard { Spy.resume(step = true); tick() }
                    }, 0, weight = 1f, start = 8)
                    controls.put(button("停止", Icon.STOP, tones.danger, tones.redSoft) {
                        guard {
                            Spy.stop()
                            tick()
                        }
                    }, 0, weight = 1f, start = 12)
                }
            }
        }
        val latest = Spy.logs()
        counter.text = getString(R.string.ui_recent_log_count, latest.size)
        if (latest != lines.entries) {
            val follow = !list.canScrollVertically(1)
            lines.entries = latest.toList()
            lines.notifyDataSetChanged()
            if (follow && latest.isNotEmpty()) list.setSelection(latest.lastIndex)
        }
    }
    return page
}
