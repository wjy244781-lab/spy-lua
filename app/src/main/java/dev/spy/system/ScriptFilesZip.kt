package dev.spy.system

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Extract regular data only. Never honor links, executable bits or archive-supplied absolute paths. */
internal class ScriptZip(private val area: PrivateArea, private val checkpoint: () -> Unit) {
    private companion object {
        const val MAX_RAW = 16 * 1024 * 1024
        const val MAX_ARCHIVE = 8 * 1024 * 1024
        const val MAX_ITEMS = 512
    }

    fun pack(from: ScriptPath, to: ScriptPath) {
        require(!from.shared && !to.shared && !from.contains(to)) { "压缩包需放在源目录之外" }
        val source = area.stat(from) ?: error("找不到源文件")
        var entries = 0
        var remaining = MAX_RAW
        area.stage(to, false, false) { temp ->
            ZipOutputStream(temp.outputStream().buffered()).use { zip ->
                fun add(entry: ScriptEntry, relative: String) {
                    checkpoint()
                    require(++entries <= MAX_ITEMS) { "压缩内容超过 $MAX_ITEMS 项" }
                    zip.putNextEntry(ZipEntry(if (entry.isDir) "$relative/" else relative))
                    if (!entry.isDir) {
                        require(entry.size <= remaining) { "压缩前的总内容不能超过 16 MiB" }
                        val file = area.file(entry.path).toPath()
                        Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use {
                            remaining -= it.copyBounded(zip, remaining, checkpoint)
                        }
                    }
                    zip.closeEntry()
                    if (entry.isDir) {
                        for (child in area.list(entry.path)) add(child, relative + "/" + child.path.name)
                    }
                }
                if (source.isDir) {
                    for (child in area.list(from)) add(child, child.path.name)
                } else add(source, source.path.name)
            }
            require(temp.length() <= MAX_ARCHIVE) { "压缩结果超过 8 MiB" }
        }
    }

    fun extract(from: ScriptPath, to: ScriptPath) {
        require(!from.shared && !to.shared) { "解压仅支持私有工作区" }
        val source = area.stat(from) ?: error("压缩文件不存在")
        require(!source.isDir && source.size <= MAX_ARCHIVE) { "压缩文件必须小于等于 8 MiB" }
        area.stage(to, true, false) { temp ->
            ZipFile(area.file(from)).use { zip ->
                require(zip.size() <= MAX_ITEMS) { "解压内容超过 $MAX_ITEMS 项" }
                val seen = hashSetOf<String>()
                val allocated = hashSetOf<String>()
                var remaining = MAX_RAW
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    checkpoint()
                    val entry = entries.nextElement()
                    val name = if (entry.isDirectory) entry.name.removeSuffix("/") else entry.name
                    val relative = ScriptPath.parse(name)
                    require(!relative.root && !relative.shared && seen.add(relative.value)) { "压缩包包含无效或重复路径" }
                    var dst = temp
                    var path = to
                    for ((i, segment) in relative.parts.withIndex()) {
                        path = path.child(segment)
                        allocated.add(path.value)
                        require(allocated.size <= MAX_ITEMS) { "解压内容超过 $MAX_ITEMS 项" }
                        dst = File(dst, segment)
                        if (i < relative.parts.lastIndex || entry.isDirectory) {
                            if (!dst.exists()) Files.createDirectory(dst.toPath())
                            require(Files.isDirectory(dst.toPath(), LinkOption.NOFOLLOW_LINKS)) { "路径与已有文件冲突" }
                        }
                    }
                    if (entry.isDirectory) {
                        require(entry.size == 0L) { "目录项包含意外数据" }
                        continue
                    }
                    require(entry.size in 0..remaining.toLong()) { "解压后的总内容不能超过 16 MiB" }
                    Files.createFile(dst.toPath())
                    CheckedInputStream(zip.getInputStream(entry), CRC32()).use { input ->
                        val size = dst.outputStream().use { input.copyBounded(it, remaining, checkpoint) }
                        require(size.toLong() == entry.size && input.checksum.value == entry.crc) { "ZIP 数据校验失败" }
                        remaining -= size
                    }
                }
            }
        }
    }
}
