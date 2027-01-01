package dev.spy.system

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import android.webkit.MimeTypeMap
import java.io.IOException

/** Only display names returned by the selected tree are traversed. No filesystem paths or arbitrary URIs. */
internal class SharedArea(
    private val resolver: ContentResolver,
    private val tree: Uri,
    private val signal: CancellationSignal,
    private val checkpoint: () -> Unit
) : FileArea {
    private data class Node(val id: String, val name: String, val isDir: Boolean, val size: Long,
                            val modified: Long, val flags: Int) {
        fun entry(path: ScriptPath) = ScriptEntry(path, isDir, if (isDir) 0 else size, modified)
        fun supports(flag: Int) {
            check(flags and flag != 0) { "该存储服务不支持所选操作" }
        }
    }

    private val columns = arrayOf(Doc.COLUMN_DOCUMENT_ID, Doc.COLUMN_DISPLAY_NAME,
        Doc.COLUMN_MIME_TYPE, Doc.COLUMN_SIZE, Doc.COLUMN_LAST_MODIFIED, Doc.COLUMN_FLAGS)

    init {
        require(tree.scheme == ContentResolver.SCHEME_CONTENT && Docs.isTreeUri(tree)) { "授权目录格式错误" }
        permit(false)
    }

    private fun permit(write: Boolean) {
        checkpoint()
        val grant = resolver.persistedUriPermissions.firstOrNull { it.uri == tree }
        check(grant != null && grant.isReadPermission) { "目录授权失效，请重新选择" }
        if (write) check(grant.isWritePermission) { "共享目录为只读，请重新选择并允许写入" }
    }

    private val root = Node(Docs.getTreeDocumentId(tree), "", true, 0L, 0L, 0)
    private fun doc(id: String) = Docs.buildDocumentUriUsingTree(tree, id)
    private fun children(id: String) = Docs.buildChildDocumentsUriUsingTree(tree, id)
    private fun query(uri: Uri, match: String? = null, firstOnly: Boolean = false, browsing: Boolean = false): List<Node> {
        checkpoint()
        val entries = ArrayList<Node>()
        val names = HashSet<String>()
        val cursor = resolver.query(uri, columns, null, null, null, signal) ?: error("目录暂时不可用")
        cursor.use {
            val indices = columns.map { name -> cursor.getColumnIndexOrThrow(name) }
            var count = 0
            while (cursor.moveToNext()) {
                if (count++ % 32 == 0) checkpoint()
                require(count <= 8192) { "授权目录内容过多，请选择更小的目录" }
                val name = cursor.getString(indices[1]).orEmpty()
                if (match != null && match != name) continue
                if (!browsing) check(names.add(name)) { "目录存在重名文件，无法安全定位" }
                val id = cursor.getString(indices[0]) ?: error("文件标识不可用")
                val isDir = cursor.getString(indices[2]) == Doc.MIME_TYPE_DIR
                val size = if (cursor.isNull(indices[3])) -1L else cursor.getLong(indices[3])
                val modified = if (cursor.isNull(indices[4])) 0L else cursor.getLong(indices[4])
                entries += Node(id, name, isDir, size, modified, cursor.getInt(indices[5]))
                if (firstOnly) break
                require(browsing || entries.size <= MAX_FILE_ROWS) { "目录内容超过 $MAX_FILE_ROWS 项" }
            }
            check(!cursor.extras.getBoolean(Docs.EXTRA_LOADING, false)) { "目录正在加载，请稍后重试" }
            check(cursor.extras.getString(Docs.EXTRA_ERROR) == null) { "存储服务无法列出目录" }
        }
        return entries
    }

    private fun lookup(path: ScriptPath): Node? {
        require(path.shared)
        if (path.root) return query(doc(root.id)).singleOrNull()
        var node = root
        val ancestry = hashSetOf(root.id)
        for (name in path.parts) {
            require(node.isDir) { "父路径不是目录" }
            node = query(children(node.id), name).singleOrNull() ?: return null
            check(ancestry.add(node.id)) { "无法访问循环引用的文档" }
        }
        return node
    }

    private fun node(path: ScriptPath) = lookup(path) ?: error("共享文件不存在")
    private fun directory(path: ScriptPath) = node(path).also { require(it.isDir) { "所选路径不是目录" } }

    override fun stat(path: ScriptPath) = lookup(path)?.entry(path)

    override fun list(path: ScriptPath): List<ScriptEntry> =
        query(children(directory(path).id)).map { it.entry(path.child(it.name)) }

    /** A large tree or an unrepresentable external name must not hide the other usable documents. */
    fun browse(path: ScriptPath): DirectoryView {
        val items = query(children(directory(path).id), browsing = true)
        val byName = items.groupingBy { it.name }.eachCount()
        val entries = items.mapNotNull { item ->
            if (byName[item.name] != 1) return@mapNotNull null
            val child = try { path.child(item.name) } catch (_: IllegalArgumentException) {
                return@mapNotNull null
            } catch (_: java.nio.charset.CharacterCodingException) {
                return@mapNotNull null
            }
            item.entry(child)
        }
        return DirectoryView(entries, items.size - entries.size)
    }

    private fun returned(uri: Uri?, expected: ScriptPath): Uri {
        requireNotNull(uri) { "存储服务未完成操作" }
        check(uri.authority == tree.authority) { "文档来源与授权目录不一致" }
        val resolved = doc(Docs.getDocumentId(uri))
        val actual = query(resolved).singleOrNull() ?: error("无法验证文档名称，请刷新目录")
        check(actual.name == expected.name) { "存储服务调整了文件名，请刷新目录" }
        return resolved
    }

    private fun create(path: ScriptPath, isDirectory: Boolean): Uri {
        val parent = directory(path.parent)
        parent.supports(Doc.FLAG_DIR_SUPPORTS_CREATE)
        val extension = path.name.substringAfterLast('.', "").lowercase()
        val mime = if (isDirectory) Doc.MIME_TYPE_DIR else
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        permit(true)
        return returned(Docs.createDocument(resolver, doc(parent.id), mime, path.name), path)
    }

    override fun mkdir(path: ScriptPath) {
        require(!path.root && lookup(path) == null) { "目录或文件已存在" }
        create(path, true)
    }

    override fun read(path: ScriptPath, limit: Int): ByteArray = readNode(node(path), limit)

    private fun readNode(source: Node, limit: Int): ByteArray {
        require(!source.isDir && source.size <= limit) { "请提供不超过 $limit 字节的文件" }
        val fd = resolver.openAssetFileDescriptor(doc(source.id), "r", signal) ?: error("无法读取文件")
        return fd.use { it.createInputStream().readBounded(limit, checkpoint) }
    }

    private fun replace(uri: Uri, data: ByteArray, cancellation: CancellationSignal?) {
        val file = resolver.openFileDescriptor(uri, "wt", cancellation) ?: error("存储服务无法写入文件")
        ParcelFileDescriptor.AutoCloseOutputStream(file).use { it.write(data) }
    }

    override fun write(path: ScriptPath, data: ByteArray, overwrite: Boolean) {
        require(!path.root && data.size <= MAX_FILE_BYTES) { "根目录不可写，单个文件最多 8 MiB" }
        permit(true)
        val old = lookup(path)
        require(old == null || (!old.isDir && overwrite)) { "目标已存在，覆盖文件请显式传入 true" }
        old?.supports(Doc.FLAG_SUPPORTS_WRITE)
        // SAF has no universal atomic replace. Keep a bounded backup for a failed provider write.
        val backup = old?.let { readNode(it, MAX_FILE_BYTES) }
        permit(true)
        val uri = if (old == null) create(path, false) else doc(old.id)
        try {
            replace(uri, data, signal)
        } catch (e: Exception) {
            val recovered = runCatching {
                if (backup == null) check(Docs.deleteDocument(resolver, uri))
                else replace(uri, backup, null)
            }.isSuccess
            if (!recovered) error("写入失败，自动恢复未完成，请检查原文件")
            throw IOException("共享文件写入失败", e)
        }
    }

    override fun move(from: ScriptPath, to: ScriptPath) {
        require(!from.root && !to.root && !from.contains(to)) { "不能移动根目录或移入自身" }
        val source = node(from)
        val sameParent = from.parent.value == to.parent.value
        require(sameParent || from.name == to.name) { "共享目录移动时请保留原名，之后再重命名" }
        require(lookup(to) == null) { "目标已存在" }
        if (sameParent) {
            source.supports(Doc.FLAG_SUPPORTS_RENAME)
            permit(true)
            returned(Docs.renameDocument(resolver, doc(source.id), to.name), to)
        } else {
            source.supports(Doc.FLAG_SUPPORTS_MOVE)
            val src = doc(directory(from.parent).id)
            val dst = doc(directory(to.parent).id)
            permit(true)
            returned(Docs.moveDocument(resolver, doc(source.id), src, dst), to)
        }
    }

    override fun delete(path: ScriptPath) {
        require(!path.root) { "不能删除授权目录" }
        val source = node(path)
        source.supports(Doc.FLAG_SUPPORTS_DELETE)
        if (source.isDir) {
            require(query(children(source.id), firstOnly = true).isEmpty()) { "仅允许删除空目录" }
        }
        permit(true)
        check(Docs.deleteDocument(resolver, doc(source.id))) { "存储服务未能删除文件" }
    }
}
