package dev.spy.system

import org.junit.Assert.*
import org.junit.Test

class SqlPolicyTest {
    @Test fun libraryNamesCannotBePaths() {
        assertTrue(SqlPolicy.validName("run_logs_1"))
        listOf("/a", "a.db", "../", "a/b", "a\\b", "", "A", "1", "a".repeat(33)).forEach {
            assertFalse(it, SqlPolicy.validName(it))
        }
    }

    @Test fun quotesEscapesAndPositionalBindings() {
        assertEquals(SqlPolicy.Kind.QUERY, SqlPolicy.validate(
            "SELECT id, count(*) AS n FROM notes WHERE title = 'isn''t ?; --' AND id > ? GROUP BY id;", 1, true
        ))
        assertEquals(SqlPolicy.Kind.INSERT, SqlPolicy.validate(
            "INSERT OR IGNORE INTO notes(title, body) VALUES (?, ?)", 2, false
        ))
        assertEquals(SqlPolicy.Kind.SCHEMA, SqlPolicy.validate(
            "CREATE TABLE IF NOT EXISTS notes(id INTEGER PRIMARY KEY, title TEXT NOT NULL)", 0, false
        ))
        assertEquals(SqlPolicy.Kind.SCHEMA, SqlPolicy.validate(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_title ON notes(title)", 0, false
        ))
    }

    @Test fun rejectsUnsafeAndMultiStatementSql() {
        listOf(
            "ATTACH DATABASE 'foo' AS second", "VACUUM INTO 'foo'", "PRAGMA user_version",
            "CREATE VIRTUAL TABLE bad USING fts3", "CREATE TEMP TABLE tmp(a)",
            "CREATE TRIGGER x AFTER DELETE ON t BEGIN DELETE FROM a; END;",
            "INSERT INTO t VALUES(1); DELETE FROM t", "BEGIN", "END", "DELETE FROM sqlite_master",
            "UPDATE t SET c = (SELECT count(*) FROM a)", "CREATE TABLE t AS SELECT * FROM a",
            "CREATE TABLE a (b TEXT DEFAULT (randomblob(100)))"
        ).forEach { bad ->
            assertThrows(bad, Exception::class.java) { SqlPolicy.validate(bad, 0, false) }
        }
        listOf(
            "SELECT load_extension('x')", "SELECT writefile('x','x')", "SELECT RANDOMBLOB(99999999)",
            "SELECT 1; ATTACH 'bad' AS db", "SELECT 1\u0000; ATTACH 'bad' AS db",
            "SELECT * FROM pragma_database_list", "SELECT * FROM 'pragma_database_list'",
            "SELECT 'unterminated", "SELECT 1 /* unsafe */", "SELECT ?1", "SELECT :key",
            "SELECT 'writefile'('x', 'y')", "SELECT (1", "SELECT 'x' || 'y'", "SELECT ?"
        ).forEach { bad ->
            assertThrows(bad, Exception::class.java) { SqlPolicy.validate(bad, 0, true) }
        }
    }

    @Test fun validatesIntentArgumentCountAndCost() {
        assertThrows(Exception::class.java) { SqlPolicy.validate("UPDATE t SET a = ?", 1, true) }
        assertThrows(Exception::class.java) { SqlPolicy.validate("SELECT 1", 0, false) }
        assertThrows(Exception::class.java) { SqlPolicy.validate("SELECT 1", 1, true) }
        assertThrows(Exception::class.java) { SqlPolicy.validate("SELECT " + "(".repeat(13) + "1" + ")".repeat(13), 0, true) }
        assertThrows(Exception::class.java) { SqlPolicy.validate("SELECT " + "1,".repeat(300) + "1", 0, true) }
    }
}
