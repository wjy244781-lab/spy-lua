package dev.spy

import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID

/** Week mask bit 0 is Monday, bit 6 Sunday. nextAt and attempt times are Unix milliseconds. */
internal data class ScriptSchedule(
    val script: String,
    val time: String,
    val days: Int = EVERY_DAY,
    val enabled: Boolean = true,
    val target: String = "",
    val id: String = UUID.randomUUID().toString(),
    val nextAt: Long = 0,
    val lastDay: String = "",
    val lastAttempt: Long = 0,
    val lastStarted: Long = 0,
    val result: String = "",
) {
    companion object {
        const val EVERY_DAY = 127
        const val WEEKDAYS = 31
        const val WEEKEND = 96
        const val LEGACY_ID = "daily-v1"
        private val hhmm = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")
    }

    init {
        require(id.isNotBlank() && script.isNotBlank()) { "请选择脚本" }
        require(time.matches(hhmm)) { "时间格式为 HH:mm" }
        require(days in 1..EVERY_DAY) { "请至少选择一天" }
    }

    val frequency: String get() = when (days) {
        EVERY_DAY -> "每天"
        WEEKDAYS -> "周一至周五"
        WEEKEND -> "周六、日"
        else -> "周" + (0..6).filter { days and (1 shl it) != 0 }.joinToString("、") { "一二三四五六日"[it].toString() }
    }

    fun validateAgainst(tasks: List<ScriptSchedule>) {
        if (!enabled) return
        val clash = tasks.firstOrNull { it.id != id && it.enabled && time == it.time && days and it.days != 0 }
        require(clash == null) { "$time 与 ${clash?.script} 的执行日重叠，请换一个时间" }
    }

    /** Use wall time on each date, never add fixed 24-hour intervals across daylight saving. */
    fun rearm(now: ZonedDateTime): ScriptSchedule {
        if (!enabled) return copy(nextAt = 0)
        val clock = LocalTime.parse(time)
        for (offset in 0L..14L) {
            val date = now.toLocalDate().plusDays(offset)
            if (days and (1 shl date.dayOfWeek.ordinal) == 0 || date.toString() == lastDay) continue
            val next = date.atTime(clock).atZone(now.zone)
            if (next.isAfter(now)) return copy(nextAt = next.toInstant().toEpochMilli())
        }
        error("无法计算下次运行时间")
    }

    fun dueAt(now: Long) = enabled && nextAt in 1..now

    fun advance(now: ZonedDateTime, outcome: String, started: Boolean = false): ScriptSchedule {
        val observed = now.toInstant().toEpochMilli()
        return copy(
            lastDay = Instant.ofEpochMilli(nextAt).atZone(now.zone).toLocalDate().toString(),
            lastAttempt = observed,
            lastStarted = if (started) observed else lastStarted,
            result = outcome
        ).rearm(now)
    }

    /** Keep a disabled task's history. An edit to its script or wall-clock rule starts a fresh history. */
    fun edit(name: String, hour: String, mask: Int, active: Boolean, scope: String, now: ZonedDateTime): ScriptSchedule =
        if (name == script && hour == time && mask == days && scope == target) {
            if (enabled == active) this else copy(enabled = active).rearm(now)
        } else ScriptSchedule(name, hour, mask, active, scope, id).rearm(now)
}
