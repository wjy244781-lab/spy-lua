package dev.spy.ui

import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.HorizontalScrollView
import android.widget.PopupMenu
import dev.spy.Spy

internal fun MainActivity.library(): View {
    val page = column()
    val header = row().apply { pad(18, 10) }
    val logo = mark(Icon.CODE, 0xff61ebd2.toInt(), 24)
    logo.background = round(0xff122c44.toInt(), 11)
    header.put(logo, 37, 37)
    header.put(label("Spy Lua", 22, tones.ink, true).oneLine(), 0, weight = 1f, start = 10)
    header.put(button("新建", Icon.PLUS, if (dark) 0xff102736.toInt() else Color.WHITE, tones.accent) {
        beforeSwitch { newFile() }
    }, -2)
    page.put(header)
    val list = column().apply { pad(18, 7) }
    page.put(scroll(list), h = 0, weight = 1f)

    val hero = column().apply {
        pad(18, 17)
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xff142c46.toInt(), 0xff163851.toInt(), 0xff125054.toInt())).apply {
            cornerRadius = dp(20).toFloat()
        }
    }
    list.put(hero)
    val line = row()
    line.put(label("当前脚本", 13, 0xffc7daea.toInt()), 0, weight = 1f)
    val status = label("", 12, 0xff8ff7dd.toInt(), true)
    status.background = round(0x2954eacb, 20)
    status.pad(9, 4)
    line.put(status, -2)
    hero.put(line)
    hero.put(label(selected.ifEmpty { "创建第一个脚本" }, 22, Color.WHITE, true).oneLine(), top = 8)
    val actions = row()
    val run = actions.put(button("运行", Icon.PLAY, 0xff0d3839.toInt(), 0xff68e3cc.toInt()) {
        if (selected.isEmpty() && Spy.state == "idle") newFile() else runSelected()
    }, 0, weight = 1f)
    actions.put(button(if (selected.isEmpty()) "导入" else "编辑", if (selected.isEmpty()) Icon.IMPORT else Icon.CODE,
        Color.WHITE, 0x28ffffff) {
        if (selected.isEmpty()) openDocument(false) else navigate(Tab.EDITOR)
    }, 0, weight = 1f, start = 12)
    hero.put(actions, top = 20)

    val access = row().apply {
        pad(12, 12)
        put(mark(Icon.ACCESS, tones.blue), 26, 30)
        put(label("开启无障碍服务，允许脚本操作手机", 13, tones.blue), 0, weight = 1f, start = 8)
        put(mark(Icon.CHEVRON, tones.blue, 17), 20, 22)
        action(tones.blueSoft) { accessGuide() }
    }
    list.put(access, top = 12)
    val scripts = Spy.scripts()
    val section = row()
    section.put(label("脚本库", 17, tones.ink, true), -2)
    section.put(label(scripts.size.toString(), 14, tones.muted), 0, weight = 1f, start = 8)
    section.put(button("导入", Icon.IMPORT, tones.accent, Color.TRANSPARENT) {
        openDocument(false)
    }, -2)
    list.put(section, top = 14)
    val files = card()
    if (scripts.isEmpty()) {
        files.put(label("新建脚本，或从本机导入 .lua 文件。", 14, tones.muted).apply { pad(16, 24) })
    }
    scripts.forEachIndexed { index, name ->
        if (index > 0) files.rule()
        val item = row().apply { pad(8, 5) }
        val open = row().apply { pad(5, 8) }
        val isCurrent = selected == name
        val image = mark(Icon.FILE, if (isCurrent) tones.accent else tones.blue, 20)
        image.background = round(if (isCurrent) tones.soft else tones.blueSoft, 10)
        open.put(image, 36, 36)
        open.put(label(name, 15, if (isCurrent) tones.accent else tones.ink, isCurrent).oneLine(),
            0, weight = 1f, start = 10)
        if (isCurrent) open.put(mark(Icon.CHECK, tones.accent, 17), 22, 22)
        open.action { openFile(name) }
        item.put(open, 0, weight = 1f)
        val more = mark(Icon.MORE, tones.muted, 19)
        more.contentDescription = "$name 的更多操作"
        more.action { fileMenu(more, name) }
        item.put(more, 44, 48)
        files.put(item)
    }
    list.put(files, top = 3)
    list.put(label("仅运行来源可信、内容已核对的脚本。", 12, tones.muted).apply { pad(0, 12) })
    tick = {
        val busy = Spy.state != "idle"
        status.text = when {
            busy && Spy.name != selected -> "其他脚本执行中"
            Spy.state == "paused" -> "已暂停"
            Spy.state == "stopping" -> "停止中"
            busy -> "运行中"
            dirty -> "草稿"
            selected.isNotEmpty() -> "就绪"
            else -> "未选择"
        }
        run.text = when {
            busy -> "查看运行"
            selected.isEmpty() -> "新建"
            else -> "运行"
        }
        access.visibility = if (Spy.accessible) View.GONE else View.VISIBLE
        if (Spy.scripts() != scripts) navigate(Tab.LIBRARY)
    }
    return page
}

