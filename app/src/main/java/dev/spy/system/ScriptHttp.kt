package dev.spy.system

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException

internal class ScriptHttp(
    private val authorize: (String, String, () -> Unit) -> Unit,
    private val checkpoint: () -> Unit,
    private val files: () -> ScriptFiles
) {
    private companion object {
        // Bound even stuck resolver / TLS calls. Never queue an operation beyond its run.
        val workers = ThreadPoolExecutor(0, 3, 10, TimeUnit.SECONDS, SynchronousQueue(),
            { work -> Thread(work, "Spy-HTTP") })
        const val TEXT_LIMIT = 256 * 1024
    }

    private data class Response(val status: Int, val headers: JSONObject, val bytes: ByteArray)

    fun call(op: String, args: JSONArray): JSONArray {
        if (op == "http.encode") {
            val value = args.opt(0)
            require(args.length() == 1 && value is String) { "请指定要编码的文本" }
            return JSONArray().put(URLEncoder.encode(value, "UTF-8").replace("+", "%20"))
        }
        val request = HttpRequest.parse(op, args)
        authorize(request.origin, request.method, checkpoint)
        checkpoint()
        val result = fetch(request)
        checkpoint()
        val success = result.status in 200..299
        val info = JSONObject().put("status", result.status).put("ok", success)
            .put("headers", result.headers).put("size", result.bytes.size)
        if (request.download != null && success) {
            files().writeBytes(request.download, result.bytes, request.overwrite)
            info.put("path", request.download)
        } else if (request.base64) {
            info.put("body", Base64.getEncoder().encodeToString(result.bytes))
        } else {
            info.put("body", result.bytes.decodeToString())
        }
        return JSONArray().put(info)
    }

    private fun fetch(request: HttpRequest): Response {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(request.timeout.toLong())
        val future = try {
            workers.submit(Callable { exchange(request, end) })
        } catch (_: RejectedExecutionException) {
            error("网络服务繁忙，请稍后重试")
        }
        try {
            while (true) {
                checkpoint()
                if (future.isDone) return future.get()
                val remaining = end - System.nanoTime()
                check(remaining > 0) { "网络请求超时" }
                try {
                    return future.get(minOf(remaining, 50_000_000L), TimeUnit.NANOSECONDS)
                } catch (_: TimeoutException) {
                    // Let the script pause or stop while Android is waiting for I/O.
                }
            }
        } catch (e: ExecutionException) {
            when (val problem = e.cause) {
                is SocketTimeoutException -> error("网络请求超时")
                is SSLException -> error("HTTPS 连接或证书校验失败")
                is UnknownHostException -> error("无法解析站点地址")
                is IOException -> error("网络连接失败，请检查网络和服务")
                is IllegalStateException -> throw problem
                else -> error("网络请求失败")
            }
        } finally {
            if (!future.isDone) future.cancel(true)
        }
    }

    private fun exchange(request: HttpRequest, end: Long): Response {
        fun active() {
            check(!Thread.currentThread().isInterrupted && System.nanoTime() < end) { "网络请求超时或已取消" }
        }
        val url = request.uri.toURL()
        val connection = (if (url.host == "127.0.0.1") url.openConnection(Proxy.NO_PROXY)
            else url.openConnection()) as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = request.timeout
            connection.readTimeout = request.timeout
            connection.requestMethod = request.method
            request.headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            active()
            if (request.body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(request.body.size)
                connection.outputStream.use { output ->
                    active()
                    output.write(request.body)
                }
            }
            active()
            val status = connection.responseCode
            check(status in 100..599) { "服务返回无效的 HTTP 状态码" }
            val headers = JSONObject()
            var headerSize = 0
            for ((key, values) in connection.headerFields) {
                if (key == null) continue
                val text = values.joinToString(", ")
                headerSize += key.length + text.length
                check(headerSize <= 32768 && headers.length() < 128) { "响应头过大" }
                headers.put(key.lowercase(Locale.ROOT), text)
            }
            val limit = if (request.download != null && status in 200..299) MAX_FILE_BYTES else TEXT_LIMIT
            val data = ByteArrayOutputStream()
            if (request.method != "HEAD" && status !in listOf(204, 205, 304)) {
                val stream = if (status >= 400) connection.errorStream else connection.inputStream
                stream?.use {
                    val buffer = ByteArray(16384)
                    while (true) {
                        active()
                        val count = it.read(buffer)
                        if (count == -1) break
                        check(data.size() + count <= limit) { "响应超过 ${limit / 1024} KiB" }
                        data.write(buffer, 0, count)
                    }
                }
            }
            return Response(status, headers, data.toByteArray())
        } finally {
            connection.disconnect()
        }
    }
}
