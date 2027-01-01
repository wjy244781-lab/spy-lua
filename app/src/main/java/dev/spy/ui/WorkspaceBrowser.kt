@file:Suppress("DEPRECATION")
package dev.spy.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.InputType
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.*
import dev.spy.Spy
import dev.spy.system.MAX_FILE_BYTES
import dev.spy.system.ScriptEntry
import dev.spy.system.ScriptFiles
import dev.spy.system.ScriptPath
import dev.spy.system.readBounded
import org.json.JSONArray
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Both the browser and Lua use the same validated paths and permission checks. */
internal class WorkspaceBrowser(private val ui: MainActivity) {
    private companion object {
        const val IMPORT = 321
        const val EXPORT = 322
        const val TREE_READ = 323
        const val TREE_WRITE = 324
        const val TREE_KEY = "sharedTree"
        const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
        const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val worker = Executors.newSingleThreadExecutor { Thread(it, "Spy-FileBrowser") }
    }

    private val resolver get() = ui.contentResolver
    private val tree get() = Spy.prefs.getString(TREE_KEY, null)?.let(Uri::parse)
    private val generation = AtomicLong()
    private var dialog: Dialog? = null
    private var directory = ScriptPath.parse("")
    private var exportPath = ""
    private var waiting = false
    private var writable = false
    private lateinit var rows: Rows
    private lateinit var status: TextView
    private lateinit var newItem: TextView
    private lateinit var importFile: TextView
    private lateinit var up: View
    private lateinit var address: TextView
    private lateinit var shared: TextView
    private lateinit var local: TextView
    private lateinit var share: TextView
    private lateinit var listing: ListView
    private lateinit var empty: TextView

    fun save(state: Bundle) {
        if (dialog?.isShowing == true) {
            state.putString("workspace", directory.value)
            state.putString("workspaceExport", exportPath)
        }
    }

    fun restore(state: Bundle) {
        val path = state.getString("workspace") ?: return
        directory = ScriptPath.parse(path)
        exportPath = state.getString("workspaceExport").orEmpty()
        open()
    }

    fun close() {
        generation.incrementAndGet()
        dialog?.dismiss()
        dialog = null
    }

    fun open() = with(ui) {
        if (dialog?.isShowing == true) return@with
        val root = column().apply { setBackgroundColor(tones.page) }
        val header = root.put(titleRow("文件管理"))
        header.put(iconButton("刷新", Icon.REFRESH) { load() }, 46, 46)
        header.put(iconButton("关闭文件管理", Icon.CLOSE) { close() }, 46, 46)
        val body = root.put(column().apply { pad(16, 5) }, h = 0, weight = 1f)
        val tabs = body.put(row())
        local = tabs.put(button("脚本工作区") { load(ScriptPath.parse("")) }, 0, weight = 1f)
        shared = tabs.put(button("授权目录") { load(ScriptPath.parse("shared:")) }, 0, weight = 1f, start = 8)
        status = body.put(label("", 13, tones.muted), top = 12)
        val path = body.put(row(), top = 5)
        up = path.put(iconButton("上一级", Icon.UP) {
            if (!directory.root) load(directory.parent)
        }, 42, 46)
        address = path.put(label("", 15, tones.ink, true).oneLine().apply {
            ellipsize = android.text.TextUtils.TruncateAt.START
            setOnClickListener { if (!directory.root) copy(directory.value) }
        }, 0, weight = 1f)
        share = path.put(button("管理授权") { grants() }, -2, start = 4)

        val files = body.put(card(), h = 0, weight = 1f, top = 5)
        empty = files.put(label("", 14, tones.muted).apply { gravity = Gravity.CENTER; pad(18, 12) }, h = 0, weight = 1f)
        rows = Rows()
        listing = files.put(ListView(this).apply {
            adapter = rows
            emptyView = empty
            dividerHeight = 0
        }, h = 0, weight = 1f)

        val footer = body.put(row().apply { pad(0, 10) })
        newItem = footer.put(button("新建", Icon.PLUS, tones.card, tones.accent) {
            AlertDialog.Builder(this).setTitle("新建").setItems(arrayOf("文本文件", "文件夹")) { _, chosen ->
                askName(if (chosen == 0) "新建文本" else "新建文件夹", if (chosen == 0) "未命名.txt" else "") { name ->
                    val pathName = directory.child(name).value
                    if (chosen == 0) editor(pathName, "", true) else change("mkdir", pathName)
                }
            }.show()
        }, 0, weight = 1f)
        importFile = footer.put(button("导入", Icon.IMPORT) {
            guard {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                startActivityForResult(intent, IMPORT)
            }
        }, 0, weight = 1f, start = 8)
        val style = if (dark) android.R.style.Theme_Material_NoActionBar
            else android.R.style.Theme_Material_Light_NoActionBar
        val modal = Dialog(this, style)
        modal.window?.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        modal.setContentView(root)
        modal.setOnDismissListener {
            if (dialog === modal) {
                generation.incrementAndGet()
                dialog = null
            }
        }
        dialog = modal
        modal.show()
        load()
    }

