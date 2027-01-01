# SQLite 脚本数据库

在手机打开 **15 SQLite 数据库.lua** 并运行两次。日志将显示递增的记录编号。进入「工具 → 脚本数据库」，可以查看 `demo_notes` 的主文件大小和表名。这个示例不需要无障碍、联网或存储权限。

数据库适合保存任务进度、缓存和运行统计。库保存在当前应用的私有目录中，各脚本按名称共享，预览版、正式版和不同包名的独立应用分别存放。删除脚本会保留数据库，迁移脚本库 ZIP 时数据库不会一起导出。数据库未单独加密，请勿存放口令或令牌。运行来源未知的脚本可能导致数据被读取或修改。

## 一次提交多个操作

```lua
local name = "jobs"
local ok, result = pcall(db.transaction, name, {
    {sql = "CREATE TABLE IF NOT EXISTS jobs (id INTEGER PRIMARY KEY, title TEXT NOT NULL, done INTEGER DEFAULT 0)"},
    {sql = "CREATE INDEX IF NOT EXISTS idx_done ON jobs(done)"},
    {sql = "INSERT INTO jobs(title, done) VALUES (?, ?)", args = {"整理文件", false}}
})
if not ok then
    log("未提交", result)
    return
end
local id = result[3].rowid
log("新增编号", id)
local updated = db.exec(name, "UPDATE jobs SET done = ? WHERE id = ?", {true, id})
log("修改条数", updated.changes)
```

`db.transaction` 接受 1～100 个写入项，按顺序执行。提交前出现约束错误、语法错误、超出容量或检测到停止请求时整批回滚。首次创建库失败后自动清理新文件。调用返回前关闭连接，无需维护句柄。成功提交的写入不会随之后的脚本错误一起撤销。

## 查询与分页

```lua
local last = 0
repeat
    local rows, more = db.query("jobs",
        "SELECT id, title, done FROM jobs WHERE id > ? ORDER BY id LIMIT 51", {last}, 50)
    for _, row in ipairs(rows) do
        log(row.id, row.title, row.done == 1 and "已完成" or "待处理")
        last = row.id
    end
until not more
```

第一个结果是行对象数组，每行按列名访问。第二个结果表示 SQL 返回的行数是否超过本次读取上限。例子额外读取一行判断是否还有下一页。若 SQL 自身的 `LIMIT` 与读取上限相同，`more` 将始终为 `false`。给重名列和表达式添加 `AS` 别名。

| 接口 | 结果 |
| --- | --- |
| `db.exec(name, sql[, args])` | 一条写入或结构变更的 `{changes=...}`，插入成功时附带 `rowid`。建议使用 `INTEGER PRIMARY KEY` |
| `db.transaction(name, items)` | 与写入项顺序相同的结果数组，每项传入 `{sql=..., args={...}}` |
| `db.query(name, sql[, args[, limit]])` | 行数组和是否截断。默认 100 行，可设 1～500，无参数时可传空表 |
| `db.tables(name)` | 按名称排序的用户表名数组 |
| `db.list()` | 库列表，每项的 `name` 是库名，`size` 是主文件字节数 |

## 参数、限制和清理

- 使用连续的 `?` 占位符传入值。支持文本、64 位整数、有限浮点数、布尔值、`json.null` 和 `{base64="AAH/"}` 二进制值。布尔值写为 1 或 0，读取时为整数。空值会读回 `json.null`。含零字节的数据请用二进制形式。表名与列名请使用固定的英文标识符。
- 库名以小写英文字母开头，后接小写字母、数字或下划线，共 1～32 个字符。最多 8 个库，每个主文件上限 8 MiB。事务日志与临时文件也需要可用空间。查询不存在的库会报错，不会自动创建。
- 支持常用的 `CREATE TABLE`、`CREATE INDEX`、`ALTER TABLE`、`DROP TABLE`、`DROP INDEX`、`INSERT`、`REPLACE`、`UPDATE`、`DELETE` 和 `SELECT`。外键约束默认开启。写入不支持子查询。仅开放常用聚合、日期和文本函数，完整列表见 [SqlPolicy.kt](../app/src/main/java/dev/spy/system/SqlPolicy.kt)。不允许路径、挂接其他数据库、扩展、PRAGMA、触发器、虚拟表、注释或多条 SQL 拼接。请将批量写入交给 `db.transaction`。
- 单条 SQL 最多 8192 个字符、512 个词法单元、12 层括号和 128 个参数。单次查询最多 64 列，估算结果上限 512 KiB。长查询在 5 秒后请求 SQLite 中断。请按索引分页读取，避免大量排序。语句出错可用 `pcall` 捕获。
- 停止脚本后，进入「工具 → 脚本数据库」，确认库名，再点击「删除数据库」并二次确认。此操作会移除该库的全部表和记录。应用卸载或清除应用数据也会清空库。

本模块使用 [Android SQLiteDatabase](https://developer.android.com/reference/android/database/sqlite/SQLiteDatabase) 和 [SQLiteProgram 的参数绑定](https://developer.android.com/reference/android/database/sqlite/SQLiteProgram)。
