package dev.spy.ui

import android.app.AlertDialog
import android.widget.CheckBox
import dev.spy.RunHistory
import dev.spy.Spy
import dev.spy.runtime.LuaMachine
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

private val checker = Executors.newSingleThreadExecutor { Thread(it, "Spy-Syntax") }

internal fun MainActivity.checkScript() {
    val name = selected
    val content = editor.code.text.toString()
    checker.execute {
        val issue = runCatching { LuaMachine.syntax(name, content) }.getOrElse { it.message ?: "无法完成检查" }
        runOnUiThread {
            if (isDestroyed || isFinishing || selected != name || content != editor.code.text.toString()) return@runOnUiThread
            if (issue == null) toast("语法检查通过，未执行脚本")
            else {
                val line = Regex(":(\\d+):").find(issue)?.groupValues?.get(1)?.toIntOrNull()
                val dialog = AlertDialog.Builder(this).setTitle("语法检查未通过")
                    .setMessage(issue).setNegativeButton("关闭", null)
                if (line != null) dialog.setPositiveButton("定位第 $line 行") { _, _ ->
                    val code = editor.code
                    val layout = code.layout ?: return@setPositiveButton
                    val row = (line - 1).coerceIn(0, layout.lineCount - 1)
                    code.requestFocus()
                    code.setSelection(layout.getLineStart(row), layout.getLineEnd(row))
                    code.scrollTo(0, (layout.getLineTop(row) - code.height / 3).coerceAtLeast(0))
                }
                dialog.show()
            }
        }
    }
}

internal fun MainActivity.debugScript() {
    val code = editor.code
    val at = code.text.substring(0, code.selectionStart.coerceAtLeast(0)).count { it == '\n' } + 1
    val form = column().apply { pad(21, 8) }
    val field = form.put(entry("行号，例如 3,8,15", at.toString()))
    field.selectAll()
    form.put(label("输入主脚本的断点行号，用逗号分隔。运行到这些行之前会暂停，可单步或继续。空行和注释不触发断点。", 14, tones.muted), top = 12)
    val modal = AlertDialog.Builder(this).setTitle("断点调试").setView(scroll(form))
        .setPositiveButton("开始调试", null).setNegativeButton("取消", null).show()
    modal.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val values = field.text.toString().trim().split(Regex("[,，\\s]+")).map { it.toIntOrNull() ?: 0 }.toSet()
        val count = code.text.count { it == '\n' } + 1
        if (values.size > 64 || values.any { it !in 1..count }) field.error = "最多 64 个行号，范围 1 到 $count"
        else { modal.dismiss(); runSelected(values) }
    }
}

internal fun MainActivity.showHistory() {
    val data = RunHistory.list()
    val body = column().apply { pad(21, 8) }
    body.put(CheckBox(this).apply {
        text = getString(dev.spy.R.string.history_remember)
        isChecked = Spy.prefs.getBoolean("historyEnabled", true)
        setOnCheckedChangeListener { _, value -> Spy.prefs.edit().putBoolean("historyEnabled", value).apply() }
    })
    body.put(label("本机仅保留下列摘要。关闭后不再新增，已有记录可单独清空。", 13, tones.muted), top = 6)
    val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
    for (i in data.length() - 1 downTo 0) {
        val item = data.getJSONObject(i)
        val result = item.getString("result")
        body.put(label(item.getString("name") + "  ·  " + result, 15,
            if (result == "错误") tones.danger else tones.ink, true), top = 17)
        body.put(label(fmt.format(Date(item.getLong("start"))) + "  ·  " + item.getString("source") +
            "  ·  " + item.getLong("ms") + " ms", 13, tones.muted), top = 3)
    }
    if (data.length() == 0) body.put(label("暂无运行记录", 14, tones.muted), top = 18)
    val modal = AlertDialog.Builder(this).setTitle("运行历史").setView(scroll(body))
        .setNegativeButton("关闭", null).setPositiveButton("清空历史", null).show()
    modal.getButton(AlertDialog.BUTTON_POSITIVE).apply {
        isEnabled = data.length() > 0
        setOnClickListener {
            AlertDialog.Builder(this@showHistory).setTitle("清空全部运行历史？")
                .setMessage("脚本和当前控制台日志会保留。")
                .setNegativeButton("取消", null).setPositiveButton("清空") { _, _ ->
                    RunHistory.clear()
                    modal.dismiss()
                }.show()
        }
    }
}