    private fun drawState(message: String) = with(ui) {
        val isShared = directory.shared
        val grant = if (isShared) tree?.let { uri ->
            runCatching { resolver.persistedUriPermissions.find { it.uri == uri } }.getOrNull()
        } else null
        writable = !isShared || grant?.isWritePermission == true
        fun tab(view: TextView, selected: Boolean, action: () -> Unit) {
            view.setTextColor(if (selected) tones.card else tones.muted)
            view.action(if (selected) tones.accent else tones.card, 11, action)
        }
        tab(local, !isShared) { load(ScriptPath.parse("")) }
        tab(shared, isShared) { load(ScriptPath.parse("shared:")) }
        val title = when {
            !isShared -> "工作区"
            grant?.isReadPermission != true -> "尚未授权"
            else -> runCatching { DocumentsContract.getTreeDocumentId(grant.uri).substringAfterLast('/') }
                .getOrDefault("授权目录")
        }
        address.text = if (directory.root) title else directory.value
        up.isEnabled = !directory.root
        up.alpha = if (directory.root) 0.25f else 1f
        share.visibility = if (isShared) View.VISIBLE else View.GONE
        share.text = if (tree == null) "选择目录" else "管理授权"
        status.text = when {
            !isShared -> "独立于脚本库。卸载会清除工作区，请提前导出。"
            grant?.isReadPermission != true -> "请选择供脚本使用的文件夹，可授权只读或读写。"
            writable -> "可读写 · 仅限此目录及其子目录"
            else -> "只读 · 可打开、复制或导出"
        }
        for (control in listOf(newItem, importFile)) {
            control.isEnabled = writable && !waiting
            control.alpha = if (control.isEnabled) 1f else 0.4f
        }
        listing.isEnabled = !waiting
        empty.text = message
    }

    private fun load(path: ScriptPath = directory) {
        directory = path
        generation.incrementAndGet()
        rows.replace(emptyList())
        if (path.shared && tree == null) {
            waiting = false
            drawState("仅访问你选择的目录\n点按「选择目录」开始授权")
            return
        }
        runFileTask({ browse(path) }) {
            if (it.skipped > 0) {
                status.append(" · 已隐藏 ${it.skipped} 个重名或不支持的条目")
                if (it.entries.isEmpty()) empty.text = "请在系统文件管理器中检查文件名"
            }
            rows.replace(it.entries)
            listing.setSelection(0)
        }
    }

    private fun picture(item: ScriptEntry) = item.path.name.substringAfterLast('.', "").lowercase() in
        setOf("jpg", "jpeg", "png", "webp", "bmp")

    private fun <T> runFileTask(task: ScriptFiles.() -> T, success: (T) -> Unit) {
        val ticket = generation.incrementAndGet()
        val uri = tree
        waiting = true
        drawState("正在处理…")
        worker.execute {
            val result = runCatching {
                val files = ScriptFiles(ui.applicationContext, uri) {
                    check(generation.get() == ticket) { "操作已取消" }
                }
                files.task()
            }
            ui.runOnUiThread {
                if (generation.get() != ticket || dialog?.isShowing != true || ui.isDestroyed) return@runOnUiThread
                waiting = false
                drawState("目录为空")
                result.fold({ ui.guard { success(it) } }, { failure ->
                    val error = failure.message?.take(160) ?: "文件操作失败"
                    empty.text = error
                    ui.toast(error)
                })
            }
        }
    }

