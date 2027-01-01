package dev.spy.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class WirelessRulesTest {
    @Test fun bluetoothAddressRejectsMalformedAndBroadcast() {
        assertEquals("A0:B1:C2:D3:E4:F5", WirelessRules.address("a0:b1:c2:d3:e4:f5"))
        listOf("00:00:00:00:00:00", "FF:FF:FF:FF:FF:FF", "f:a:b:c:d:e", "A0:B1:C2:D3:E4:F5 ", "zz:bb:cc:dd:ee:ff")
            .forEach { assertThrows(IllegalArgumentException::class.java) { WirelessRules.address(it) } }
    }

    @Test fun serviceUuidMustBeCanonical() {
        assertEquals(WirelessRules.SPP, WirelessRules.uuid(WirelessRules.SPP.uppercase()).toString())
        assertThrows(IllegalArgumentException::class.java) { WirelessRules.uuid("1-1-1-1-1") }
        assertThrows(IllegalArgumentException::class.java) { WirelessRules.uuid("1101") }
    }

    @Test fun limitsAreValidatedWithoutRounding() {
        assertEquals(5000, WirelessRules.number(null, 5000))
        assertEquals(500, WirelessRules.number(500.0, 1000))
        assertEquals(30000, WirelessRules.number(30000, 1000))
        assertEquals(255, WirelessRules.number(255.0, 0, 0..255))
        listOf(499, 30001, -1, 1000.01, Double.POSITIVE_INFINITY, Double.NaN, "600").forEach {
            assertThrows(IllegalArgumentException::class.java) { WirelessRules.number(it, 1000) }
        }
        assertThrows(IllegalArgumentException::class.java) { WirelessRules.number(256.0, 0, 0..255) }
    }

    @Test fun wifiNamesUseUtf8AndNoCredentialsAppearInErrors() {
        WirelessRules.credentials("例".repeat(10) + "01", "")
        WirelessRules.credentials("Open network", "12345678")
        WirelessRules.credentials("  leading and trailing spaces  ", "x".repeat(63))
        listOf("", "a".repeat(33), "例".repeat(11), "bad\nname").forEach {
            assertThrows(IllegalArgumentException::class.java) { WirelessRules.credentials(it, "") }
        }
        listOf("abcdefg", "a".repeat(64), "bad\npassword", "🚫example").forEach {
            val e = assertThrows(IllegalArgumentException::class.java) { WirelessRules.credentials("test", it) }
            assertFalse(e.message.orEmpty().contains(it))
        }
    }

    @Test fun deduplicateAddressesKeepStrongestAndCapMemory() {
        val samples = WirelessSamples<String>(2)
        samples.add("", -5, "missing")
        samples.add("a", -73, "first")
        samples.add("B", -60, "second")
        samples.add("A", -80, "weaker")
        assertEquals(listOf("second", "first"), samples.sorted())
        samples.add("C", -64, "cap")
        samples.add("A", -45, "stronger")
        assertEquals(listOf("stronger", "second"), samples.sorted())
    }
}
