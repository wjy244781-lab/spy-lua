@file:Suppress("DEPRECATION")
package dev.spy.ui

import android.Manifest
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import dev.spy.Spy
import dev.spy.BuildConfig
import dev.spy.R

private fun MainActivity.setting(
    group: LinearLayout, icon: Icon, title: String, action: () -> Unit
): TextView {
    if (group.childCount > 0) group.rule()
    val item = row().apply { pad(13, 13) }
    item.put(mark(icon, tones.accent, 20).apply { background = round(tones.soft, 10) }, 36, 36)
    val text = column()
    text.put(label(title, 15, tones.ink, true))
    val detail = text.put(label("", 13, tones.muted).apply { maxLines = 2 }, top = 3)
    item.put(text, 0, weight = 1f, start = 12)
    item.put(mark(Icon.CHEVRON, tones.muted, 18), 20, 24, start = 4)
    item.action { guard(action) }
    group.put(item)
    return detail
}

private fun MainActivity.notifications() =
    getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

internal fun MainActivity.toolsPage(): View {
    val page = column()
    page.put(titleRow("工具与设置"))
    val list = column().apply { pad(16, 4) }
    page.put(scroll(list), h = 0, weight = 1f)
    fun section(name: String, top: Int): LinearLayout {
        list.put(label(name, 13, tones.muted, true), top = top, start = 4)
        return list.put(card(), top = 8)
    }
    list.put(advancedShortcuts())
    val auth = section("设备与权限", 16)
    val access = setting(auth, Icon.ACCESS, "无障碍服务") { accessGuide() }
    val target = setting(auth, Icon.TARGET, "目标应用") { chooseTarget() }
    val overlay = setting(auth, Icon.OVERLAY, "悬浮控制") {
        if (Spy.overlay) {
            Spy.overlay = false
            tick()
        } else if (!Spy.accessible) {
            accessGuide()
        } else {
            Spy.overlay = true
            tick()
        }
    }
    val notice = setting(auth, Icon.CONSOLE, "运行通知") { notificationGuide() }

    val work = section("脚本工具", 20)
    val bridge = if (BuildConfig.STANDALONE) null else setting(work, Icon.PHONE, "电脑配对") { pairing() }
    val recorder = if (BuildConfig.STANDALONE) null else setting(work, Icon.TARGET, "手势录制") { recordGuide() }
    val timer = setting(work, Icon.CLOCK, "定时任务") { scheduleDialog() }
    if (BuildConfig.NETWORK_ENABLED) {
        setting(work, Icon.WIFI, "脚本联网授权") { networkPermissions() }.text = "管理当前脚本版本可访问的站点"
    }
    setting(work, Icon.FOLDER, "脚本数据库") { databaseManager() }.text = "查看空间与数据表，删除本机数据库"
    if (!BuildConfig.STANDALONE) {
        setting(work, Icon.IMAGE, "模板图片") { imageLibrary() }.text = "导入、查看和删除找图模板"
        setting(work, Icon.EXPORT, "脚本库备份与恢复") { libraryBackup() }.text = getString(R.string.library_restore_detail)
        setting(work, Icon.BOOK, "API 速查") { apiHelp(false) }.text = "按函数名或用途查找示例"
    }
    setting(work, Icon.ACCESS, "隐私与数据管理") {
        AlertDialog.Builder(this).setTitle("隐私与数据管理")
            .setMessage(assets.open("privacy.txt").bufferedReader().use { it.readText() })
            .setNegativeButton("关闭", null)
            .setNeutralButton("清除参数预设") { _, _ ->
                AlertDialog.Builder(this).setTitle("清除全部脚本的参数预设？")
                    .setMessage("下次填写表单时将使用脚本默认值。脚本、定时任务及工作区文件不受影响。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清除") { _, _ ->
                        guard {
                            check(Spy.state == "idle") { "请先停止脚本" }
                            getSharedPreferences("form_presets", android.content.Context.MODE_PRIVATE).edit().clear().apply()
                            toast("已清除所有参数预设")
                        }
                    }.show()
            }.show()
    }.text = "了解权限、清除已保存的参数预设"
    list.put(label(getString(R.string.app_name) + "  ·  第三方许可", 13, tones.muted).apply {
        gravity = Gravity.CENTER
        pad(0, 20)
        action {
            val notice = assets.open("NOTICE.txt").bufferedReader().use { it.readText() }
            AlertDialog.Builder(this@toolsPage).setTitle("第三方许可")
                .setMessage(notice).setPositiveButton("关闭", null).show()
        }
    })
    tick = {
        access.text = if (Spy.accessible) "已连接 · 管理系统授权" else "未开启 · 允许脚本读取页面并模拟操作"
        target.text = Spy.target.ifEmpty { "未限制 · 可跨应用操作" }
        overlay.text = when {
            !Spy.overlay -> "已关闭 · 点按开启"
            Spy.accessible -> "已开启 · 运行时可暂停或停止"
            else -> "已启用，等待无障碍服务连接"
        }
        notice.text = if (notifications()) "已开启 · 可从通知栏停止脚本" else "可选 · 开启后可从通知栏停止脚本"
        bridge?.text = if (Spy.pairCode.isEmpty()) "通过 USB 和 ADB 连接调试" else "配对已开启 · 查看配对码或断开"
        recorder?.text = if (Spy.recording) "录制中 · 点此结束" else "录制点按、长按和多指滑动，生成 Lua 脚本"
        timer.text = scheduleSummary()
    }
    return page
}

