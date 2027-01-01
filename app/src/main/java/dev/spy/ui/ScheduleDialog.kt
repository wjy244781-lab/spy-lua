package dev.spy.ui

import android.app.AlertDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.view.Gravity
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.Spinner
import android.widget.TextView
import dev.spy.R
import dev.spy.ScriptSchedule
import dev.spy.Spy
import dev.spy.TaskReceiver
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val slotFormat = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)
private fun displaySlot(ms: Long) = slotFormat.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

internal fun MainActivity.scheduleSummary(): String = runCatching {
    val tasks = TaskReceiver.schedules()
    val active = tasks.filter { it.enabled }
    when {
        tasks.isEmpty() -> getString(R.string.ui_no_schedule)
        active.isEmpty() -> "共 ${tasks.size} 项 · 全部已停用"
        tasks.size == 1 && tasks.first().days == ScriptSchedule.EVERY_DAY ->
            getString(R.string.ui_daily_summary, tasks.first().time, tasks.first().script)
        else -> "已启用 ${active.size}/${tasks.size} · 下次 " + displaySlot(active.minOf { it.nextAt })
    }
}.getOrElse { "读取计划失败，请检查应用存储" }

@Suppress("DEPRECATION") // Use the same manual system-bar insets on API 30 through 36.
internal fun MainActivity.scheduleDialog() {
    val style = if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar
    val panel = Dialog(this, style)
    val root = column().apply { setBackgroundColor(tones.page) }
    val heading = root.put(titleRow("定时任务"))
    val list = column().apply { pad(16, 10) }
    val scroller = scroll(list)
    root.put(scroller, h = 0, weight = 1f)
    val summary = label("", 13, tones.muted)
    var snapshot: List<ScriptSchedule>? = null
    var shownTarget = Spy.target
    var shownWaiting = 0

    fun render() {
        val tasks = TaskReceiver.schedules()
        val now = System.currentTimeMillis()
        val waiting = tasks.count { it.dueAt(now) }
        val target = Spy.target
        if (snapshot == tasks && target == shownTarget && waiting == shownWaiting) return
        snapshot = tasks
        shownTarget = target
        shownWaiting = waiting
        list.removeAllViews()
        val sorted = tasks.sortedBy { if (it.enabled) it.nextAt else Long.MAX_VALUE }
        val active = tasks.count { it.enabled }
        summary.text = getString(R.string.schedules_active, active, tasks.size)
        list.put(summary, start = 4)
        list.put(label("系统可能延迟触发。请保持亮屏、解锁和无障碍连接。正在运行脚本或录制时，本次任务会跳过。", 13, tones.muted), top = 8, start = 4)
        if (tasks.isEmpty()) {
            val empty = list.put(card().apply { pad(20, 28) }, top = 18)
            empty.put(label("还没有定时任务", 18, tones.ink, true).apply { gravity = Gravity.CENTER })
            empty.put(label("新建任务后，可按日或按星期运行已保存的脚本。", 14, tones.muted)
                .apply { gravity = Gravity.CENTER }, top = 10)
            empty.put(button("新建任务", Icon.PLUS) { guard { scheduleEditor(null, ::render) } }, top = 20)
        }
        for (task in sorted) {
            val item = list.put(card().apply { pad(15, 14) }, top = 14)
            val first = item.put(row())
            first.put(label(task.time, 25, if (task.enabled) tones.ink else tones.muted, true), -2)
            first.put(label(task.frequency, 13, tones.muted), 0, weight = 1f, start = 12)
            val status = if (task.enabled) "已启用" else "已停用"
            first.put(label(status, 12, if (task.enabled) tones.accent else tones.muted, true).apply {
                background = round(if (task.enabled) tones.soft else tones.page, 8)
                pad(8, 5)
            }, -2, start = 8)
            item.put(label(task.script, 16, tones.ink, true), top = 6)
            if (task.enabled) {
                val next = if (task.dueAt(now)) "等待系统唤醒" else "下次 " + displaySlot(task.nextAt)
                item.put(label(next, 13, tones.accent), top = 6)
            }
            val changed = task.target != target
            val scope = if (changed) "目标已变更，需编辑后重新保存" else "目标 · " + task.target.ifEmpty { "不限应用" }
            item.put(label(scope, 13, if (changed) tones.danger else tones.muted), top = 5)
            if (task.lastAttempt > 0) {
                val text = displaySlot(task.lastAttempt) + " · " + task.result
                item.put(label(text, 13, if (task.result.startsWith("跳过")) tones.danger else tones.muted), top = 5)
                if (task.lastStarted > 0 && task.lastStarted != task.lastAttempt) {
                    item.put(label("上次启动 " + displaySlot(task.lastStarted), 13, tones.muted), top = 5)
                }
            }
            val actions = item.put(row(), top = 12)
            actions.put(button("编辑") { guard { scheduleEditor(task, ::render) } }, 0, weight = 1f)
            actions.put(button(if (task.enabled) "停用" else "启用", tint = tones.ink, fill = tones.page) {
                guard { TaskReceiver.enable(task.id, !task.enabled); render() }
            }, 0, weight = 1f, start = 8)
            actions.put(button("删除", tint = tones.danger, fill = tones.redSoft) {
                AlertDialog.Builder(this).setTitle("删除这项定时任务？")
                    .setMessage(task.script + "\n" + task.frequency + " " + task.time + "\n脚本文件会保留。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除") { _, _ -> guard { TaskReceiver.remove(task.id); render() } }.show()
            }, 0, weight = 1f, start = 8)
        }
    }

    heading.put(button("新建", Icon.PLUS) { guard { scheduleEditor(null, ::render) } }, -2)
    heading.put(iconButton("关闭定时任务", Icon.CLOSE) { panel.dismiss() }, 44, 44, start = 4)
    panel.window?.setDecorFitsSystemWindows(false)
    root.setOnApplyWindowInsetsListener { v, insets ->
        val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
        insets
    }
    panel.setContentView(root)
    render()
    panel.show()
    val refresh = object : Runnable {
        override fun run() {
            if (!panel.isShowing || isDestroyed || isFinishing) return
            guard { render() }
            root.postDelayed(this, 2000L)
        }
    }
    panel.setOnDismissListener { root.removeCallbacks(refresh); tick() }
    root.postDelayed(refresh, 2000L)
}

