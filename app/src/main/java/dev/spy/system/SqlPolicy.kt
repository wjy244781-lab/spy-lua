package dev.spy.system

/** A deliberately small SQLite dialect. Only unquoted ASCII identifiers and positional binds. */
internal object SqlPolicy {
    private val dbName = Regex("[a-z][a-z0-9_]{0,31}")
    fun validName(name: String): Boolean = dbName.matches(name)

    private val blocked = setOf(
        "ATTACH", "DETACH", "PRAGMA", "VACUUM", "BEGIN", "COMMIT", "END", "ROLLBACK",
        "SAVEPOINT", "RELEASE", "TRANSACTION", "TEMP", "TEMPORARY", "VIRTUAL", "TRIGGER",
        "VIEW", "REINDEX", "ANALYZE", "WITH", "RECURSIVE", "RETURNING", "LOAD_EXTENSION",
        "WRITABLE_SCHEMA", "READFILE", "WRITEFILE", "_DELETE_FILE", "COLLATE", "CROSS"
    )
    private val callable = setOf(
        "COUNT", "AVG", "SUM", "MIN", "MAX", "TOTAL", "ABS", "LENGTH", "LOWER", "UPPER",
        "SUBSTR", "TRIM", "LTRIM", "RTRIM", "ROUND", "CAST", "COALESCE", "NULLIF", "IFNULL",
        "TYPEOF", "DATETIME", "DATE", "TIME", "JULIANDAY", "STRFTIME", "LAST_INSERT_ROWID",
        "SELECT", "WHERE", "IN", "NOT", "AND", "OR", "AS", "FROM", "ON", "JOIN", "HAVING",
        "BY", "VALUES", "KEY", "UNIQUE", "CHECK", "DEFAULT", "CONFLICT"
    )

    enum class Kind { QUERY, SCHEMA, INSERT, CHANGE }

    fun validate(sql: String, arguments: Int, query: Boolean): Kind {
        require(sql.length in 1..8192 && '\u0000' !in sql) { "SQL 需为 1～8192 个字符的文本" }
        val words = mutableListOf<String>()
        var index = 0
        var depth = 0
        var binds = 0
        while (index < sql.length) {
            val start = index
            val c = sql[index++]
            val token = when {
                c in " \t\r\n" -> continue
                c == ';' -> {
                    require(sql.substring(index).isBlank()) { "一次仅允许一条 SQL 语句" }
                    break
                }
                c == '\'' -> {
                    while (true) {
                        require(index < sql.length) { "SQL 文本未闭合" }
                        if (sql[index++] == '\'') {
                            if (sql.getOrNull(index) != '\'') break
                            index++
                        }
                    }
                    require(!sql.startsWith("'pragma_", start, true)) { "禁止查询系统设置" }
                    "LITERAL_VALUE"
                }
                c.isNameStart() -> {
                    while (index < sql.length && (sql[index].isNameStart() || sql[index] in '0'..'9')) index++
                    sql.substring(start, index).uppercase().also {
                        require(it !in blocked && !it.startsWith("SQLITE_") &&
                            !it.startsWith("ANDROID_") && !it.startsWith("PRAGMA_")) { "不支持的 SQL 关键字或保留名称 $it" }
                    }
                }
                c in '0'..'9' -> {
                    while (index < sql.length && sql[index] in '0'..'9') index++
                    "#"
                }
                c == '?' -> {
                    require(sql.getOrNull(index)?.isDigit() != true) { "仅支持按顺序绑定 ?" }
                    binds++
                    "?"
                }
                c in "(),.=!<>+-*/%" -> {
                    require(!(c == '-' && sql.getOrNull(index) == '-') &&
                        !(c == '/' && sql.getOrNull(index) == '*')) { "SQL 不支持注释" }
                    if (c == '(') depth++
                    if (c == ')') depth--
                    require(depth in 0..12) { "SQL 括号不匹配或嵌套过深" }
                    c.toString()
                }
                else -> error("SQL 不支持此符号，文本请使用 ? 绑定")
            }
            words.add(token)
            require(words.size <= 512) { "SQL 过于复杂" }
        }
        require(depth == 0) { "SQL 括号不匹配" }
        require(binds == arguments && binds <= 128) { "SQL 需要 $binds 个参数，最多 128 个" }
        val kind = when (words.firstOrNull()) {
            "SELECT" -> Kind.QUERY
            "CREATE", "DROP", "ALTER" -> {
                require(words.getOrNull(1) in setOf("TABLE", "INDEX") ||
                    (words[0] == "CREATE" && words.getOrNull(1) == "UNIQUE" && words.getOrNull(2) == "INDEX")) {
                    "仅支持表和索引的结构操作"
                }
                Kind.SCHEMA
            }
            "INSERT", "REPLACE" -> Kind.INSERT
            "UPDATE", "DELETE" -> Kind.CHANGE
            else -> error("支持 SELECT、建表、索引、插入、更新和删除")
        }
        require((kind == Kind.QUERY) == query) { "SELECT 使用 db.query，写入使用 db.exec 或 db.transaction" }
        require(query || ("SELECT" !in words && "FROM" !in words.drop(if (words[0] == "DELETE") 2 else 0))) {
            "写入禁止子查询和多表更新"
        }
        // The first table identifier may introduce a column list, never a scalar call.
        val columnList = when {
            kind == Kind.INSERT -> words.indexOf("INTO").takeIf { it >= 0 }?.plus(2)
            words[0] == "CREATE" && words[1] == "TABLE" -> if (words.getOrNull(2) == "IF") 6 else 3
            words[0] == "CREATE" -> words.indexOf("ON").takeIf { it >= 0 }?.plus(2)
            else -> null
        }
        for (i in 1 until words.size) {
            if (words[i] != "(" || i == columnList) continue
            val prev = words[i - 1]
            require(!prev[0].isNameStart() || prev in callable || words.getOrNull(i - 2) == "REFERENCES") {
                "不支持 SQL 函数 $prev"
            }
        }
        return kind
    }

    private fun Char.isNameStart() = this in 'a'..'z' || this in 'A'..'Z' || this == '_'
}
