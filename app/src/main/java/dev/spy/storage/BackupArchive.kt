package dev.spy.storage

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.Normalizer
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** ZIP paths are logical names only. Never resolve an archive path against the filesystem. */
internal object BackupArchive {
    const val MAX_FILES = 100
    private const val TOTAL = 16 * 1024 * 1024
    private const val ZIP_LIMIT = 18 * 1024 * 1024

    data class Item(val name: String, val image: Boolean) {
        val path get() = (if (image) "templates/" else "scripts/") + name
        val key get() = Normalizer.normalize(path, Normalizer.Form.NFC).lowercase()
        val limit get() = if (image) 2 * 1024 * 1024 else Library.MAX_CODE
    }

    fun conflicts(items: List<Item>, existing: List<Item>): List<Item> {
        val keys = existing.mapTo(hashSetOf()) { it.key }
        return items.filter { it.key in keys }
    }

    private fun copy(input: InputStream, out: OutputStream, limit: Int) {
        val buffer = ByteArray(16384)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            total += count
            require(total <= limit) { "文件超过大小限制" }
            out.write(buffer, 0, count)
        }
    }

    fun cache(input: InputStream, file: File) {
        file.outputStream().use { copy(input, it, ZIP_LIMIT) }
    }

    fun read(input: InputStream, item: Item): ByteArray {
        val out = ByteArrayOutputStream()
        copy(input, out, item.limit)
        return out.toByteArray()
    }

    fun source(bytes: ByteArray): String {
        val text = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            error("脚本必须是 UTF-8 文本")
        }
        require(!text.startsWith("\u001bLua")) { "不支持 Lua 字节码" }
        Library.codeBytes(text)
        return text
    }

    private fun checkItem(item: Item, seen: MutableSet<String>) {
        Library.validate(item.name, item.image)
        require(seen.add(item.key)) { "ZIP 内有同名文件 ${item.path}" }
        require(seen.size <= MAX_FILES) { "一次最多备份或恢复 $MAX_FILES 个文件" }
    }

    fun pack(file: File, items: List<Item>, load: (Item) -> ByteArray) {
        require(items.isNotEmpty()) { "请至少选择一个文件" }
        val seen = hashSetOf<String>()
        var total = 0
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            for (item in items) {
                checkItem(item, seen)
                val bytes = load(item)
                require(bytes.size <= item.limit) { "文件过大 ${item.path}" }
                total += bytes.size
                require(total <= TOTAL) { "未压缩文件合计超过 16 MiB，请分批导出" }
                zip.putNextEntry(ZipEntry(item.path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    /** Validate every file in a preview pass. Restore reopens the same private snapshot. */
    fun visit(
        file: File,
        checkImage: (Item, ByteArray) -> Unit,
        consume: (Item, ByteArray) -> Unit = { _, _ -> }
    ): List<Item> {
        require(file.length() in 1L..ZIP_LIMIT.toLong()) { "ZIP 为空或超过 18 MiB" }
        val result = mutableListOf<Item>()
        val seen = hashSetOf<String>()
        val folders = hashSetOf<String>()
        var total = 0
        ZipFile(file).use { zip ->
            require(zip.size() <= MAX_FILES + 2) { "ZIP 中条目过多" }
            for (entry in zip.entries()) {
                val path = entry.name
                if (entry.isDirectory) {
                    require(path in setOf("scripts/", "templates/") && folders.add(path) && entry.size == 0L) {
                        "ZIP 只允许 scripts/ 和 templates/ 两个目录"
                    }
                    continue
                }
                val item = when {
                    path.startsWith("scripts/") -> Item(path.removePrefix("scripts/"), false)
                    path.startsWith("templates/") -> Item(path.removePrefix("templates/"), true)
                    else -> error("ZIP 只允许 scripts/ 下的 Lua 和 templates/ 下的 PNG、JPEG")
                }
                checkItem(item, seen)
                require(entry.size in 0L..item.limit.toLong()) { "文件过大 ${item.path}" }
                total += entry.size.toInt()
                require(total <= TOTAL) { "未压缩文件合计超过 16 MiB" }
                val bytes = zip.getInputStream(entry).use { read(it, item) }
                require(bytes.size.toLong() == entry.size && CRC32().apply { update(bytes) }.value == entry.crc) {
                    "文件校验失败 ${item.path}"
                }
                if (item.image) checkImage(item, bytes) else source(bytes)
                result.add(item)
                consume(item, bytes)
            }
        }
        require(result.isNotEmpty()) { "ZIP 中没有可恢复的文件" }
        return result
    }
}