private fun MainActivity.scheduleEditor(current: ScriptSchedule?, saved: () -> Unit) {
    val names = Spy.scripts()
    if (names.isEmpty()) {
        toast("请先保存一个脚本")
        return
    }
    val form = column().apply { pad(20, 12) }
    form.put(label("脚本", 13, tones.muted))
    val picker = form.put(Spinner(this), h = 50)
    picker.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
    picker.setSelection(names.indexOf(current?.script ?: selected).coerceAtLeast(0))
    var time = current?.time ?: "09:00"
    var days = current?.days ?: ScriptSchedule.EVERY_DAY
    fun clockLabel() = if (days == ScriptSchedule.EVERY_DAY) getString(R.string.ui_daily_run_time, time) else time
    val clock = form.put(button(clockLabel(), Icon.CLOCK) {}, top = 6)
    clock.setOnClickListener {
        TimePickerDialog(this, { _, h, m ->
            time = String.format(Locale.ROOT, "%02d:%02d", h, m)
            clock.text = clockLabel()
        }, time.substringBefore(':').toInt(), time.substringAfter(':').toInt(), true).show()
    }
    form.put(label("执行日 · 可多选", 13, tones.muted), top = 17)
    val presets = form.put(row(), top = 7)
    val weekdays = form.put(row(), top = 9)
    val toggles = mutableListOf<TextView>()
    fun updateDays(mask: Int) {
        days = mask
        clock.text = clockLabel()
        toggles.forEachIndexed { day, view ->
            val bit = 1 shl day
            val chosen = days and bit != 0
            view.isSelected = chosen
            view.setTextColor(if (chosen) tones.card else tones.muted)
            view.action(if (chosen) tones.accent else tones.page, 9) { updateDays(days xor bit) }
        }
    }
    for ((label, mask) in listOf("每天" to ScriptSchedule.EVERY_DAY, "周一至五" to ScriptSchedule.WEEKDAYS, "周末" to ScriptSchedule.WEEKEND)) {
        presets.put(button(label) { updateDays(mask) }.apply { pad(2, 8) }, 0, weight = 1f, start = if (presets.childCount > 0) 6 else 0)
    }
    for ((index, text) in "一二三四五六日".withIndex()) {
        toggles.add(weekdays.put(label(text.toString(), 14, tones.ink, true).apply {
            gravity = Gravity.CENTER
            contentDescription = "星期$text"
        }, 0, 44, weight = 1f, start = if (index == 0) 0 else 3))
    }
    updateDays(days)
    val enabled = form.put(CheckBox(this).apply {
        text = "启用任务"
        isChecked = current?.enabled ?: true
        minimumHeight = dp(48)
    }, top = 8)
    val target = Spy.target
    form.put(label("保存时绑定当前目标 · " + target.ifEmpty { "不限应用" }, 13, tones.muted))
    form.put(label("按手机本地时间执行已保存的版本。请错开任务时间，并为上一个脚本留出运行时间。", 13, tones.muted), top = 6)
    val feedback = form.put(label("", 13, tones.danger), top = 6)
    val dialog = AlertDialog.Builder(this).setTitle(if (current == null) "新建定时任务" else "编辑定时任务")
        .setView(scroll(form)).setNegativeButton("取消", null).setPositiveButton("保存", null).show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        try {
            check(Spy.target == target) { "目标应用已改变，请重新打开编辑页" }
            TaskReceiver.save(picker.selectedItem.toString(), time, days, enabled.isChecked, current?.id)
            dialog.dismiss()
            saved()
        } catch (e: Exception) {
            feedback.text = e.message ?: "保存失败"
            toast(feedback.text.toString())
        }
    }
}