    private fun change(op: String, vararg args: Any) {
        val parameters = JSONArray().apply { args.forEach { put(it) } }
        runFileTask({ call("file.$op", parameters) }) { load() }
    }

    private inner class Rows : BaseAdapter() {
        private var entries = emptyList<ScriptEntry>()
        private val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        fun replace(items: List<ScriptEntry>) { entries = items; notifyDataSetChanged() }
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View = with(ui) {
            val item = getItem(position)
            val folder = item.isDir
            val line = row().apply { pad(6, 6) }
            val open = line.put(row().apply { pad(7, 5) }, 0, weight = 1f)
            open.put(mark(if (folder) Icon.FOLDER else Icon.FILE, if (folder) tones.accent else tones.blue), 30, 40)
            val info = open.put(column(), 0, weight = 1f, start = 10)
            info.put(label(item.path.name, 15, tones.ink, true).oneLine())
            val size = when {
                folder -> "文件夹"
                item.size < 0 -> "文件"
                else -> Formatter.formatFileSize(this, item.size)
            }
            val modified = if (item.modified > 0) "   ·   " + date.format(Date(item.modified)) else ""
            info.put(label(size + modified, 12, tones.muted).oneLine(), top = 2)
            open.action {
                if (!waiting) {
                    if (folder) load(item.path)
                    else if (picture(item)) showPicture(item)
                    else if (item.size > 768 * 1024 || item.path.name.endsWith(".zip", true)) actions(item)
                    else viewText(item)
                }
            }
            line.put(iconButton(item.path.name + " 的操作", Icon.MORE, tones.muted) {
                if (!waiting) actions(item)
            }, 46, 46)
            line
        }
    }

