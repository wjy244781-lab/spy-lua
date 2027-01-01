package dev.spy.system

import android.content.Context
import org.json.JSONArray

/** [operation name, short description, insertable Lua example] from the shared catalog. */
internal object AdvancedCatalog {
    private data class Row(val name: String, val description: String, val sample: String)
    @Volatile private var rows: List<Row>? = null

    private fun read(context: Context): List<Row> = rows ?: run {
        val data = context.assets.open("advanced.json").bufferedReader().use { JSONArray(it.readText()) }
        List(data.length()) { i ->
            val row = data.getJSONArray(i)
            Row(row.getString(0), row.getString(1), row.getString(2))
        }.also { rows = it }
    }

    fun entries(context: Context) = read(context).map { it.sample to it.description }
    fun exports(context: Context) = JSONArray(read(context).map { it.name })
}
