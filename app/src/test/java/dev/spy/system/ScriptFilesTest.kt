package dev.spy.system

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.DirectoryNotEmptyException
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ScriptFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val area by lazy { PrivateArea(temp.root) {} }
    private val zip by lazy { ScriptZip(area) {} }
    private fun path(s: String) = ScriptPath.parse(s)

    @Test fun rejectsEscapesAndRejectsAmbiguousNames() {
        for (value in listOf("..", "/", "~/..", "//a", "x/../../bad", "x\\bad", "x//z",
            "x/./z", "x/\u0000", "C:/windows", "content://docs", "A/ ", "a/", "shared://etc",
            "shared:/../tmp", "shared:/a/b/", "shared:/c:/tmp", "a".repeat(256), "f/".repeat(32) + "z")) {
            assertThrows(value, IllegalArgumentException::class.java) { path(value) }
        }
        assertEquals("", path("").value)
        assertEquals("shared:", path("shared:/文件.txt").parent.value)
        assertEquals("shared:/文档/🙂.bin", path("shared:").child("文档").child("🙂.bin").value)
        assertThrows(IllegalArgumentException::class.java) { area.file(path("shared:/doc")) }
    }

    @Test fun privateWritesAreExplicitAndNoRecursiveDelete() {
        val dir = path("结果")
        val src = dir.child("你好.txt")
        val dst = path("export.txt")
        area.mkdir(dir)
        area.write(src, "第一版".toByteArray(), false)
        assertThrows(IllegalArgumentException::class.java) { area.write(src, byteArrayOf(), false) }
        assertThrows(DirectoryNotEmptyException::class.java) { area.delete(dir) }
        assertEquals("第一版", area.read(src, 64).decodeToString())
        area.write(src, "第二版".toByteArray(), true)
        area.move(src, dst)
        assertEquals("第二版", area.read(dst, 64).decodeToString())
        assertNull(area.stat(src))
        assertThrows(IllegalArgumentException::class.java) { area.read(dst, 2) }
        area.delete(dir)
        assertThrows(IllegalArgumentException::class.java) { area.delete(path("")) }
    }

    @Test fun fullFolderAllowsReplacementAndRenameButNeverBecomesUnlistable() {
        val dir = path("full")
        area.mkdir(dir)
        repeat(MAX_FILE_ROWS - 1) { assertTrue(area.file(dir.child("item-$it")).createNewFile()) }
        val last = dir.child("last")
        val renamed = dir.child("renamed")
        val incoming = path("incoming")
        area.write(last, byteArrayOf(1), false)
        area.mkdir(incoming)
        assertThrows(IllegalArgumentException::class.java) { area.mkdir(dir.child("extra")) }
        assertThrows(IllegalArgumentException::class.java) { area.write(renamed, byteArrayOf(), true) }
        assertThrows(IllegalArgumentException::class.java) { area.move(incoming, renamed) }
        area.move(last, renamed)
        area.write(renamed, byteArrayOf(2), true)
        assertArrayEquals(byteArrayOf(2), area.read(renamed, 1))
        assertEquals(MAX_FILE_ROWS, area.list(dir).size)
        area.delete(renamed)
        area.move(incoming, renamed)
        assertTrue(area.stat(renamed)!!.isDir)
        assertEquals(MAX_FILE_ROWS, area.list(dir).size)
    }

    @Test fun failedOrCancelledWriteLeavesPreviousFileIntact() {
        val src = path("original")
        area.write(src, byteArrayOf(7), false)
        val stopped = PrivateArea(temp.root) { throw CancellationException() }
        assertThrows(CancellationException::class.java) { stopped.write(src, byteArrayOf(8), true) }
        assertArrayEquals(byteArrayOf(7), area.read(src, 1))
        assertEquals(listOf("original"), area.list(path("")).map { it.path.name })
    }

    @Test fun byteLimitIsEnforcedOnActualStream() {
        assertThrows(IllegalArgumentException::class.java) {
            ByteArrayInputStream(ByteArray(1000)).readBounded(999) {}
        }
        assertEquals(1000, ByteArrayInputStream(ByteArray(1000)).readBounded(1000) {}.size)
    }

    @Test fun zipRoundtripPreservesFoldersBytesAndRejectsOverwrite() {
        area.mkdir(path("source"))
        area.mkdir(path("source/empty"))
        area.write(path("source/内容.bin"), byteArrayOf(0, 12, -1), false)
        zip.pack(path("source"), path("backup.zip"))
        zip.extract(path("backup.zip"), path("target"))
        assertArrayEquals(byteArrayOf(0, 12, -1), area.read(path("target/内容.bin"), 3))
        assertTrue(area.stat(path("target/empty"))!!.isDir)
        assertThrows(IllegalArgumentException::class.java) { zip.extract(path("backup.zip"), path("target")) }
        assertThrows(IllegalArgumentException::class.java) { zip.pack(path("source"), path("source/sub.zip")) }
    }

    @Test fun zipRejectsTraversalAndNeverPublishesPartialOutput() {
        for (name in listOf("../escape", "shared:/file", "a/../../bad", "/absolute", "a\\b", "test//file")) {
            val bytes = ByteArrayOutputStream()
            ZipOutputStream(bytes).use { out ->
                out.putNextEntry(ZipEntry("first.txt"))
                out.write(1)
                out.closeEntry()
                out.putNextEntry(ZipEntry(name))
                out.write(2)
                out.closeEntry()
            }
            area.write(path("bad.zip"), bytes.toByteArray(), true)
            assertThrows(IllegalArgumentException::class.java) { zip.extract(path("bad.zip"), path("target")) }
            assertNull(area.stat(path("target")))
            assertFalse(File(temp.root, ".workspace-temp/escape").exists())
        }
    }

    @Test fun zipRejectsOverExpandedData() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            out.putNextEntry(ZipEntry("large"))
            val chunk = ByteArray(64 * 1024)
            repeat(257) { out.write(chunk) }
            out.closeEntry()
        }
        area.write(path("large.zip"), bytes.toByteArray(), false)
        assertThrows(IllegalArgumentException::class.java) { zip.extract(path("large.zip"), path("target")) }
        assertNull(area.stat(path("target")))
    }
}
