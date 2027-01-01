package dev.spy.ui

import android.app.AlertDialog
import dev.spy.system.NetworkGrants

internal fun MainActivity.networkPermissions() {
    val entries = NetworkGrants.saved().entries.sortedBy { it.value }
    val dialog = AlertDialog.Builder(this).setTitle("脚本联网授权").setNegativeButton("关闭", null)
    if (entries.isEmpty()) {
        dialog.setMessage("暂无已记住的站点。脚本第一次联网时，请在本应用前台选择允许本次或记住版本。脚本、已加载模块或目标应用改变后会重新确认。").show()
        return
    }
    fun confirm(label: String, action: () -> Unit) {
        AlertDialog.Builder(this).setTitle("撤销联网授权？")
            .setMessage("$label\n\n下次请求时将重新确认，包括定时任务。已发出的请求可能继续执行。")
            .setNegativeButton("取消", null).setPositiveButton("撤销") { _, _ ->
                action()
                networkPermissions()
            }.show()
    }
    dialog.setTitle("选择要撤销的站点")
        .setItems(entries.map { it.value }.toTypedArray()) { _, index ->
            val grant = entries[index]
            confirm(grant.value) { NetworkGrants.revoke(grant.key) }
        }
        .setNeutralButton("全部撤销") { _, _ -> confirm("全部脚本") { NetworkGrants.clear() } }
        .show()
}
