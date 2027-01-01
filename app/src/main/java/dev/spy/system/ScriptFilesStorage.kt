package dev.spy.system

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

internal const val MAX_FILE_BYTES = 8 * 1024 * 1024
internal const val MAX_FILE_ROWS = 512

/** The string after 'shared:' is a path of display names, never a URI or document id. */
internal class ScriptPath private constructor(val shared: Boolean, val parts: List<String>) {
    val root get() = parts.isEmpty()
    val name get() = parts.lastOrNull() ?: if (shared) "已授权目录" else "脚本工作区"
    val value get() = (if (shared) "shared:" + (if (root) "" else "/") else "") + parts.joinToString("/")
    val parent get() = if (root) error("不允许修改根目录") else ScriptPath(shared, parts.dropLast(1))

    fun child(name: String): ScriptPath {
        require(name.isNotBlank() && name != "." && name != ".." &&
            name == name.trim() && name.none { it.isISOControl() || it in "\\/:*?\"<>|" } &&
            name.encodeToByteArray(throwOnInvalidSequence = true).size <= 255) { "文件名无效或过长" }
        val next = ScriptPath(shared, parts + name)
        require(next.parts.size <= 32 && next.value.toByteArray().size <= 768) { "路径过长或超过 32 层" }
        return next
    }

    fun contains(other: ScriptPath): Boolean = shared == other.shared && other.parts.take(parts.size) == parts

    companion object {
        fun parse(raw: String): ScriptPath {
            require(raw.length <= 768) { "路径过长" }
            val shared = raw == "shared:" || raw.startsWith("shared:/")
            val root = ScriptPath(shared, emptyList())
            if (raw.isEmpty() || raw == "shared:") return root
            val path = if (shared) raw.removePrefix("shared:/") else raw
            return path.split('/').fold(root) { parent, part -> parent.child(part) }
        }
    }
}

internal data class ScriptEntry(
    val path: ScriptPath,
    val isDir: Boolean,
    val size: Long,
    val modified: Long
)

internal interface FileArea {
    fun stat(path: ScriptPath): ScriptEntry?
    fun list(path: ScriptPath): List<ScriptEntry>
    fun mkdir(path: ScriptPath)
    fun read(path: ScriptPath, limit: Int): ByteArray
    fun write(path: ScriptPath, data: ByteArray, overwrite: Boolean)
    fun move(from: ScriptPath, to: ScriptPath)
    fun delete(path: ScriptPath)
}

/** Never trust a document provider's size metadata or a ZIP entry's declared length. */
internal fun InputStream.copyBounded(out: OutputStream, limit: Int, checkpoint: () -> Unit): Int {
    val bytes = ByteArray(32 * 1024)
    var copied = 0
    while (true) {
        checkpoint()
        val count = read(bytes)
        if (count < 0) return copied
        require(count <= limit - copied) { "文件内容超过允许大小" }
        out.write(bytes, 0, count)
        copied += count
    }
}

internal fun InputStream.readBounded(limit: Int, checkpoint: () -> Unit): ByteArray = use {
    val out = ByteArrayOutputStream()
    copyBounded(out, limit, checkpoint)
    out.toByteArray()
}

internal class PrivateArea(files: File, private val checkpoint: () -> Unit) : FileArea {
    private val base = files.canonicalFile
    private val root = File(base, "workspace")
    private val scratch = File(base, ".workspace-temp")

    init {
        for (folder in listOf(root, scratch)) {
            check(!Files.isSymbolicLink(folder.toPath())) { "禁止符号链接" }
            if (!folder.exists()) Files.createDirectory(folder.toPath())
            check(folder.isDirectory) { "工作目录不可用" }
        }
    }

    internal fun file(path: ScriptPath): File {
        require(!path.shared) { "此操作仅支持私有工作区" }
        var file = root
        for (part in path.parts) {
            file = File(file, part)
            require(!Files.isSymbolicLink(file.toPath())) { "不支持符号链接" }
        }
        return file
    }

