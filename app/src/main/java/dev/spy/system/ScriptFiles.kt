package dev.spy.system

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.file.DirectoryNotEmptyException
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal data class DirectoryView(val entries: List<ScriptEntry>, val skipped: Int = 0)
private val byFolderThenName = compareByDescending<ScriptEntry> { it.isDir }.thenBy { it.path.name }

/** One serialization point for Studio, local Lua and the file browser. Call from a worker thread. */
class ScriptFiles(context: Context, private val tree: Uri?, private val check: () -> Unit) {
    private val app = context.applicationContext

    private companion object {
        val io = ThreadPoolExecutor(1, 1, 15L, TimeUnit.SECONDS, ArrayBlockingQueue(8),
            { task -> Thread(task, "Spy-Files") }).apply { allowCoreThreadTimeOut(true) }
    }

    fun call(op: String, args: JSONArray): JSONArray = submit { invoke(op, args) }

    internal fun browse(path: ScriptPath): DirectoryView = submit {
        val store = area(path)
        val view = if (store is SharedArea) store.browse(path) else DirectoryView(store.list(path))
        view.copy(entries = view.entries.sortedWith(byFolderThenName))
    }

    fun readBytes(path: String): ByteArray = submit {
        val source = ScriptPath.parse(path)
        area(source).read(source, MAX_FILE_BYTES)
    }

    fun writeBytes(path: String, data: ByteArray, overwrite: Boolean) {
        require(data.size <= MAX_FILE_BYTES) { "文件不能超过 8 MiB" }
        submit {
            val dest = ScriptPath.parse(path)
            area(dest).write(dest, data, overwrite)
        }
    }

    // SAF providers may be remote. Bound the caller's wait and cancel ongoing provider queries.
    private fun <T> submit(task: Session.() -> T): T {
        check()
        val signal = CancellationSignal()
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        val session = Session(app, tree, signal) {
            check()
            check(!signal.isCanceled && !Thread.currentThread().isInterrupted) { "文件操作已取消" }
            check(System.nanoTime() < end) { "文件操作超时" }
        }
        val future = try {
            io.submit(Callable { session.perform(task) })
        } catch (_: RejectedExecutionException) {
            error("文件服务繁忙，请稍后重试")
        }
        try {
            while (true) {
                check()
                try {
                    return future.get(100, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    check(System.nanoTime() < end) { "文件操作超时" }
                }
            }
        } catch (e: ExecutionException) {
            when (val cause = e.cause) {
                is CharacterCodingException -> error("内容不是有效 UTF-8，请使用 file.readBase64")
                is DirectoryNotEmptyException -> error("仅允许删除空目录")
                is SecurityException -> error("目录授权失效或权限不足，请重新授权")
                is IOException -> error("文件操作失败，请检查空间、目录和存储服务")
                is Exception -> throw cause
                else -> throw e
            }
        } finally {
            if (!future.isDone) {
                future.cancel(true)
                signal.cancel()
            }
        }
    }

    private class Session(
        context: Context,
        tree: Uri?,
        signal: CancellationSignal,
        val checkpoint: () -> Unit,
    ) {
        val local by lazy { PrivateArea(context.filesDir, checkpoint) }
        private val shared by lazy {
            SharedArea(context.contentResolver, tree ?: error("请先在工具中授权共享目录"), signal, checkpoint)
        }

        fun <T> perform(task: Session.() -> T): T {
            checkpoint()
            return task()
        }

        fun area(path: ScriptPath): FileArea = if (path.shared) shared else local

        private fun ScriptEntry.row(): JSONObject = JSONObject()
            .put("name", path.name).put("path", path.value).put("isDir", isDir)
            .put("size", size).put("modified", modified)

        fun invoke(op: String, args: JSONArray): JSONArray {
            fun text(i: Int): String = args.opt(i) as? String ?: error("参数 ${i + 1} 应为字符串")
            fun flag(i: Int) = if (i >= args.length()) false else
                args.opt(i) as? Boolean ?: error("确认参数应为布尔值")
            fun reply(value: Any) = JSONArray().put(value)
            val arity = when (op) {
                "file.list" -> 0..1
                "file.write", "file.writeBase64", "file.copy" -> 2..3
                "file.append", "file.move", "file.rename", "file.zip", "file.unzip" -> 2..2
                "file.delete" -> 1..2
                else -> 1..1
            }
            require(args.length() in arity) { "$op 参数数量无效" }
            val path = ScriptPath.parse(if (args.length() == 0) "" else text(0))
            val store = area(path)
            when (op) {
                "file.list" -> {
                    val rows = JSONArray()
                    store.list(path).sortedWith(byFolderThenName)
                        .forEach { rows.put(it.row()) }
                    return reply(rows)
                }
                "file.stat" -> return reply((store.stat(path) ?: error("文件不存在")).row())
                "file.exists" -> return reply(store.stat(path) != null)
                "file.read" -> return reply(store.read(path, 768 * 1024).decodeToString(throwOnInvalidSequence = true))
                "file.readBase64" -> return reply(Base64.getEncoder().encodeToString(store.read(path, 576 * 1024)))
                "file.write", "file.writeBase64", "file.append" -> {
                    val raw = text(1).encodeToByteArray(throwOnInvalidSequence = true)
                    require(raw.size <= 256 * 1024) { "单次写入不能超过 256 KiB" }
                    val data = if (op == "file.writeBase64") {
                        try { Base64.getDecoder().decode(raw) }
                        catch (_: IllegalArgumentException) { error("无效的 Base64 数据") }
                    } else raw
                    if (op == "file.append" && store.stat(path) != null) {
                        val existing = store.read(path, MAX_FILE_BYTES - data.size)
                        existing.decodeToString(throwOnInvalidSequence = true)
                        store.write(path, existing + data, true)
                    } else store.write(path, data, flag(2))
                }
                "file.mkdir" -> store.mkdir(path)
                "file.delete" -> {
                    require(!path.shared || flag(1)) { "删除共享文件需传入第二个参数 true" }
                    store.delete(path)
                }
                "file.copy" -> {
                    val dest = ScriptPath.parse(text(1))
                    require(path.value != dest.value) { "源文件和目标不能相同" }
                    val data = store.read(path, MAX_FILE_BYTES)
                    checkpoint()
                    area(dest).write(dest, data, flag(2))
                }
                "file.rename", "file.move" -> {
                    val dest = if (op == "file.rename") path.parent.child(text(1)) else ScriptPath.parse(text(1))
                    require(dest.shared == path.shared) { "跨目录授权请先复制，再确认删除源文件" }
                    store.move(path, dest)
                }
                "file.zip", "file.unzip" -> {
                    val dest = ScriptPath.parse(text(1))
                    require(!path.shared && !dest.shared) { "压缩和解压仅支持私有工作区" }
                    val zip = ScriptZip(local, checkpoint)
                    if (op == "file.zip") zip.pack(path, dest) else zip.extract(path, dest)
                }
                else -> error("不支持的文件操作")
            }
            return reply(true)
        }
    }
}
