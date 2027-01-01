package dev.spy.storage

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import android.util.AtomicFile
import java.io.File

internal class Library(root: File, private val packaged: AssetManager? = null) {
    private val scripts = File(root, "scripts").apply { mkdirs() }
    private val images = File(root, "templates").apply { mkdirs() }
    private val bundledImages by lazy { packaged?.list("project/templates").orEmpty().toSet() }
    private val expanded = mutableSetOf<String>()
    private val projectCache = File(root, "project-templates")

    companion object {
        const val MAX_CODE = 256 * 1024

        fun validate(name: String, image: Boolean = false) {
            require(name == name.trim() && name.length in 1..80 && name.first() != '.' &&
                !name.substringBefore('.').uppercase().matches(Regex("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) &&
                name.none { it.isISOControl() || it in "/\\:*?\"<>|" } &&
                name.toByteArray().size <= 240) { "文件名不能包含路径、特殊符号或首尾空白，最多 80 字" }
            val ext = name.substringAfterLast('.', "")
            if (image) require(ext.lowercase() in listOf("png","jpeg","jpg")) { "只支持 PNG 或 JPEG" }
            else require(ext == "lua") { "脚本名需要以 .lua 结尾" }
        }

        fun codeBytes(text: String): ByteArray = text.encodeToByteArray().also {
            require(it.size <= MAX_CODE) { "脚本超过 256 KiB" }
            require('\u0000' !in text) { "脚本中包含二进制内容" }
        }
    }

    private fun script(name: String): File {
        check(packaged == null) { "独立应用的脚本随安装包更新" }
        validate(name)
        return File(scripts, name)
    }

    @Synchronized fun image(name: String): File {
        validate(name, true)
        if (name !in bundledImages) return File(images, name)
        // Vision uses a file descriptor. Refresh on first use in each process so an
        // upgrade can safely replace a template without touching user-created images.
        val file = File(projectCache, name)
        if (name !in expanded || !file.isFile) {
            projectCache.mkdirs()
            write(file, checkNotNull(packaged).open("project/templates/$name").use { it.readBytes() })
            expanded += name
        }
        return file
    }

    @Synchronized fun names(image: Boolean = false): List<String> {
        if (packaged != null && !image) return listOf("main.lua")
        val folder = if (image) images else scripts
        val names = folder.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".new") }.map { it.name }
        return (if (image) names.union(bundledImages) else names).sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    private fun write(file: File, data: ByteArray) {
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(data)
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
            throw e
        }
    }

    @Synchronized fun read(name: String): String {
        if (packaged != null) {
            validate(name)
            return packaged.open("project/scripts/$name").bufferedReader().use { it.readText() }
        }
        val file = script(name)
        require(file.isFile) { "找不到脚本 $name" }
        return AtomicFile(file).readFully().decodeToString()
    }

    @Synchronized fun save(name: String, text: String, overwrite: Boolean = true) {
        val file = script(name)
        require(overwrite || !file.exists()) { "同名脚本已存在，请更换名称" }
        write(file, codeBytes(text))
    }

    @Synchronized fun saveImage(name: String, data: ByteArray, overwrite: Boolean = true) {
        check(name !in bundledImages) { "内置模板为只读，请另存为新名称" }
        val file = image(name)
        require(overwrite || !file.exists()) { "同名模板已存在，请更换名称" }
        require(data.size in 1..2 * 1024 * 1024) { "图片需小于 2 MiB" }
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, info)
        require(info.outMimeType in listOf("image/png", "image/jpeg") &&
            info.outWidth in 1..8192 && info.outHeight in 1..8192 &&
            info.outWidth.toLong() * info.outHeight <= 4_000_000) { "图片损坏或超过 400 万像素" }
        write(file, data)
    }

    @Synchronized fun delete(name: String, image: Boolean = false) {
        check(!image || name !in bundledImages) { "内置模板为只读" }
        val file = if (image) image(name) else script(name)
        check(file.delete()) { "无法删除 $name" }
    }

    @Synchronized fun rename(old: String, new: String) {
        if (old == new) return
        val dest = script(new)
        require(!dest.exists()) { "同名脚本已存在" }
        check(script(old).renameTo(dest)) { "无法重命名" }
    }
}
