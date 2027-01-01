package dev.spy

import org.json.JSONArray
import org.json.JSONObject

/** Metadata only. Raw console output, code, arguments and exception text never enter this journal. */
internal object RunHistory {
    private const val KEY = "history"
    @Synchronized fun list() = runCatching {
        JSONArray(Spy.prefs.getString(KEY, "[]"))
    }.getOrElse { JSONArray() }

    @Synchronized fun record(name: String, origin: String, started: Long, elapsed: Long, outcome: String) {
        if (!Spy.prefs.getBoolean("historyEnabled", true)) return
        val items = list()
        while (items.length() >= 50) items.remove(0)
        items.put(JSONObject().put("name", name).put("source", origin).put("start", started)
            .put("ms", elapsed).put("result", outcome))
        Spy.prefs.edit().putString(KEY, items.toString()).apply()
    }

    @Synchronized fun clear() { Spy.prefs.edit().remove(KEY).apply() }
}