private fun MainActivity.openFile(name: String, run: Boolean = false) {
    val open = {
        if (name != selected) select(name)
        if (run) runSelected() else navigate(Tab.EDITOR)
    }
    if (name == selected) guard(open) else beforeSwitch(open)
}

private fun MainActivity.fileMenu(anchor: View, name: String) {
    PopupMenu(this, anchor).apply {
        val actions = listOf("打开编辑", "运行", "复制脚本", "重命名", "导出源码", "删除")
        actions.forEachIndexed { id, title -> menu.add(0, id, id, title) }
        setOnMenuItemClickListener {
            guard {
                val current = selected == name
                val active = Spy.state != "idle" && Spy.name == name
                when (it.itemId) {
                    0 -> openFile(name)
                    1 -> if (Spy.state == "idle") openFile(name, true) else navigate(Tab.LOGS)
                    2 -> beforeSwitch { newFile(Spy.read(name), name.removeSuffix(".lua") + " 副本") }
                    3 -> {
                        check(!active) { "请先停止该脚本" }
                        val rename = {
                            filenameDialog("重命名", name.removeSuffix(".lua")) { next ->
                                if (next != name) {
                                    check(next !in Spy.scripts()) { "同名脚本已存在" }
                                    Spy.rename(name, next)
                                    if (current) select(next)
                                    navigate(Tab.LIBRARY)
                                }
                            }
                        }
                        if (current) beforeSwitch(rename) else rename()
                    }
                    4 -> if (current && dirty) saveCurrent { exportFile(selected) } else exportFile(name)
                    5 -> {
                        check(!active) { "请先停止该脚本" }
                        val detail = if (current && dirty) "及未保存的草稿" else ""
                        AlertDialog.Builder(this@fileMenu).setTitle("删除脚本？")
                            .setMessage("将永久删除 $name$detail。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除") { _, _ ->
                                guard {
                                    Spy.delete(name)
                                    if (current) select(Spy.scripts().firstOrNull().orEmpty())
                                    navigate(Tab.LIBRARY)
                                }
                            }.show()
                    }
                }
            }
            true
        }
        show()
    }
}

internal fun MainActivity.newFile(
    source: String = "", suggestion: String = "新建脚本",
    opened: () -> Unit = { navigate(Tab.EDITOR) }
) {
    val base = suggestion.removeSuffix(".lua").take(70).trim().ifEmpty { "新建脚本" }
    val names = Spy.scripts()
    var unique = base
    var copy = 2
    while ("$unique.lua" in names) unique = "$base " + copy++
    filenameDialog("保存为 Lua 脚本", unique) { name ->
        check(name !in Spy.scripts()) { "同名脚本已存在，请更换名称" }
        Spy.save(name, source)
        select(name)
        opened()
        if (source.isEmpty()) editor.code.post {
            if (editor.code.isAttachedToWindow && editor.code.requestFocus()) {
                getSystemService(InputMethodManager::class.java)?.showSoftInput(editor.code, 0)
            }
        }
    }
}

