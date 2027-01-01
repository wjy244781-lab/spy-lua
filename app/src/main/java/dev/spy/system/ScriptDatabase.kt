package dev.spy.system

import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteProgram
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** No caller-supplied paths or persistent handles. All calls run on worker threads. */
internal class ScriptDatabase(context: Context, private val checkpoint: () -> Unit) {
    private val root = File(context.noBackupFilesDir, "script_databases")
    companion object {
        const val MAX_DATABASES = 8
        const val MAX_MIB = 8
        private val lock = Any()
        private val watchdog = ScheduledThreadPoolExecutor(1) { work -> Thread(work, "Spy-SqlTimeout") }
            .apply { removeOnCancelPolicy = true }
    }

    private fun path(name: String): File {
        require(SqlPolicy.validName(name)) { "库名须以小写字母开头，限 32 位小写字母、数字及下划线" }
        require(!Files.isSymbolicLink(root.toPath()) && (root.isDirectory || root.mkdirs())) { "数据库目录不可用" }
        val file = File(root, "$name.db")
        for (suffix in listOf("", "-journal", "-shm", "-wal")) {
            require(!Files.isSymbolicLink(File(file.path + suffix).toPath())) { "数据库不允许符号链接" }
        }
        return file
    }

    private fun names(): List<String> {
        if (!root.exists()) return emptyList()
        require(!Files.isSymbolicLink(root.toPath())) { "数据库目录不可用" }
        return (root.list() ?: error("无法读取数据库目录")).filter { it.endsWith(".db") }
            .map { it.removeSuffix(".db") }.filter(SqlPolicy::validName).sorted()
    }

    /** Only the local management dialog calls this after confirmation. */
    fun delete(name: String) = synchronized(lock) {
        checkpoint()
        val file = path(name)
        check(file.isFile && SQLiteDatabase.deleteDatabase(file)) { "数据库不存在或删除失败" }
    }

    fun call(op: String, args: JSONArray): JSONArray = synchronized(lock) {
        checkpoint()
        if (op == "db.list") {
            require(args.length() == 0) { "db.list 无需参数" }
            return@synchronized JSONArray().put(JSONArray(names().map {
                JSONObject().put("name", it).put("size", path(it).length())
            }))
        }
        val file = path(args.opt(0) as? String ?: error("请提供库名"))
        val writes = when (op) {
            "db.exec" -> {
                require(args.length() in 2..3) { "需要库名、SQL 和可选的参数数组" }
                listOf(statement(args.opt(1), args.opt(2), false))
            }
            "db.transaction" -> {
                require(args.length() == 2) { "需要库名和写入列表" }
                val batch = args.getJSONArray(1)
                require(batch.length() in 1..100) { "每批允许 1～100 条语句" }
                List(batch.length()) { i ->
                    val entry = batch.getJSONObject(i)
                    require(entry.keys().asSequence().all { it == "sql" || it == "args" }) { "每条仅接受 sql 和 args" }
                    statement(entry.opt("sql"), entry.opt("args"), false)
                }
            }
            "db.query", "db.tables" -> emptyList()
            else -> error("无效的数据库指令")
        }
        val creating = !file.exists()
        if (creating) {
            require(writes.isNotEmpty()) { "数据库不存在，请先用 db.exec 建表" }
            require(names().size < MAX_DATABASES) { "最多 $MAX_DATABASES 个脚本数据库，请在工具页管理" }
        }
        var committed = false
        try {
            val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS or
                (if (creating) SQLiteDatabase.CREATE_IF_NECESSARY else 0)
            SQLiteDatabase.openDatabase(file.path, null, flags).use { db ->
                db.disableWriteAheadLogging()
                db.setForeignKeyConstraintsEnabled(true)
                if (writes.isNotEmpty()) {
                    check(db.setMaximumSize(MAX_MIB * 1024L * 1024L) <= MAX_MIB * 1024L * 1024L) { "数据库已超限" }
                    db.beginTransaction()
                    val results = JSONArray()
                    try {
                        for (write in writes) {
                            checkpoint()
                            results.put(write.execute(db))
                        }
                        checkpoint()
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                    committed = true
                    JSONArray().put(if (op == "db.exec") results.get(0) else results)
                } else if (op == "db.tables") {
                    require(args.length() == 1) { "db.tables 仅接受库名" }
                    val rows = JSONArray()
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT GLOB 'sqlite_*' " +
                        "AND name != 'android_metadata' ORDER BY name LIMIT 1025", null).use { cursor ->
                        while (cursor.moveToNext()) rows.put(cursor.getString(0))
                    }
                    require(rows.length() <= 1024) { "表数量超过 1024" }
                    JSONArray().put(rows)
                } else {
                    require(args.length() in 2..4) { "需要库名、SQL、可选的参数数组和结果上限" }
                    val limit = if (args.length() < 4) 100 else {
                        val number = args.get(3)
                        require(number is Int || number is Long) { "结果上限应为整数" }
                        val long = (number as Number).toLong()
                        require(long in 1..500) { "结果上限为 1～500" }
                        long.toInt()
                    }
                    query(db, statement(args.opt(1), args.opt(2), true), limit)
                }
            }
        } catch (_: SQLiteConstraintException) {
            error("数据库唯一性、非空或外键约束失败")
        } catch (_: SQLiteFullException) {
            error("数据库超过 $MAX_MIB MiB 或设备空间不足")
        } catch (_: SQLiteException) {
            // Driver messages may include a whole SQL statement, bound values, or private paths.
            error("SQLite 执行失败，请检查表名、列名、语法和数据大小")
        } finally {
            if (creating && !committed) SQLiteDatabase.deleteDatabase(file)
        }
    }