    override fun stat(path: ScriptPath): ScriptEntry? {
        val local = file(path).toPath()
        if (Files.notExists(local, LinkOption.NOFOLLOW_LINKS)) return null
        val meta = Files.readAttributes(local, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        require(meta.isDirectory || meta.isRegularFile) { "仅支持普通文件和目录" }
        return ScriptEntry(path, meta.isDirectory, if (meta.isDirectory) 0 else meta.size(), meta.lastModifiedTime().toMillis())
    }

    override fun list(path: ScriptPath): List<ScriptEntry> {
        require(stat(path)?.isDir == true) { "找不到目录" }
        val rows = ArrayList<ScriptEntry>()
        Files.newDirectoryStream(file(path).toPath()).use { stream ->
            for (item in stream) {
                checkpoint()
                require(rows.size < MAX_FILE_ROWS) { "目录内容超过 $MAX_FILE_ROWS 项" }
                rows += stat(path.child(item.fileName.toString())) ?: error("文件已变更，请刷新")
            }
        }
        return rows
    }

    private fun destination(path: ScriptPath, overwrite: Boolean, movingFrom: ScriptPath? = null): File {
        val parent = path.parent
        require(stat(parent)?.isDir == true) { "请先创建父目录" }
        val old = stat(path)
        require(old == null || (overwrite && !old.isDir)) { "目标已存在，覆盖文件请显式传入 true" }
        // Count directory entries only when the operation consumes a new slot.
        if (old == null && movingFrom?.parent?.value != parent.value) {
            Files.newDirectoryStream(file(parent).toPath()).use { entries ->
                var count = 0
                for (entry in entries) {
                    if (count % 32 == 0) checkpoint()
                    require(++count < MAX_FILE_ROWS) { "目标目录已满，最多 $MAX_FILE_ROWS 项" }
                }
            }
        }
        return file(path)
    }

    override fun mkdir(path: ScriptPath) {
        Files.createDirectory(destination(path, false).toPath())
    }

    override fun read(path: ScriptPath, limit: Int): ByteArray {
        val entry = stat(path) ?: error("找不到文件")
        require(!entry.isDir && entry.size <= limit) { "请提供不超过 $limit 字节的文件" }
        return Files.newInputStream(file(path).toPath(), LinkOption.NOFOLLOW_LINKS).readBounded(limit, checkpoint)
    }

    /** Same-filesystem publish. Only our unpublished, freshly created staging paths are cleaned up. */
    internal fun stage(path: ScriptPath, directory: Boolean, overwrite: Boolean, produce: (File) -> Unit) {
        val dst = destination(path, overwrite)
        val temp = if (directory) Files.createTempDirectory(scratch.toPath(), "extract-").toFile()
            else File.createTempFile("stage-", ".part", scratch)
        try {
            produce(temp)
            checkpoint()
            destination(path, overwrite)
            Files.move(temp.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            if (temp.exists()) temp.deleteRecursively()
        }
    }

    override fun write(path: ScriptPath, data: ByteArray, overwrite: Boolean) {
        require(data.size <= MAX_FILE_BYTES) { "文件过大" }
        stage(path, false, overwrite) { temp -> temp.outputStream().use { it.write(data); it.fd.sync() } }
    }

    override fun move(from: ScriptPath, to: ScriptPath) {
        require(!from.root && !from.contains(to)) { "不能移动根目录或移入自身" }
        val source = stat(from) ?: error("找不到源文件")
        val dst = destination(to, false, from)
        if (source.isDir && (to.parts.size > from.parts.size || to.value.toByteArray().size > from.value.toByteArray().size)) {
            validateMovedChildren(from, to)
        }
        checkpoint()
        Files.move(file(from).toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private fun validateMovedChildren(from: ScriptPath, to: ScriptPath) {
        for (item in list(from)) {
            val newPath = to.child(item.path.name)
            if (item.isDir) validateMovedChildren(item.path, newPath)
        }
    }

    override fun delete(path: ScriptPath) {
        require(!path.root) { "不允许删除根目录" }
        require(stat(path) != null) { "文件不存在" }
        checkpoint()
        Files.delete(file(path).toPath()) // Fails if this is a non-empty directory.
    }
}
