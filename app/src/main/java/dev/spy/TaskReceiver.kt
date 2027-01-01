package dev.spy

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import java.time.ZonedDateTime

class TaskReceiver : BroadcastReceiver() {
    companion object {
        // Retain the v1 PendingIntent identity so an upgrade replaces the old daily alarm.
        private const val RUN = "dev.spy.DAILY"
        const val STOP = "dev.spy.STOP"
        private const val MAX_LATE_MS = 60 * 60 * 1000L

        private fun alarm(context: Context) = PendingIntent.getBroadcast(
            context, 1, Intent(context, TaskReceiver::class.java).setAction(RUN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        /** Keep one inexact wakeup for the earliest slot. Delayed broadcasts can cover multiple slots. */
        private fun arm(context: Context, plans: List<ScriptSchedule>) {
            val manager = context.getSystemService(AlarmManager::class.java)
            val next = plans.filter { it.enabled && it.nextAt > 0 }.minOfOrNull { it.nextAt }
            if (next == null) manager.cancel(alarm(context))
            else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm(context))
        }

        private fun persist(context: Context, plans: List<ScriptSchedule>) {
            ScheduleStore.write(plans)
            arm(context, plans)
        }

        fun restore(context: Context) = synchronized(Spy) {
            try {
                // Do not advance overdue slots here. A cold start may itself be an alarm delivery.
                val plans = ScheduleStore.read()
                if (plans.isNotEmpty()) arm(context, plans)
            } catch (e: Exception) {
                Spy.log("恢复定时任务失败 · " + e.message)
            }
        }

        internal fun schedules() = synchronized(Spy) { ScheduleStore.read() }

        internal fun save(
            name: String, time: String, days: Int, enabled: Boolean, id: String? = null
        ): ScriptSchedule = synchronized(Spy) {
            require(name in Spy.scripts()) { "请先保存脚本" }
            val plans = ScheduleStore.read()
            val now = ZonedDateTime.now()
            val task = if (id == null) {
                ScriptSchedule(name, time, days, enabled, Spy.target).rearm(now)
            } else {
                val old = plans.firstOrNull { it.id == id } ?: error("任务已被删除")
                old.edit(name, time, days, enabled, Spy.target, now)
            }
            task.validateAgainst(plans)
            persist(Spy.context, if (id == null) plans + task else plans.map { if (it.id == id) task else it })
            task
        }

        internal fun enable(id: String, enabled: Boolean) = synchronized(Spy) {
            val plans = ScheduleStore.read()
            val old = plans.firstOrNull { it.id == id } ?: error("任务已被删除")
            if (old.enabled == enabled) return@synchronized
            if (enabled) {
                require(old.script in Spy.scripts()) { "脚本已不存在" }
                require(old.target == Spy.target) { "目标应用已更新，请先编辑并保存任务" }
            }
            val task = old.copy(enabled = enabled).rearm(ZonedDateTime.now())
            task.validateAgainst(plans)
            persist(Spy.context, plans.map { if (it.id == id) task else it })
        }

        internal fun remove(id: String) = synchronized(Spy) {
            persist(Spy.context, ScheduleStore.read().filterNot { it.id == id })
        }

        internal fun scriptChanged(old: String, new: String?) = synchronized(Spy) {
            val plans = ScheduleStore.read()
            if (plans.none { it.script == old }) return@synchronized
            persist(Spy.context, plans.mapNotNull { task ->
                if (task.script != old) task else new?.let { task.copy(script = it) }
            })
        }

        /** Compatibility entry point. It can only overwrite/cancel the v1 slot. */
        fun set(context: Context, name: String, time: String) = synchronized(Spy) {
            val other = ScheduleStore.read().filterNot { it.id == ScriptSchedule.LEGACY_ID }
            if (name.isEmpty()) {
                persist(context, other)
            } else {
                require(name in Spy.scripts()) { "请先保存脚本" }
                val task = ScriptSchedule(name, time, target = Spy.target, id = ScriptSchedule.LEGACY_ID)
                    .rearm(ZonedDateTime.now())
                task.validateAgainst(other)
                persist(context, listOf(task) + other)
            }
        }

        private fun resetLocalClock(context: Context, reason: String) {
            val now = ZonedDateTime.now()
            val at = now.toInstant().toEpochMilli()
            val updated = ScheduleStore.read().map {
                if (it.dueAt(at)) it.advance(now, "跳过 · $reason") else it.rearm(now)
            }
            if (updated.isNotEmpty()) persist(context, updated)
        }

        private fun launch(context: Context, task: ScriptSchedule, now: Long) {
            check(now - task.nextAt <= MAX_LATE_MS) { "系统延迟超过一小时" }
            check(task.target == Spy.target) { "目标应用已改变，请编辑并重新保存" }
            check(!Spy.recording) { "正在录制操作" }
            check(Spy.state == "idle") { "已有脚本在运行" }
            check(Spy.accessible) { "无障碍服务未连接" }
            check(context.getSystemService(PowerManager::class.java).isInteractive) { "屏幕已关闭" }
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            check(!keyguard.isKeyguardLocked && !keyguard.isDeviceLocked) { "设备未解锁" }
            check(task.script in Spy.scripts()) { "脚本已不存在" }
            Spy.run(task.script, Spy.read(task.script), origin = "定时")
        }

        internal fun deliver(context: Context, now: ZonedDateTime) = synchronized(Spy) {
            val at = now.toInstant().toEpochMilli()
            val plans = ScheduleStore.read()
            val due = plans.filter { it.dueAt(at) }.sortedBy { it.nextAt }
            if (due.isEmpty()) {
                arm(context, plans)
                return@synchronized
            }
            // Advance all due dates before dispatch. Stale broadcasts then have nothing left to run.
            val claimed = plans.map {
                if (it.dueAt(at)) it.advance(now, "已触发 · 启动结果未知") else it
            }
            persist(context, claimed)
            var launched = false
            val outcomes = HashMap<String, ScriptSchedule>()
            for (task in due) {
                val outcome = try {
                    check(!launched) { "其他定时任务已优先启动" }
                    launch(context, task, at)
                    launched = true
                    task.advance(now, "已启动", true)
                } catch (e: Exception) {
                    task.advance(now, "跳过 · " + (e.message ?: "启动失败").take(180))
                }
                Spy.log("定时 · " + task.script + " · " + outcome.result)
                outcomes[task.id] = outcome
            }
            ScheduleStore.write(claimed.map { outcomes[it.id] ?: it })
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == STOP) {
            if (Spy.recording) dev.spy.automation.GestureRecorder.finish()
            Spy.stop()
            Spy.pair(false)
            return
        }
        try {
            synchronized(Spy) {
                when (intent.action) {
                    RUN -> deliver(context, ZonedDateTime.now())
                    Intent.ACTION_BOOT_COMPLETED -> resetLocalClock(context, "设备重启")
                    Intent.ACTION_MY_PACKAGE_REPLACED -> resetLocalClock(context, "应用更新")
                    Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> resetLocalClock(context, "系统时间或时区调整")
                }
            }
        } catch (e: Exception) {
            Spy.log("定时任务调度失败 · " + e.message)
        }
    }
}
