package dev.spy.system

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.spy.runtime.LuaMachine
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException

@RunWith(AndroidJUnit4::class)
class ScriptDatabaseDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = ScriptDatabase(context) {}
    private val name = "qa_" + UUID.randomUUID().toString().replace("-", "").take(24)
    private val file = File(context.noBackupFilesDir, "script_databases/$name.db")
    private val schema = "CREATE TABLE notes(id INTEGER PRIMARY KEY, title TEXT NOT NULL UNIQUE, metadata BLOB)"

    @After fun cleanup() {
        if (file.exists()) store.delete(name)
    }

    private fun call(op: String, vararg values: Any) =
        store.call("db.$op", JSONArray().put(name).apply { values.forEach { put(it) } })

    @Test fun luaBindingsRoundTripAndLimit() {
        LuaMachine("").run("数据库测试.lua", """
            local name = "$name"
            local result = db.transaction(name, {
                {sql = "$schema"},
                {sql = "INSERT INTO notes (title, metadata) VALUES (?, ?)", args = {"值🙂'; DELETE FROM notes; --", {base64="AAH/"}}},
                {sql = "INSERT INTO notes (title, metadata) VALUES (?, ?)", args = {"另一个", json.null}}
            })
            assert(result[2].changes == 1 and result[2].rowid == 1)
            assert(result[3].rowid == 2)
            local rows, more = db.query(name, "SELECT * FROM notes ORDER BY id", {}, 1)
            assert(more and #rows == 1 and rows[1].metadata.base64 == "AAH/")
            local all, truncated = db.query(name, "SELECT * FROM notes WHERE id >= ? ORDER BY id", {1})
            assert(not truncated and #all == 2 and all[2].metadata == json.null)
            assert(all[1].title == "值🙂'; DELETE FROM notes; --")
            assert(db.query(name, "SELECT ? AS big, ? AS f, ? AS b", {9007199254740993, 2.5, true})[1].big == 9007199254740993)
            assert(db.exec(name, "UPDATE notes SET title = ? WHERE id = ?", {"改名", 2}).changes == 1)
            assert(db.exec(name, "DELETE FROM notes WHERE id = ?", {1}).changes == 1)
            assert(db.tables(name)[1] == "notes")
            assert(#db.list() >= 1)
        """.trimIndent())
        assertTrue(file.exists())
        store.delete(name)
        assertFalse(file.exists())
    }

    @Test fun constraintErrorRollsBackAndRemovesFailedNewDatabase() {
        val create = JSONObject().put("sql", schema)
        val insert = JSONObject().put("sql", "INSERT INTO notes(title) VALUES (?)").put("args", JSONArray().put("dup"))
        assertThrows(Exception::class.java) { call("transaction", JSONArray().put(create).put(insert).put(insert)) }
        assertFalse(file.exists())
        call("exec", schema)
        assertThrows(Exception::class.java) { call("transaction", JSONArray().put(insert).put(insert)) }
        assertEquals(0, call("query", "SELECT COUNT(*) AS n FROM notes").getJSONArray(0).getJSONObject(0).getInt("n"))
    }

    @Test fun cancellationBeforeCommitRollsBack() {
        call("exec", schema)
        var checks = 0
        val cancelling = ScriptDatabase(context) { if (++checks == 3) throw CancellationException() }
        assertThrows(CancellationException::class.java) {
            cancelling.call("db.exec", JSONArray().put(name).put("INSERT INTO notes(title) VALUES ('test')"))
        }
        assertEquals(0, call("query", "SELECT * FROM notes").getJSONArray(0).length())
    }

    @Test fun oversizeResultsAndFullDatabaseFailWithoutPartialRows() {
        call("exec", "CREATE TABLE payload(body TEXT)")
        val block = "x".repeat(192 * 1024)
        val parameters = JSONArray().put(block).put(block).put(block)
        assertThrows(IllegalArgumentException::class.java) {
            call("query", "SELECT ? AS a, ? AS b, ? AS c", parameters)
        }
        val insert = JSONObject().put("sql", "INSERT INTO payload(body) VALUES (?)")
            .put("args", JSONArray().put(block))
        val batch = JSONArray().apply { repeat(48) { put(insert) } }
        assertThrows(Exception::class.java) { call("transaction", batch) }
        assertTrue(file.length() <= ScriptDatabase.MAX_MIB * 1024L * 1024L)
        assertEquals(0, call("query", "SELECT COUNT(*) AS n FROM payload").getJSONArray(0).getJSONObject(0).getInt("n"))
        call("exec", "INSERT INTO payload(body) VALUES (?)", JSONArray().put("ready"))
        assertEquals("ready", call("query", "SELECT body FROM payload").getJSONArray(0).getJSONObject(0).getString("body"))
    }

    @Test fun invalidCallsDoNotCreateOrMutateDatabase() {
        assertThrows(Exception::class.java) { call("query", "SELECT 1") }
        assertThrows(Exception::class.java) { call("exec", "ATTACH 'other' AS x") }
        assertThrows(Exception::class.java) { call("exec", "CREATE TABLE t(a); DROP TABLE t") }
        assertThrows(Exception::class.java) { call("exec", "INSERT INTO notes VALUES (?)") }
        assertFalse(file.exists())
        call("exec", schema)
        assertThrows(Exception::class.java) { call("query", "SELECT * FROM notes", JSONArray(), 501) }
        assertThrows(Exception::class.java) { call("query", "SELECT 1 AS a, 2 AS a") }
        assertThrows(Exception::class.java) { call("query", "SELECT * FROM pragma_database_list") }
        assertThrows(Exception::class.java) { call("exec", "INSERT INTO notes(title) VALUES (?)", JSONArray().put(JSONObject())) }
    }
}
