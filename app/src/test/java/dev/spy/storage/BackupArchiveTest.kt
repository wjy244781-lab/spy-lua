package dev.spy.storage

import dev.spy.storage.BackupArchive.Item
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(vararg files: Pair<String, ByteArray>): File {
        val file = tmp.newFile()
        ZipOutputStream(file.outputStream()).use { stream ->
            for ((path, data) in files) {
                stream.putNextEntry(ZipEntry(path))
                stream.write(data)
                stream.closeEntry()
            }
        }
        return file
    }

    @Test fun scriptModuleAndTemplateRoundTrip() {
        val items = listOf(Item("入口.lua", false), Item("helper.lua", false), Item("截图.jpg", true))
        val data = listOf("require('helper')".toByteArray(), "return {}".toByteArray(), byteArrayOf(1, 2, 3))
        val file = tmp.newFile()
        BackupArchive.pack(file, items) { data[items.indexOf(it)] }
        var images = 0
        val read = BackupArchive.visit(file, { item, bytes ->
            assertEquals(items.last(), item)
            assertArrayEquals(data.last(), bytes)
            images++
        }) { item, bytes -> assertArrayEquals(data[items.indexOf(item)], bytes) }
        assertEquals(items, read)
        assertEquals(1, images)
        assertEquals(listOf(items[1]), BackupArchive.conflicts(items, listOf(Item("HELPER.lua", false))))
    }

    @Test fun rejectWrongFolderPathsAndType() {
        for (path in listOf("../evil.lua", "scripts/../../a.lua", "scripts/a/b.lua", "scripts/a\\b.lua",
            "scripts/.x.lua", "scripts/config.json", "templates/run.lua", "/scripts/a.lua", "prefs/auth.xml")) {
            val file = zip(path to byteArrayOf(1))
            assertThrows(RuntimeException::class.java) { BackupArchive.visit(file, { _, _ -> }) }
        }
    }

    @Test fun rejectDuplicateInvalidTextAndInflatedContent() {
        val empty = ByteArray(0)
        val repeated = ByteArray(Library.MAX_CODE) { 65 }
        for (file in listOf(
            zip("scripts/One.lua" to empty, "scripts/one.lua" to empty),
            zip("scripts/a.lua" to byteArrayOf(0)),
            zip("scripts/a.lua" to byteArrayOf(-1)),
            zip("scripts/a.lua" to ByteArray(Library.MAX_CODE + 1)),
            zip(*(1..101).map { "scripts/$it.lua" to empty }.toTypedArray()),
            zip(*(1..65).map { "scripts/$it.lua" to repeated }.toTypedArray())
        )) {
            assertThrows(RuntimeException::class.java) { BackupArchive.visit(file, { _, _ -> }) }
        }
    }
}
