package dev.spy

import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime

/** All callers hold the Spy monitor, the same one used by rename/delete, Studio save and run. */
internal object ScheduleStore {
    const val KEY = "scheduledScripts.v2"

    fun read(): List<ScriptSchedule> {
        val raw = Spy.prefs.getString(KEY, null)
        if (raw == null) return migrate()
        val array = JSONArray(raw)
        return List(array.length()) { index ->
            val row = array.getJSONObject(index)
            ScriptSchedule(
                script = row.getString("script"),
                time = row.getString("time"),
                days = row.getInt("days"),
                enabled = row.getBoolean("enabled"),
                target = row.getString("target"),
                id = row.getString("id"),
                nextAt = row.getLong("next"),
                lastDay = row.optString("day"),
                lastAttempt = row.optLong("attempt"),
                lastStarted = row.optLong("started"),
                result = row.optString("result")
            )
        }
    }

    private fun migrate(): List<ScriptSchedule> {
        val name = Spy.prefs.getString("script", null) ?: return emptyList()
        val time = Spy.prefs.getString("time", null).orEmpty()
        val valid = runCatching {
            require(name in Spy.scripts())
            ScriptSchedule(name, time, target = Spy.target, id = ScriptSchedule.LEGACY_ID).rearm(ZonedDateTime.now())
        }.getOrNull()
        if (valid == null) Spy.log("原定时任务已失效，请在工具中重新设置")
        return listOfNotNull(valid).also(::write)
    }

    fun write(tasks: List<ScriptSchedule>) {
        val rows = JSONArray()
        for (task in tasks) {
            rows.put(JSONObject()
                .put("id", task.id).put("script", task.script).put("time", task.time)
                .put("days", task.days).put("enabled", task.enabled).put("target", task.target)
                .put("next", task.nextAt).put("day", task.lastDay).put("attempt", task.lastAttempt)
                .put("started", task.lastStarted).put("result", task.result))
        }
        // Consume an alarm durably before running any script with external side effects.
        check(Spy.prefs.edit().putString(KEY, rows.toString()).remove("script").remove("time").commit()) {
            "定时任务保存失败，请检查可用空间"
        }
    }
}
