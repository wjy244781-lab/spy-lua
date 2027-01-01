package dev.spy.ui

import android.app.AlertDialog
import android.text.format.Formatter
import dev.spy.Spy
import dev.spy.system.ScriptDatabase
import org.json.JSONArray
import java.util.concurrent.Executors

private val databaseWorker = Executors.newSingleThreadExecutor { Thread(it, "Spy-DatabaseBrowser") }

internal fun MainActivity.databaseManager() {
    val data = ScriptDatabase(applicationContext) {
        check(Spy.state == "idle") { "请先停止正在运行的脚本" }
    }
    val pane = column().apply { pad(20, 12) }
    pane.put(label("最多 ${ScriptDatabase.MAX_DATABASES} 个库，每库 ${ScriptDatabase.MAX_MIB} MiB。所有脚本可按库名读写，脚本库备份不包含数据库。", 14))
    val body = pane.put(column(), top = 12)
    val dialog = AlertDialog.Builder(this).setTitle("脚本数据库")
        .setView(scroll(pane)).setNegativeButton("关闭", null).show()

    fun load(delete: String? = null) {
        body.removeAllViews()
        body.put(label("正在读取…", 14, tones.muted))
        databaseWorker.execute {
            val result = runCatching {
                if (delete != null) data.delete(delete)
                val files = data.call("db.list", JSONArray()).getJSONArray(0)
                List(files.length()) { i ->
                    val item = files.getJSONObject(i)
                    val name = item.getString("name")
                    val tables = runCatching {
                        val rows = data.call("db.tables", JSONArray().put(name)).getJSONArray(0)
                        when (rows.length()) {
                            0 -> "暂无数据表"
                            else -> (0 until rows.length()).joinToString("、", limit = 32) { rows.getString(it).take(64) }
                        }
                    }.getOrDefault("无法读取数据表")
                    Triple(name, item.getLong("size"), tables)
                }
            }
            runOnUiThread {
                if (!dialog.isShowing || isFinishing || isDestroyed) return@runOnUiThread
                body.removeAllViews()
                val files = result.getOrElse {
                    body.put(label(it.message ?: "读取失败", 14, tones.danger))
                    return@runOnUiThread
                }
                if (delete != null) toast("已删除 $delete")
                if (files.isEmpty()) body.put(label("暂无数据库。可用 db.exec 创建第一个表。", 14, tones.muted))
                for ((name, size, tables) in files) {
                    val row = body.put(column().apply {
                        background = round(tones.page, 12)
                        pad(12, 10)
                    }, top = 8)
                    row.put(label(name, 16, tones.ink, true))
                    row.put(label(Formatter.formatFileSize(this, size) + "  ·  " + tables, 13, tones.muted), top = 6)
                    row.put(button("删除数据库", tint = tones.danger, fill = tones.redSoft) {
                        AlertDialog.Builder(this).setTitle("删除 $name？")
                            .setMessage("此库的所有表和记录将永久删除，依赖它的脚本可能无法运行。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除") { _, _ -> if (dialog.isShowing) load(name) }.show()
                    }, top = 10)
                }
            }
        }
    }
    load()
}
