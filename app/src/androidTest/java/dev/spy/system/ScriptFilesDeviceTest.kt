package dev.spy.system

import android.content.Context
import android.system.Os
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ScriptFilesDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val files = ScriptFiles(context, null) {}
    private val id = "spy-test-" + UUID.randomUUID()

    private fun invoke(method: String, vararg args: Any) =
        files.call("file.$method", JSONArray(args.toList())).get(0)

    @Test fun readWriteMoveArchiveAndPermissionChecks() {
        try {
            assertEquals(true, invoke("mkdir", id))
            invoke("write", "$id/a.txt", "你好")
            invoke("append", "$id/a.txt", "🙂")
            assertEquals("你好🙂", invoke("read", "$id/a.txt"))
            assertThrows(Exception::class.java) { invoke("write", "$id/a.txt", "覆盖") }
            invoke("copy", "$id/a.txt", "$id/b.txt")
            invoke("rename", "$id/b.txt", "c.txt")
            invoke("move", "$id/c.txt", "$id/d.txt")
            invoke("writeBase64", "$id/d.txt", "AAH/", true)
            assertEquals("AAH/", invoke("readBase64", "$id/d.txt"))
            assertEquals(2, (invoke("list", id) as JSONArray).length())
            invoke("zip", id, "$id.zip")
            invoke("unzip", "$id.zip", "$id-out")
            assertEquals("你好🙂", invoke("read", "$id-out/a.txt"))
            assertThrows(Exception::class.java) { invoke("delete", id) }
            assertThrows(Exception::class.java) { invoke("list", "shared:") }
            assertThrows(Exception::class.java) { invoke("read", "../scripts/test.lua") }
            invoke("delete", "$id/a.txt")
            assertEquals(false, invoke("exists", "$id/a.txt"))
        } finally {
            listOf(id, "$id.zip", "$id-out").forEach {
                File(context.filesDir, "workspace/$it").deleteRecursively()
            }
        }
    }

    @Test fun rejectsSymlinksInPrivateWorkspace() {
        invoke("mkdir", id)
        val dir = File(context.filesDir, "workspace/$id")
        val link = File(dir, "link")
        try {
            Os.symlink(context.filesDir.absolutePath, link.absolutePath)
            assertThrows(IllegalArgumentException::class.java) { invoke("list", "$id/link") }
            assertThrows(IllegalArgumentException::class.java) { invoke("write", "$id/link/escape", "x") }
        } finally {
            link.delete()
            dir.delete()
        }
    }
}
