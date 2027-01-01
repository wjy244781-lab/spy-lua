package dev.spy.system

import android.content.Context
import dev.spy.BuildConfig
import dev.spy.Spy
import java.security.MessageDigest

/** Each loaded module extends the identity before its text is returned to Lua. */
internal class NetworkGrants(private val name: String, source: String, target: String) {
    companion object {
        private val store get() = Spy.context.getSharedPreferences("network_grants", Context.MODE_PRIVATE)
        fun saved() = store.all.mapValues { it.value.toString() }.toSortedMap()
        fun revoke(key: String) = store.edit().remove(key).apply()
        fun clear() = store.edit().clear().apply()

        private fun digest(text: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }

    private var revision = digest("$target\u0000$name\u0000$source")
    private val decisions = mutableMapOf<String, Boolean>()

    fun loaded(file: String, code: String) {
        revision = digest("$revision\u0000$file\u0000$code")
    }

    fun authorize(origin: String, method: String, checkpoint: () -> Unit) {
        check(BuildConfig.NETWORK_ENABLED) { "此独立应用未启用联网功能" }
        val key = digest("$revision\u0000$origin")
        if (store.contains(key)) return
        if (key !in decisions) {
            check(decisions.size < 20) { "本次运行请求授权的站点或版本过多" }
            val answer = SystemPrompt.network(name, origin, method, checkpoint)
            checkpoint()
            when (answer) {
                NetworkDecision.SAVE -> {
                    check(store.all.size < 100) { "已记住 100 项授权，请先在工具页清理" }
                    store.edit().putString(key, "$name  ·  ${revision.take(8)}\n$origin").apply()
                    return
                }
                NetworkDecision.ONCE -> decisions[key] = true
                NetworkDecision.DENY -> decisions[key] = false
            }
        }
        check(decisions[key] == true) { "已拒绝脚本访问 $origin" }
    }
}
