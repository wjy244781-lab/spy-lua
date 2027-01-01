package dev.spy.system

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.spy.Spy
import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal data class PromptResult(val code: Int, val data: Intent?)
internal enum class NetworkDecision { ONCE, SAVE, DENY }

/** All script-initiated interactive requests need a foreground Spy activity. */
internal object SystemPrompt {
    private val main = Handler(Looper.getMainLooper())
    private var owner = WeakReference<Activity>(null)
    private var visible: AlertDialog? = null
    private var next = 7804
    private val pending = mutableMapOf<Int, CompletableFuture<PromptResult>>()

    fun attach(activity: Activity) { owner = WeakReference(activity) }
    fun detach(activity: Activity) {
        if (owner.get() === activity) {
            visible?.dismiss()
            owner.clear()
        }
    }

    fun result(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode !in 7804..8799) return false
        pending.remove(requestCode)?.complete(PromptResult(resultCode, data))
        return true
    }

    private fun <T> await(
        check: () -> Unit,
        timeout: Long,
        start: (Activity, CompletableFuture<T>) -> Unit,
        finish: (CompletableFuture<T>) -> Unit = {}
    ): T {
        check(Looper.myLooper() != Looper.getMainLooper()) { "等待操作不能在主线程运行" }
        check()
        val answer = CompletableFuture<T>()
        main.post {
            if (answer.isDone) return@post
            try {
                val activity = owner.get()?.takeUnless { it.isDestroyed || it.isFinishing }
                    ?: error("请先将应用切到前台并确认授权")
                start(activity, answer)
            } catch (e: Exception) {
                answer.completeExceptionally(e)
            }
        }
        try {
            val end = SystemClock.elapsedRealtime() + timeout
            while (true) {
                check()
                try {
                    return answer.get(60, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    if (SystemClock.elapsedRealtime() >= end) error("等待系统确认超时")
                } catch (e: ExecutionException) {
                    throw (e.cause as? Exception ?: e)
                }
            }
        } finally {
            answer.cancel(false)
            main.post { finish(answer) }
        }
    }

    fun <T> inForeground(block: (Activity) -> T): T =
        await({}, 5_000, { activity, answer -> answer.complete(block(activity)) })

    fun open(intent: Intent): Boolean = inForeground { activity ->
        try {
            activity.startActivity(intent)
            true
        } catch (_: android.content.ActivityNotFoundException) { false }
    }

    @Suppress("DEPRECATION")
    fun launch(intent: Intent, check: () -> Unit): PromptResult {
        var id = -1
        return await(check, 120_000, { activity, answer ->
            id = next
            next = if (next == 8799) 7804 else next + 1
            pending[id] = answer
            activity.startActivityForResult(intent, id)
        }, { pending.remove(id) })
    }

    fun network(script: String, origin: String, method: String, check: () -> Unit): NetworkDecision {
        var dialog: AlertDialog? = null
        return await(check, 120_000, { activity, answer ->
            val title = "允许此脚本联网？"
            val info = "$method   $origin\n\n「$script」可向此站点发送请求，包括脚本可读取的页面内容、文件或设备信息。\n\n" +
                "允许本次对当前运行有效。记住版本后，相同脚本、已加载模块和目标应用可在定时执行时访问此站点。可在工具页撤销。"
            dialog = AlertDialog.Builder(activity).setTitle(title).setMessage(info)
                .setNegativeButton("拒绝") { _, _ -> answer.complete(NetworkDecision.DENY) }
                .setPositiveButton("允许本次") { _, _ -> answer.complete(NetworkDecision.ONCE) }
                .setNeutralButton("记住版本") { _, _ -> answer.complete(NetworkDecision.SAVE) }
                .setOnDismissListener { answer.complete(NetworkDecision.DENY) }.show()
            visible = dialog
        }, {
            if (visible === dialog) visible = null
            dialog?.dismiss()
        })
    }

    fun confirm(title: String, message: String, check: () -> Unit): Boolean {
        var dialog: AlertDialog? = null
        return await(check, 120_000, { activity, answer ->
            dialog = AlertDialog.Builder(activity).setTitle(title)
                .setMessage("脚本「" + Spy.name + "」\n\n" + message)
                .setNegativeButton("取消") { _, _ -> answer.complete(false) }
                .setPositiveButton("允许本次") { _, _ -> answer.complete(true) }
                .setOnDismissListener { answer.complete(false) }.show()
            visible = dialog
        }, {
            if (visible === dialog) visible = null
            dialog?.dismiss()
        })
    }
}
