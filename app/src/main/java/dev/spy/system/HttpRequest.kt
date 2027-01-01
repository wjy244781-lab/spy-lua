package dev.spy.system

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Base64
import java.util.Locale

internal data class HttpRequest(
    val uri: URI, val method: String, val headers: Map<String, String>,
    val body: ByteArray?, val timeout: Int, val base64: Boolean,
    val download: String?, val overwrite: Boolean
) {
    val origin: String get() = "${uri.scheme}://${uri.host.lowercase(Locale.ROOT)}" +
        if (uri.port < 0 || uri.port == (if (uri.scheme == "https") 443 else 80)) "" else ":${uri.port}"

    companion object {
        private val headerName = Regex("[A-Za-z0-9_-]{1,80}")
        private val reserved = setOf("connection", "host", "transfer-encoding", "content-length", "upgrade",
            "expect", "te", "trailer", "keep-alive", "accept-encoding")
        private val methods = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")

        private fun address(text: String): URI {
            require(text.length in 1..4096 && text.all { it in '!'..'~' }) { "网址需为 ASCII，中文和空格请先用 http.encode 编码" }
            val url = runCatching { URI(text) }.getOrNull() ?: error("网址格式错误")
            require(!url.host.isNullOrEmpty() && url.rawUserInfo == null && url.fragment == null &&
                (url.port == -1 || url.port in 1..65535) &&
                url.rawAuthority == url.host + if (url.port < 0) "" else ":${url.port}") { "请提供有效主机与端口，不能包含凭据或片段" }
            require(url.scheme == "https" || (url.scheme == "http" && url.host == "127.0.0.1")) {
                "请使用 https:// 地址。仅本机 127.0.0.1 支持明文 HTTP"
            }
            return url
        }

        private fun headers(input: Any?): MutableMap<String, String> {
            val output = sortedMapOf<String, String>(String.CASE_INSENSITIVE_ORDER)
            if (input == null || (input is JSONArray && input.length() == 0)) return output
            require(input is JSONObject && input.length() <= 32) { "headers 需为最多 32 个键的表" }
            var size = 0
            for (key in input.keys()) {
                val value = input.get(key)
                val lower = key.lowercase(Locale.ROOT)
                require(headerName.matches(key) && lower !in reserved && !lower.startsWith("proxy-") &&
                    key !in output && value is String && value.all { it in ' '..'~' }) { "请求头无效、重复或使用了保留字段" }
                size += key.length + value.length
                require(size <= 16_384) { "请求头总长度超过 16 KiB" }
                output[key] = value
            }
            return output
        }

        fun parse(op: String, args: JSONArray): HttpRequest {
            val url = address(args.opt(0) as? String ?: error("缺少网址"))
            val index = if (op == "http.post" || op == "http.download") 2 else 1
            require(args.length() in index..index + 1) { "请检查请求参数数量" }
            val options = when (val value = args.opt(index)) {
                null -> JSONObject()
                is JSONObject -> value
                is JSONArray -> if (value.length() == 0) JSONObject() else error("请求选项应为键值表")
                else -> error("请求选项应为键值表")
            }
            val allowed = mutableSetOf("timeout", "headers")
            if (op == "http.request") allowed.addAll(listOf("method", "body", "bodyBase64"))
            allowed.add(if (op == "http.download") "overwrite" else "base64")
            require(options.keys().asSequence().all { it in allowed }) { "含有未知的请求选项" }
            val timeout = options.opt("timeout") ?: 10000L
            require(timeout is Number && timeout.toDouble() == timeout.toInt().toDouble() &&
                timeout.toInt() in 250..60000) { "timeout 应为 250 到 60000 毫秒的整数" }
            val method = when (op) {
                "http.post" -> "POST"
                "http.request" -> options.optString("method", "GET").uppercase(Locale.ROOT)
                "http.get", "http.download" -> "GET"
                else -> error("未知网络操作")
            }
            require(method in methods) { "不支持的 HTTP 方法" }
            val headers = headers(options.opt("headers"))
            val raw = if (op == "http.post") args.get(1) else options.opt("body")
            val encoded = options.opt("bodyBase64")
            require(raw == null || encoded == null) { "body 和 bodyBase64 只能选一个" }
            val body = when {
                encoded != null -> runCatching { Base64.getDecoder().decode(encoded as String) }
                    .getOrElse { error("bodyBase64 无效") }
                raw is String -> raw.encodeToByteArray()
                raw != null -> error("请求体应为文本。表请先用 json.encode 编码")
                else -> null
            }
            if (body != null) {
                require(method != "GET" && method != "HEAD") { "$method 不允许请求体" }
                headers.putIfAbsent("Content-Type", if (encoded == null) "text/plain; charset=UTF-8" else "application/octet-stream")
            }
            val download = if (op == "http.download") {
                val path = args.opt(1) as? String ?: error("请指定保存路径")
                require(!ScriptPath.parse(path).root) { "请指定下载文件名" }
                path
            } else null
            for (key in listOf("overwrite", "base64")) {
                require(!options.has(key) || options.get(key) is Boolean) { "$key 需为布尔值" }
            }
            return HttpRequest(url, method, headers, body, timeout.toInt(), options.optBoolean("base64"),
                download, options.optBoolean("overwrite"))
        }
    }
}
