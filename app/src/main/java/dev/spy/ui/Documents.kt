@file:Suppress("DEPRECATION")
package dev.spy.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.ImageView
import dev.spy.Spy
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

private const val OPEN_LUA = 101
private const val OPEN_IMAGE = 102
private const val EXPORT_LUA = 103
private val documents = Executors.newSingleThreadExecutor()

internal fun MainActivity.openDocument(image: Boolean) {
    guard {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = if (image) "image/*" else "*/*"
        if (image) intent.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/png", "image/jpeg"))
        startActivityForResult(intent, if (image) OPEN_IMAGE else OPEN_LUA)
    }
}

internal fun MainActivity.exportFile(name: String) {
    guard {
        exportName = name
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name)
        startActivityForResult(intent, EXPORT_LUA)
    }
}

private fun MainActivity.readBytes(uri: Uri, image: Boolean): ByteArray {
    val limit = if (image) 2 * 1024 * 1024 else 256 * 1024
    val data = ByteArrayOutputStream()
    checkNotNull(contentResolver.openInputStream(uri)) { "无法打开文件" }.use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            require(data.size() + size <= limit) {
                if (image) "图片最大为 2 MiB" else "脚本最大为 256 KiB"
            }
            data.write(buffer, 0, size)
        }
    }
    return data.toByteArray()
}

internal fun MainActivity.documentResult(request: Int, uri: Uri) {
    if (request !in listOf(OPEN_LUA, OPEN_IMAGE, EXPORT_LUA)) return
    val file = exportName
    documents.execute {
        try {
            if (request == EXPORT_LUA) {
                val data = Spy.read(file).toByteArray()
                checkNotNull(contentResolver.openOutputStream(uri, "wt")) { "无法写入文件" }.use { it.write(data) }
                runOnUiThread { if (!isDestroyed) toast("已导出 $file") }
                return@execute
            }
            val title = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            val bytes = readBytes(uri, request == OPEN_IMAGE)
            if (request == OPEN_IMAGE) {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                val suffix = title?.substringAfterLast('.', "").orEmpty()
                val ext = when (options.outMimeType) {
                    "image/png" -> if (suffix.equals("png", true)) ".$suffix" else ".png"
                    "image/jpeg" -> if (suffix.lowercase() in listOf("jpg", "jpeg")) ".$suffix" else ".jpg"
                    else -> error("请选择 PNG 或 JPEG 图片")
                }
                val stem = title?.substringBeforeLast('.')?.take(70).orEmpty().ifBlank { "模板" }
                runOnUiThread {
                    if (!isDestroyed && !isFinishing) nameImage(stem, ext, bytes)
                }
            } else {
                val source = try {
                    bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
                } catch (_: java.nio.charset.CharacterCodingException) {
                    error("请选择 UTF-8 编码的 Lua 源文件")
                }
                require('\u0000' !in source) { "请选择 Lua 文本文件" }
                val suggested = title?.substringBeforeLast('.') ?: "导入脚本"
                runOnUiThread {
                    if (!isDestroyed && !isFinishing) beforeSwitch { newFile(source, suggested) }
                }
            }
        } catch (e: Exception) {
            runOnUiThread { if (!isDestroyed) toast(e.message ?: "无法读写文件") }
        }
    }
}

private fun MainActivity.nameImage(stem: String, extension: String, bytes: ByteArray) {
    val names = Spy.images()
    var unique = stem
    var index = 2
    while ("$unique$extension" in names) unique = "$stem" + index++
    val field = entry("图片名称", unique)
    val form = column().apply {
        pad(22, 10)
        put(field)
        put(label("自动添加 $extension 后缀", 13, tones.muted), top = 8)
    }
    val dialog = AlertDialog.Builder(this).setTitle("导入模板图片").setView(form)
        .setNegativeButton("取消", null).setPositiveButton("导入", null).show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        try {
            val base = field.text.toString().trim().removeSuffix(extension)
            require(base.isNotEmpty()) { "请输入名称" }
            val name = base + extension
            require(name !in Spy.images()) { "已有同名图片" }
            Spy.saveImage(name, bytes)
            dialog.dismiss()
            imageLibrary()
        } catch (e: Exception) {
            field.error = e.message ?: "导入失败"
        }
    }
}

internal fun MainActivity.imageLibrary() {
    val list = column().apply { pad(20, 6) }
    list.put(label("支持 PNG 或 JPEG，每张最多 2 MiB、400 万像素。点图片可复制对应的 findImage 调用。", 14, tones.muted).apply { pad(0, 12) })
    val dialog = AlertDialog.Builder(this).setTitle("模板图片").setView(scroll(list))
        .setPositiveButton("导入图片") { _, _ -> openDocument(true) }
        .setNegativeButton("关闭", null).create()
    val names = Spy.images()
    if (names.isEmpty()) list.put(label("暂时没有模板", 15).apply { gravity = Gravity.CENTER; pad(0, 25) })
    names.forEach { name ->
        val item = row().apply { pad(0, 5) }
        val thumb = item.put(ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = round(tones.page, 8)
        }, 56, 56)
        val text = item.put(label(name, 14).oneLine(), 0, weight = 1f, start = 10)
        item.action {
            val safe = name.replace("\\", "\\\\").replace("'", "\\'")
            copy("local x, y = findImage('$safe', 0.9)")
        }
        item.put(iconButton("删除 $name", Icon.CLEAR, tones.danger) {
            AlertDialog.Builder(this).setTitle("删除模板？")
                .setMessage("引用 $name 的脚本将无法再使用这张图片。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除") { _, _ ->
                    guard {
                        Spy.deleteImage(name)
                        dialog.dismiss()
                        imageLibrary()
                    }
                }.show()
        }, 44, 46)
        list.rule()
        list.put(item)
        documents.execute {
            val bitmap = runCatching {
                val path = Spy.image(name).absolutePath
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, options)
                val side = maxOf(options.outWidth, options.outHeight)
                while (side / options.inSampleSize.coerceAtLeast(1) > 255) {
                    options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                }
                options.inJustDecodeBounds = false
                BitmapFactory.decodeFile(path, options)
            }.getOrNull()
            runOnUiThread {
                if (!isDestroyed && dialog.isShowing) {
                    if (bitmap == null) text.setTextColor(tones.danger) else thumb.setImageBitmap(bitmap)
                }
            }
        }
    }
    dialog.show()
}
