package dev.spy.storage

import org.junit.Assert.assertThrows
import org.junit.Test

class LibraryTest {
    @Test fun restrictPathsAndExtensions() {
        listOf("../bad.lua", "a/b.lua", "a\\b.lua", ".hidden.lua", "file", " file.lua",
            "a.lua\n", "bad:ads.lua", "x\u0000.lua", "file.lua.exe", "CON.lua").forEach {
            assertThrows(IllegalArgumentException::class.java) { Library.validate(it) }
        }
        Library.validate("图片 01.jpg", true)
        Library.validate("模块 测试.lua")
        assertThrows(IllegalArgumentException::class.java) { Library.validate("module.lua", true) }
    }

    @Test fun byteLimitCountsUtf8() {
        Library.codeBytes("x".repeat(Library.MAX_CODE))
        assertThrows(IllegalArgumentException::class.java) { Library.codeBytes("汉".repeat(100_000)) }
        assertThrows(IllegalArgumentException::class.java) { Library.codeBytes("abc\u0000") }
    }
}