    private fun actions(item: ScriptEntry) = with(ui) {
        val path = item.path.value
        val name = item.path.name
        val options = linkedMapOf<String, () -> Unit>()
        if (!item.isDir) {
            if (picture(item)) options["查看图片"] = { showPicture(item) }
            else options["查看文本"] = { viewText(item) }
            options["导出文件"] = {
                check(item.size <= MAX_FILE_BYTES) { "单个文件最多导出 8 MiB" }
                exportPath = path
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_TITLE, name), EXPORT)
            }
            options["复制到…"] = {
                askName("复制到新路径", if (writable) path else name,
                    "输入含文件名的工作区路径，或 shared:/文件名。不会覆盖已有文件。") {
                    change("copy", path, it)
                }
            }
        }
        options["复制脚本路径"] = { copy(path) }
        if (writable) {
            options["重命名"] = { askName("重命名", name) { change("rename", path, it) } }
            options["移动到…"] = {
                askName("移动到新路径", path, "请输入同一工作区内的新路径，包含文件名。授权目录内的移动请保留原名。") {
                    change("move", path, it)
                }
            }
            if (!item.path.shared) {
                options["压缩为 ZIP"] = { askName("压缩为 ZIP", "$name.zip") {
                    change("zip", path, directory.child(it).value)
                } }
                if (!item.isDir && name.endsWith(".zip", true)) {
                    options["解压到…"] = { askName("解压到新文件夹", name.dropLast(4)) {
                        change("unzip", path, directory.child(it).value)
                    } }
                }
            }
            options["删除"] = {
                AlertDialog.Builder(this).setTitle("删除${if (item.isDir) "空目录" else "文件"}？")
                    .setMessage("$path\n\n操作无法撤销，仅能删除文件或空目录。")
                    .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ ->
                        change("delete", path, true)
                    }.show()
            }
        }
        AlertDialog.Builder(this).setTitle(name).setItems(options.keys.toTypedArray()) { _, index ->
            guard(options.values.elementAt(index))
        }.setNegativeButton("取消", null).show()
    }

    private fun askName(title: String, initial: String, detail: String = "", done: (String) -> Unit) = with(ui) {
        val body = column().apply { pad(20, 12) }
        val field = body.put(entry("名称或路径", initial))
        if (detail.isNotEmpty()) body.put(label(detail, 13, tones.muted), top = 9)
        val shown = AlertDialog.Builder(this).setTitle(title).setView(scroll(body))
            .setPositiveButton("确定", null).setNegativeButton("取消", null).show()
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                val name = field.text.toString().trim()
                require(name.isNotEmpty()) { "名称不能为空" }
                done(name)
                shown.dismiss()
            } catch (e: Exception) {
                field.error = e.message ?: "名称无效"
            }
        }
    }

    private fun viewText(item: ScriptEntry) {
        val path = item.path.value
        runFileTask({ call("file.read", JSONArray().put(path)).getString(0) }) { content ->
            require('\u0000' !in content) { "这是二进制文件，请从更多操作中导出" }
            editor(path, content, false)
        }
    }

    private fun showPicture(item: ScriptEntry) {
        runFileTask({
            val bytes = readBytes(item.path.value)
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            val width = opts.outWidth
            val height = opts.outHeight
            require(width in 1..32768 && height in 1..32768) { "无法预览这张图片" }
            opts.inSampleSize = 1
            while (maxOf(width, height) / opts.inSampleSize > 1920) opts.inSampleSize *= 2
            opts.inJustDecodeBounds = false
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                ?: error("无法解码图片")
            bitmap to "$width × $height"
        }) { (bitmap, size) ->
            with(ui) {
                val panel = column().apply { pad(16, 8) }
                panel.put(label(size, 13, tones.muted))
                panel.put(ImageView(this).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(bitmap)
                    contentDescription = item.path.name
                    background = round(tones.page, 12)
                }, h = (resources.configuration.screenHeightDp * 0.55).toInt(), top = 8)
                AlertDialog.Builder(this).setTitle(item.path.name).setView(scroll(panel))
                    .setNegativeButton("关闭", null)
                    .setPositiveButton("复制路径") { _, _ -> copy(item.path.value) }.show()
            }
        }
    }

    private fun editor(path: String, original: String, create: Boolean) = with(ui) {
        val editable = writable && original.toByteArray().size <= 256 * 1024
        val body = column().apply { pad(20, 10) }
        if (!editable) body.put(label("只读 · 仅支持保存 256 KiB 以内的 UTF-8 文本", 13, tones.muted))
        val field = body.put(entry("UTF-8 文本").apply {
            setSingleLine(false)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = emptyArray()
            setText(original)
            gravity = Gravity.TOP or Gravity.START
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setHorizontallyScrolling(false)
            setSelection(0)
            if (!editable) { keyListener = null; setTextIsSelectable(true) }
        }, h = (resources.configuration.screenHeightDp / 2).coerceIn(110, 420), top = 8)
        val builder = AlertDialog.Builder(this).setTitle(path.substringAfterLast('/')).setView(scroll(body))
            .setNegativeButton(if (editable) "取消" else "关闭", null)
        if (editable) builder.setPositiveButton("保存", null)
        val modal = builder.show()
        if (editable) {
            val save = modal.getButton(AlertDialog.BUTTON_POSITIVE)
            save.setOnClickListener {
                val value = field.text.toString()
                if (value.toByteArray().size > 256 * 1024) {
                    field.error = "文件不可超过 256 KiB"
                    return@setOnClickListener
                }
                runFileTask({
                    if (!create) {
                        val current = call("file.read", JSONArray().put(path)).getString(0)
                        check(current == original) { "文件已被修改，请复制文本并重新打开" }
                    }
                    call("file.write", JSONArray().put(path).put(value).put(!create))
                }) {
                    modal.dismiss()
                    load()
                }
            }
        }
    }

    private fun grants() = with(ui) {
        val previous = tree
        val form = column().apply { pad(22, 10) }
        form.put(label("手机脚本、定时任务和已配对电脑运行的脚本均可访问所选目录及其子目录。读写授权还允许修改和删除文件。仅选择专用文件夹，避免授权私人或工作资料。", 14))
        form.put(label("切换目录会撤销旧授权。你可以随时从这里撤销访问，不会删除目录里的文件。", 13, tones.muted), top = 12)
        val write = form.put(CheckBox(this).apply {
            text = "允许修改和删除文件"
            minimumHeight = dp(48)
        }, top = 8)
        val builder = AlertDialog.Builder(this).setTitle("授权脚本访问文件夹").setView(scroll(form))
            .setNegativeButton("取消", null)
            .setPositiveButton("选择文件夹") { _, _ ->
                guard {
                    check(Spy.state == "idle") { "请先停止正在执行的脚本" }
                    val flags = READ or if (write.isChecked) WRITE else 0
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        .addFlags(flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    startActivityForResult(intent, if (write.isChecked) TREE_WRITE else TREE_READ)
                }
            }
        if (previous != null) builder.setNeutralButton("撤销授权") { _, _ ->
            guard {
                release(previous)
                Spy.prefs.edit().remove(TREE_KEY).apply()
                load(ScriptPath.parse("shared:"))
                toast("已撤销目录授权")
            }
        }
        builder.show()
    }

    private fun release(uri: Uri) {
        val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return
        val flags = (if (grant.isReadPermission) READ else 0) or (if (grant.isWritePermission) WRITE else 0)
        if (flags != 0) resolver.releasePersistableUriPermission(uri, flags)
    }

    private fun grantTree(uri: Uri, flags: Int, write: Boolean) {
        check(Spy.state == "idle") { "正在执行脚本，请停止后重新授权" }
        require(uri.scheme == "content" && DocumentsContract.isTreeUri(uri) && (flags and READ) != 0) { "无法读取所选目录" }
        val previous = tree
        val allowWrite = write && (flags and WRITE) != 0
        resolver.takePersistableUriPermission(uri, READ or if (allowWrite) WRITE else 0)
        val persisted = try {
            val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == uri && it.isReadPermission }
                ?: error("该目录不支持持续授权")
            if (!allowWrite && grant.isWritePermission) resolver.releasePersistableUriPermission(uri, WRITE)
            if (previous != null && previous != uri) release(previous)
            grant
        } catch (error: Exception) {
            if (previous != uri) runCatching { release(uri) }.onFailure { error.addSuppressed(it) }
            throw error
        }
        Spy.prefs.edit().putString(TREE_KEY, uri.toString()).apply()
        ui.toast(if (allowWrite && persisted.isWritePermission) "已授权读写" else "已授权只读")
        load(ScriptPath.parse("shared:"))
    }

    fun onResult(request: Int, result: Int, data: Intent?): Boolean {
        if (request !in IMPORT..TREE_WRITE) return false
        val uri = data?.data
        if (result != Activity.RESULT_OK || uri == null) return true
        ui.guard {
            open()
            when (request) {
                TREE_READ, TREE_WRITE -> grantTree(uri, data.flags, request == TREE_WRITE)
                IMPORT -> import(uri)
                EXPORT -> export(uri)
            }
        }
        return true
    }

    private fun import(uri: Uri) {
        runFileTask({
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "导入文件"
            val bytes = checkNotNull(resolver.openInputStream(uri)) { "无法打开文件" }
                .readBounded(MAX_FILE_BYTES) { check(!Thread.currentThread().isInterrupted) }
            name to bytes
        }) { (suggested, bytes) ->
            askName("导入到当前目录", suggested, "文件大小 ${Formatter.formatFileSize(ui, bytes.size.toLong())}，不会覆盖已有文件。") { name ->
                val dest = directory.child(name).value
                runFileTask({ writeBytes(dest, bytes, false) }) { load() }
            }
        }
    }

    private fun export(uri: Uri) {
        val source = exportPath
        require(source.isNotEmpty()) { "未找到原文件" }
        runFileTask({
            val data = readBytes(source)
            checkNotNull(resolver.openOutputStream(uri, "wt")) { "无法写入文件" }.use { it.write(data) }
        }) {
            ui.toast("已导出文件")
            load()
        }
    }
}
