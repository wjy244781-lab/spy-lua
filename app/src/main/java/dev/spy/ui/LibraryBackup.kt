@file:Suppress("DEPRECATION")
package dev.spy.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import dev.spy.Spy
import dev.spy.storage.BackupArchive
import dev.spy.storage.BackupArchive.Item
import java.io.File
import java.nio.ByteBuffer
import java.time.LocalDate
import java.util.concurrent.Executors

private const val EXPORT = 7210
private const val IMPORT = 7211
private val backupWorker = Executors.newSingleThreadExecutor()
private val MainActivity.transfer get() = getSharedPreferences("library_transfer", Context.MODE_PRIVATE)

private fun MainActivity.present(action: () -> Unit) = runOnUiThread {
    if (!isDestroyed && !isFinishing) guard(action)
}

private fun MainActivity.backgroundBackup(action: () -> Unit) {
    backupWorker.execute {
        try {
            action()
        } catch (e: Exception) {
            present {
                AlertDialog.Builder(this).setTitle("备份或恢复未完成")
                    .setMessage(e.message?.take(1200) ?: "请检查文件格式、访问权限与剩余空间。")
                    .setPositiveButton("知道了", null).show()
            }
        }
    }
}

private fun libraryItems() = Spy.scripts().map { Item(it, false) } + Spy.images().map { Item(it, true) }

private fun checkTemplate(item: Item, bytes: ByteArray) {
    val mime = if (item.name.endsWith(".png", true)) "image/png" else "image/jpeg"
    val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val size = info.size
        require(info.mimeType == mime && size.width in 1..8192 && size.height in 1..8192 &&
            size.width.toLong() * size.height <= 4_000_000) { "模板格式或尺寸无效 ${item.name}" }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize(1, 1)
    }.recycle()
}

internal fun MainActivity.libraryBackup() {
    AlertDialog.Builder(this).setTitle("脚本库备份与恢复")
        .setMessage("只包含已保存的 Lua 源码和 PNG、JPEG 模板。每次最多 100 个文件，合计 16 MiB。请同时选中 require 引用的模块。\n\nZIP 未加密，分享前请检查脚本中的密码与密钥。恢复前会显示清单，禁止覆盖同名文件。")
        .setNegativeButton("取消", null)
        .setNeutralButton("恢复 ZIP") { _, _ -> guard {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
            startActivityForResult(intent, IMPORT)
        } }
        .setPositiveButton("选择并备份") { _, _ -> backgroundBackup {
            val items = libraryItems()
            require(items.isNotEmpty()) { "脚本库中没有可备份的文件" }
            present { selectBackup(items) }
        } }.show()
}

private fun MainActivity.selectBackup(items: List<Item>) {
    val selected = BooleanArray(items.size)
    val modal = AlertDialog.Builder(this).setTitle("选择脚本、模块和模板")
        .setMultiChoiceItems(items.map { it.path }.toTypedArray(), selected) { _, index, on -> selected[index] = on }
        .setNegativeButton("取消", null).setNeutralButton("全选", null)
        .setPositiveButton("导出 ZIP", null).show()
    val all = modal.getButton(AlertDialog.BUTTON_NEUTRAL)
    all.setOnClickListener {
        val checked = !selected.all { it }
        selected.fill(checked)
        selected.indices.forEach { modal.listView.setItemChecked(it, checked) }
        all.text = if (checked) "全不选" else "全选"
    }
    modal.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val chosen = items.filterIndexed { i, _ -> selected[i] }
        if (chosen.size !in 1..BackupArchive.MAX_FILES) {
            toast("请选择 1 到 100 个文件")
            return@setOnClickListener
        }
        modal.dismiss()
        toast("正在打包 ${chosen.size} 个文件")
        backgroundBackup {
            val file = File.createTempFile("library-", ".zip", cacheDir)
            try {
                BackupArchive.pack(file, chosen) { item ->
                    if (item.image) {
                        Spy.image(item.name).inputStream().use { BackupArchive.read(it, item) }
                            .also { checkTemplate(item, it) }
                    } else Spy.read(item.name).encodeToByteArray().also { BackupArchive.source(it) }
                }
                runOnUiThread {
                    if (isDestroyed || isFinishing) file.delete()
                    else guard {
                        transfer.edit().putString("out", file.name).apply()
                        try {
                            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("application/zip").putExtra(Intent.EXTRA_TITLE, "SpyLua-${LocalDate.now()}.zip")
                            startActivityForResult(intent, EXPORT)
                        } catch (e: Exception) {
                            file.delete()
                            throw e
                        }
                    }
                }
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        }
    }
}

internal fun MainActivity.libraryBackupResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
    if (requestCode != EXPORT && requestCode != IMPORT) return false
    val uri = data?.data?.takeIf { resultCode == Activity.RESULT_OK }
    if (requestCode == EXPORT) {
        val path = transfer.getString("out", null)
        transfer.edit().remove("out").apply()
        backgroundBackup {
            val file = path?.let { File(cacheDir, it) }
            try {
                if (uri == null) return@backgroundBackup
                require(file != null && file.isFile) { "临时备份已过期，请重新导出" }
                require(uri.scheme == "content") { "请选择系统文档位置" }
                checkNotNull(contentResolver.openOutputStream(uri, "wt")) { "无法写入 ZIP" }.use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
                present { toast("脚本库备份已导出") }
            } finally {
                file?.delete()
            }
        }
    } else if (uri != null) {
        toast("正在检查 ZIP")
        backgroundBackup {
            require(uri.scheme == "content") { "请选择系统文档中的 ZIP" }
            val file = File.createTempFile("restore-", ".zip", cacheDir)
            try {
                checkNotNull(contentResolver.openInputStream(uri)) { "无法打开 ZIP" }.use { BackupArchive.cache(it, file) }
                val items = BackupArchive.visit(file, ::checkTemplate)
                checkConflicts(items)
                runOnUiThread {
                    if (isDestroyed || isFinishing) file.delete()
                    else guard { confirmRestore(file, items) }
                }
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        }
    }
    return true
}

private fun checkConflicts(items: List<Item>) {
    val duplicates = BackupArchive.conflicts(items, libraryItems())
    require(duplicates.isEmpty()) {
        "发现 ${duplicates.size} 个同名文件，已停止恢复。请自行重命名并检查 require 和模板引用。\n\n" +
            duplicates.take(10).joinToString("\n") { it.path }
    }
}

private fun MainActivity.confirmRestore(file: File, items: List<Item>) {
    var restoring = false
    AlertDialog.Builder(this).setTitle("恢复 ${items.size} 个文件？")
        .setMessage("只导入以下文件。不会执行脚本、恢复授权或创建定时任务。请先核实来源，运行前检查源码。\n\n" +
            items.joinToString("\n") { it.path })
        .setNegativeButton("取消", null)
        .setOnDismissListener { if (!restoring) file.delete() }
        .setPositiveButton("确认恢复") { _, _ ->
            restoring = true
            backgroundBackup {
                var count = 0
                try {
                    checkConflicts(items)
                    BackupArchive.visit(file, ::checkTemplate) { item, bytes ->
                        if (item.image) Spy.saveImage(item.name, bytes, overwrite = false)
                        else Spy.save(item.name, BackupArchive.source(bytes), overwrite = false)
                        count++
                    }
                    present { toast("已恢复 $count 个文件") }
                } catch (e: Exception) {
                    error("已恢复 $count 个文件，其余文件未导入。\n" + (e.message ?: "请检查存储空间"))
                } finally {
                    file.delete()
                }
            }
        }.show()
}