private fun MainActivity.filenameDialog(title: String, base: String, done: (String) -> Unit) {
    val name = entry("脚本名称", base)
    name.selectAll()
    name.imeOptions = EditorInfo.IME_ACTION_DONE
    val field = column().apply {
        pad(22, 12)
        put(name)
        put(label("自动添加 .lua 后缀", 13, tones.muted), top = 7)
    }
    val dialog = AlertDialog.Builder(this).setTitle(title).setView(field)
        .setNegativeButton("取消", null).setPositiveButton("保存", null).show()
    val positive = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
    positive.setOnClickListener {
        try {
            val stem = name.text.toString().trim().removeSuffix(".lua")
            require(stem.isNotBlank()) { "请输入名称" }
            done("$stem.lua")
            dialog.dismiss()
        } catch (e: Exception) {
            name.error = e.message ?: "保存失败"
        }
    }
    name.setOnEditorActionListener { _, id, _ -> id == EditorInfo.IME_ACTION_DONE && positive.performClick() }
}

internal fun MainActivity.editorPage(): View {
    val view = column()
    if (selected.isEmpty()) {
        view.gravity = Gravity.CENTER
        view.pad(24)
        view.put(label("还没有脚本", 18, tones.ink, true), -2)
        view.put(button("新建脚本", Icon.PLUS) { newFile() }, -2, top = 18)
        return view
    }
    val bar = row().apply { pad(8, 5) }
    val text = column().apply { pad(6, 0) }
    text.put(label(selected, 16, tones.ink, true).oneLine())
    val saved = text.put(label("", 12, tones.muted), top = 3)
    bar.put(text, 0, weight = 1f)
    bar.put(iconButton("撤销", Icon.UNDO) { if (!editor.undo()) toast("没有可撤销的修改") }, 44, 46)
    bar.put(iconButton("保存", Icon.SAVE) { saveCurrent() }, 44, 46)
    val run = bar.put(button("运行", Icon.PLAY) { runSelected() }, -2, start = 4)
    view.put(bar)
    view.rule()
    view.put(editor, h = 0, weight = 1f)
    view.rule()
    val keys = row().apply { pad(7, 3) }
    keys.put(button("函数", Icon.BOOK) { apiHelp(true) }, -2)
    keys.put(button("检查", Icon.CHECK, tones.accent, tones.soft) { checkScript() }, -2, start = 6)
    keys.put(button("断点", Icon.TARGET, tones.accent, tones.soft) { debugScript() }, -2, start = 6)
    val shortcuts = listOf(
        "缩进" to "    ", "()" to "()", "\"\"" to "\"\"", "," to ", ", "=" to " = ",
        "--" to "-- ", "[]" to "[]", "{}" to "{}", "local" to "local ",
        "if" to "if  then\n    \nend", "for" to "for i = 1, 10 do\n    \nend"
    )
    shortcuts.forEach { (key, code) ->
        keys.put(button(key, tint = tones.ink, fill = 0) {
            val caret = when (key) {
                "()", "\"\"", "[]", "{}" -> 1
                "if" -> 3
                "for" -> code.length - 4
                else -> code.length
            }
            editor.insert(code, caret)
        }.apply { minimumWidth = dp(40) }, -2)
    }
    view.put(HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(keys)
    })
    tick = {
        saved.text = if (dirty) "草稿 · 尚未保存" else "已保存"
        saved.setTextColor(if (dirty) tones.blue else tones.muted)
        run.text = if (Spy.state == "idle") "运行" else "查看运行"
    }
    return view
}
