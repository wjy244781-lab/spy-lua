package dev.spy.system

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.spy.Spy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ScriptHttpDeviceTest {
    private val files = ScriptFiles(Spy.context, null) {}
    private val http = ScriptHttp({ origin, _, _ -> assertTrue(origin.startsWith("http://127.0.0.1:")) }, {}) { files }

    private fun exchange(status: String, data: String, test: (String) -> Unit): String {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 4000
            val task = FutureTask {
                server.accept().use { socket ->
                    socket.soTimeout = 4000
                    val reader = socket.getInputStream().bufferedReader()
                    val method = reader.readLine()
                    val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                    val size = headers.find { it.startsWith("content-length:", true) }
                        ?.substringAfter(':')?.trim()?.toInt() ?: 0
                    val body = CharArray(size) { reader.read().toChar() }.concatToString()
                    val content = data.encodeToByteArray()
                    val response = "HTTP/1.1 $status\r\nContent-Length: ${content.size}\r\n" +
                        "X-Example: yes\r\nLocation: https://example.invalid/\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().apply { write(response.encodeToByteArray()); write(content); flush() }
                    "$method\n$body"
                }
            }
            Thread(task).start()
            test("http://127.0.0.1:${server.localPort}/sample")
            return task.get(4, TimeUnit.SECONDS)
        }
    }

    @Test fun postAndStatus() {
        val message = exchange("201 Created", "中文") { url ->
            val response = http.call("http.post", JSONArray().put(url).put("a=1")).getJSONObject(0)
            assertEquals(201, response.getInt("status"))
            assertEquals("yes", response.getJSONObject("headers").getString("x-example"))
            assertEquals("中文", response.getString("body"))
        }
        assertEquals("POST /sample HTTP/1.1\na=1", message)
        exchange("302 Found", "redirect") { url ->
            val result = http.call("http.get", JSONArray().put(url)).getJSONObject(0)
            assertEquals(302, result.getInt("status"))
            assertFalse(result.getBoolean("ok"))
        }
    }

    @Test fun binaryDownloadAndErrorsLeaveExistingFileIntact() {
        val file = "network-${System.nanoTime()}.bin"
        try {
            exchange("200 OK", "\u0000雪") { url ->
                val result = http.call("http.download", JSONArray().put(url).put(file)).getJSONObject(0)
                assertEquals(file, result.getString("path"))
            }
            exchange("404 Not Found", "missing") { url ->
                val result = http.call("http.download", JSONArray().put(url).put(file)
                    .put(JSONObject().put("overwrite", true))).getJSONObject(0)
                assertEquals(404, result.getInt("status"))
                assertEquals("missing", result.getString("body"))
            }
            assertEquals("\u0000雪", files.readBytes(file).decodeToString())
        } finally {
            runCatching { files.call("file.delete", JSONArray().put(file)) }
        }
    }

    @Test fun invalidUrlsAndHeadersAreRejectedBeforeAuthorization() {
        val denied = ScriptHttp({ _, _, _ -> fail("unexpected authorization") }, {}) { files }
        for (url in listOf("http://example.com/", "https://user@host/", "file:///local", "http://127.0.0.1.evil/")) {
            assertThrows(IllegalArgumentException::class.java) { denied.call("http.get", JSONArray().put(url)) }
        }
        for (header in listOf("hOst", "Content-Length", "Proxy-Authorization", "Bad\nKey")) {
            val options = JSONObject().put("headers", JSONObject().put(header, "value"))
            assertThrows(IllegalArgumentException::class.java) {
                denied.call("http.request", JSONArray().put("https://example.com/").put(options))
            }
        }
        assertEquals("%E9%9B%AA%20%2B", denied.call("http.encode", JSONArray().put("雪 +")).getString(0))
    }

    @Test fun patchAndBase64() {
        val line = exchange("200 OK", "abc") { url ->
            val options = JSONObject().put("method", "PATCH").put("bodyBase64", "YWJj").put("base64", true)
            val item = http.call("http.request", JSONArray().put(url).put(options)).getJSONObject(0)
            assertEquals("YWJj", item.getString("body"))
        }
        assertEquals("PATCH /sample HTTP/1.1\nabc", line)
    }
}