    private fun statement(text: Any?, params: Any?, query: Boolean): Statement {
        require(text is String) { "请提供 SQL 文本" }
        val values = if (params === null) JSONArray() else params as? JSONArray ?: error("参数应为连续数组")
        return Statement(text, values, SqlPolicy.validate(text, values.length(), query))
    }

    private class Statement(val sql: String, private val values: JSONArray, private val kind: SqlPolicy.Kind) {
        fun bind(target: SQLiteProgram) {
            for (i in 0 until values.length()) {
                val slot = i + 1
                when (val value = values.get(i)) {
                    JSONObject.NULL -> target.bindNull(slot)
                    is String -> {
                        require('\u0000' !in value) { "含零字节的内容请用 Base64 二进制绑定" }
                        target.bindString(slot, value)
                    }
                    is Boolean -> target.bindLong(slot, if (value) 1L else 0L)
                    is Int, is Long -> target.bindLong(slot, (value as Number).toLong())
                    is Number -> target.bindDouble(slot, value.toDouble().also { require(it.isFinite()) })
                    is JSONObject -> {
                        val data = value.opt("base64")
                        require(value.length() == 1 && data is String) { "二进制值需要 {base64=字符串}" }
                        val bytes = try { Base64.getDecoder().decode(data) } catch (_: IllegalArgumentException) {
                            error("第 $slot 项不是有效的 Base64")
                        }
                        target.bindBlob(slot, bytes)
                    }
                    else -> error("不支持的 SQL 参数类型")
                }
            }
        }

        fun execute(db: SQLiteDatabase): JSONObject = db.compileStatement(sql).use { command ->
            bind(command)
            val changed = if (kind == SqlPolicy.Kind.SCHEMA) {
                command.execute()
                0
            } else command.executeUpdateDelete()
            val result = JSONObject().put("changes", changed)
            if (kind == SqlPolicy.Kind.INSERT && changed > 0) {
                result.put("rowid", DatabaseUtils.longForQuery(db, "SELECT last_insert_rowid()", null))
            }
            result
        }
    }

    private fun query(db: SQLiteDatabase, sql: Statement, limit: Int): JSONArray {
        val rows = JSONArray()
        val signal = CancellationSignal()
        val timeout = watchdog.schedule({ signal.cancel() }, 5, TimeUnit.SECONDS)
        try {
            val factory = SQLiteDatabase.CursorFactory { _, driver, table, query ->
                sql.bind(query)
                SQLiteCursor(driver, table, query)
            }
            db.rawQueryWithFactory(factory, sql.sql, emptyArray(), "", signal).use { cursor ->
                val names = cursor.columnNames
                require(names.size in 1..64 && names.distinct().size == names.size && names.none { it.isEmpty() }) {
                    "查询须返回 1～64 个不同列名，请用 AS 指定别名"
                }
                var remaining = 512 * 1024
                val keyBytes = names.sumOf { it.toByteArray().size + 5 }
                while (cursor.moveToNext()) {
                    checkpoint()
                    if (rows.length() == limit) return JSONArray().put(rows).put(true)
                    val row = JSONObject()
                    remaining -= keyBytes + 5
                    for (i in names.indices) {
                        val item: Any = when (cursor.getType(i)) {
                            Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i).also { require(it.isFinite()) { "查询结果包含无穷数" } }
                            Cursor.FIELD_TYPE_STRING -> cursor.getString(i).also { remaining -= it.toByteArray().size }
                            else -> {
                                val data = Base64.getEncoder().encodeToString(cursor.getBlob(i))
                                remaining -= data.length + 24
                                JSONObject().put("base64", data)
                            }
                        }
                        remaining -= 9
                        require(remaining >= 0) { "结果超过 512 KiB，请减少列数或分批查询" }
                        row.put(names[i], item)
                    }
                    rows.put(row)
                }
                return JSONArray().put(rows).put(false)
            }
        } catch (_: OperationCanceledException) {
            error("查询超过 5 秒，请缩小范围或建立索引")
        } finally {
            timeout.cancel(false)
        }
    }
}
