package dev.spy.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FormSpecTest {
    private fun spec(rows: String, settings: String = "{}") = FormSpec(JSONArray("""["form",$rows,$settings]"""))

    @Test fun orderedChoicesAndCompatibleDefaults() {
        val fields = spec("""[
            {"name":"文本","default":3},
            {"name":"开关","type":"switch"},
            {"name":"模式","type":"select","options":["快速","普通"]},
            {"name":"项目","type":"multi","options":["甲","乙","丙"],"default":["丙","甲"]}
        ]""").fields
        assertEquals("3", fields[0].initial)
        assertEquals(false, fields[1].initial)
        assertEquals("快速", fields[2].initial)
        assertEquals("""["甲","丙"]""", fields[3].initial.toString())
    }

    @Test fun invalidDeclarations() {
        for (fields in listOf(
            """[{"name":"甲"},{"name":"甲"}]""",
            """[{"name":"甲","type":"number","min":2,"max":1}]""",
            """[{"name":"甲","type":"number","integer":true,"default":2.5}]""",
            """[{"name":"甲","type":"number","min":1,"default":0}]""",
            """[{"name":"甲","type":"select","options":["a","a"]}]""",
            """[{"name":"甲","type":"select","options":["a"],"default":"b"}]""",
            """[{"name":"甲","type":"multi","options":["a"],"default":["a","a"]}]""",
            """[{"name":"甲","type":"multi","options":["a"],"default":["b"]}]"""
        )) {
            assertThrows(fields, IllegalArgumentException::class.java) { spec(fields) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            spec("""[{"name":"甲"}]""", """{"remember":true}""")
        }
    }

    @Test fun inclusiveBoundsAndPlainDecimalInput() {
        val integer = NumericRule("步数", JSONObject("""{"integer":true,"min":-2,"max":12}"""))
        assertEquals(-2L, integer.read("-2"))
        assertEquals(12L, integer.read("12"))
        for (input in listOf("", "-3", "13", "1.5", "1e2", "NaN")) {
            assertThrows(IllegalArgumentException::class.java) { integer.read(input) }
        }
        val decimal = NumericRule("间隔", JSONObject("""{"min":0.1,"max":0.5}"""))
        assertEquals(0.1, decimal.read(".1").toDouble(), 0.0)
        assertEquals(0.5, decimal.read("0,5").toDouble(), 0.0)
        assertThrows(IllegalArgumentException::class.java) { decimal.read("0.51") }
    }

    @Test fun remembersOnlyMatchingValidFields() {
        val rows = """[
            {"name":"次数","type":"number","min":1,"max":9,"integer":true,"default":3},
            {"name":"模式","type":"select","options":["A","B"]},
            {"name":"进度","type":"switch"}
        ]"""
        val settings = """{"remember":true,"preset":"one"}"""
        assertNull(spec(rows).key("a.lua"))
        assertNull(spec(rows, """{"preset":"one"}""").key("a.lua"))
        val original = spec(rows, settings)
        val key = original.key("a.lua")
        assertNotNull(key)
        assertNotEquals(key, original.key("b.lua"))
        assertNotEquals(key, spec(rows, settings.replace("one", "two")).key("a.lua"))
        val record = JSONObject(original.save(JSONObject("""{"次数":8,"模式":"B","进度":true}""")))
        assertEquals(8L, original.fields[0].restore(record))
        assertEquals("B", original.fields[1].restore(record))
        val updated = spec(rows.replace("9", "5").replace("B", "C").replace("switch", "input"), settings)
        assertEquals(3L, updated.fields[0].restore(record))
        assertEquals("A", updated.fields[1].restore(record))
        assertEquals("", updated.fields[2].restore(record))
    }
}