internal fun MainActivity.accessGuide() {
    val active = Spy.accessible
    val app = getString(R.string.app_name)
    val service = getString(R.string.service_name)
    val actor = if (BuildConfig.STANDALONE) "内置脚本" else "脚本或已配对电脑"
    val recordingInfo = if (BuildConfig.STANDALONE) "" else
        "仅在你主动打开手势录制后，录制层会收集当前目标应用内的触点坐标和时间，转发动作并在本机生成脚本。"
    val networkInfo = if (BuildConfig.NETWORK_ENABLED) "授权联网后，脚本可将读取的数据发送到你允许的站点。" else ""
    AlertDialog.Builder(this)
        .setTitle(if (active) "管理无障碍服务" else "允许 $app 操作手机？")
        .setMessage("$app 会按照${actor}的指令读取当前页面文字和控件、模拟点击和滑动、输入文字，并可截图用于找色、找图和调试。页面和截图可能包含私人信息。$networkInfo\n\n" +
            recordingInfo + "只运行你信任的脚本。你可以在系统设置的“无障碍”中随时关闭 $service。" +
            if (active) "" else "\n\n同意后请在系统设置中找到“$service”并开启服务。")
        .setNegativeButton("取消", null)
        .setPositiveButton(if (active) "管理授权" else "同意并去设置") { _, _ ->
            guard { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }.show()
}

private fun MainActivity.notificationGuide() {
    val active = notifications()
    AlertDialog.Builder(this).setTitle("运行通知")
        .setMessage("脚本运行时，Spy Lua 可在通知栏显示停止按钮。关闭通知后，仍可在运行页停止脚本。")
        .setNegativeButton("取消", null).setPositiveButton(if (active) "管理通知" else "开启通知") { _, _ ->
            guard {
                if (!active && Build.VERSION.SDK_INT >= 33 &&
                    (shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) ||
                        !getPreferences(0).getBoolean("askedNotify", false))) {
                    getPreferences(0).edit().putBoolean("askedNotify", true).apply()
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 112)
                } else {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            }
        }.show()
}

internal fun MainActivity.chooseTarget() {
    val form = column().apply { pad(22, 12) }
    val field = form.put(entry("例如 com.android.settings", Spy.target))
    form.put(label("填写包名后，脚本操作将受目标应用限制。留空允许跨应用操作。更改后会断开电脑配对。", 13, tones.muted), top = 10)
    val actions = form.put(row(), top = 12)
    actions.put(button("选择应用") {
        guard {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(intent, 0).map {
                it.activityInfo.packageName to it.loadLabel(pm).toString()
            }.distinctBy { it.first }.sortedBy { it.second }
            check(apps.isNotEmpty()) { "没有可见应用，请输入包名" }
            val labels = apps.map { it.second + "\n" + it.first }.toTypedArray()
            AlertDialog.Builder(this).setTitle("选择目标应用").setItems(labels) { _, index ->
                field.setText(apps[index].first)
                field.setSelection(field.length())
            }.setNegativeButton("取消", null).show()
        }
    }, 0, weight = 1f)
    actions.put(button("清空", tint = tones.muted, fill = tones.page) { field.setText("") }, -2, start = 10)
    val dialog = AlertDialog.Builder(this).setTitle("目标应用").setView(scroll(form))
        .setNegativeButton("取消", null).setPositiveButton("保存", null).show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        try {
            Spy.target = field.text.toString().trim()
            dialog.dismiss()
            tick()
        } catch (e: Exception) {
            field.error = e.message ?: "无效包名"
        }
    }
}

private fun MainActivity.pairing() {
    val code = Spy.pairCode
    if (code.isEmpty() && !Spy.accessible) {
        accessGuide()
        return
    }
    val dialog = AlertDialog.Builder(this).setTitle("电脑配对")
    val view = column().apply { pad(22, 12) }
    if (code.isNotEmpty()) {
        view.put(label(code, 27, tones.accent, true).apply {
            typeface = Typeface.MONOSPACE
            letterSpacing = 0.12f
            gravity = Gravity.CENTER
            background = round(tones.soft, 10)
            pad(5, 12)
        })
    }
    view.put(label("1. 用 USB 连接可信电脑，在手机上确认 ADB 调试授权。\n\n" +
        "2. 在项目目录运行 node studio/server.mjs，用浏览器打开终端显示的网址。\n\n" +
        "3. 选择设备，输入手机显示的 8 位配对码。", 14), top = 12)
    view.put(label("授权有效期 30 分钟。配对的电脑可读写脚本、查看屏幕并执行操作，请勿分享配对码。", 13, tones.muted), top = 12)
    dialog.setView(scroll(view)).setNegativeButton("关闭", null)
    if (code.isEmpty()) {
        dialog.setPositiveButton("生成配对码") { _, _ ->
            guard {
                Spy.pair(true)
                tick()
                if (Spy.pairCode.isNotEmpty()) pairing() else toast("未能生成配对码")
            }
        }
    } else {
        dialog.setPositiveButton("断开配对") { _, _ ->
            guard { Spy.pair(false); tick() }
        }
    }
    val shown = dialog.show()
    if (code.isNotEmpty()) {
        val expiry = object : Runnable {
            override fun run() {
                if (!shown.isShowing) return
                if (Spy.pairCode != code) {
                    shown.dismiss()
                    toast("此配对码已失效")
                } else view.postDelayed(this, 1000L)
            }
        }
        shown.setOnDismissListener { view.removeCallbacks(expiry) }
        view.postDelayed(expiry, 1000L)
    }
}

