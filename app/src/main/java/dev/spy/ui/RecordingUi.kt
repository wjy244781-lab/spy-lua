package dev.spy.ui

import android.app.AlertDialog
import android.content.Intent
import dev.spy.Spy
import dev.spy.automation.AutomationService
import dev.spy.automation.GestureRecorder

internal fun MainActivity.recordGuide() {
    if (Spy.recording) {
        GestureRecorder.finish()
        tick()
        return
    }
    if (!Spy.accessible) { accessGuide(); return }
    if (Spy.target.isEmpty() || Spy.target == packageName) {
        AlertDialog.Builder(this).setTitle("先选择目标应用")
            .setMessage("录制限定在一个外部应用内。选择后，再点手势录制。")
            .setNegativeButton("取消", null).setPositiveButton("选择应用") { _, _ -> chooseTarget() }.show()
        return
    }
    val target = Spy.target
    AlertDialog.Builder(this).setTitle("录制单指和多指手势")
        .setMessage("仅限 $target\n\n进入目标页面后，点浮条的“开始”。红框内的点击、长按、滑动及双指缩放等会在全部抬手后真实执行一次。每根手指的轨迹、起始时间和时长会保存到本机脚本库。\n\n不记录文字或截图。请避开支付、密码与私人页面。可拖动浮条，点暂停可自由操作，点完成保存。最多 100 步、12000 个点或 10 分钟。")
        .setNegativeButton("取消", null).setPositiveButton("同意并准备") { _, _ ->
            guard {
                val service = AutomationService.current ?: error("无障碍服务已断开")
                check(Spy.target == target) { "目标已更改" }
                GestureRecorder.prepare(service, target)
                val intent = packageManager.getLaunchIntentForPackage(target)
                if (intent != null) runCatching { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { toast("请手动打开目标应用") }
                else toast("请手动打开目标应用")
                tick()
            }
        }.show()
}
