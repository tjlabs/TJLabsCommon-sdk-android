package com.tjlabs.tjlabscommon_sdk_android.rfd

import com.tjlabs.tjlabscommon_sdk_android.RfdConfig
import com.tjlabs.tjlabscommon_sdk_android.ScanMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RfdLogicTest {
    private val feaa = "0000feaa-0000-1000-8000-00805f9b34fb"
    private val ibeacon = byteArrayOf(0x02, 0x15, 0x01)

    private fun ad(name: String?, uuids: List<String> = emptyList(), apple: ByteArray? = null) = Advertisement(name, uuids, apple)

    /** [C-Common-70] FEAA 광고도 이름 정규식(부분 일치)과 맞아야 받는다. iBeacon 도 같다. */
    @Test
    fun wardAllNeedsNamePattern() {
        val f = WardFilter(RfdConfig())
        assertEquals("TJ-00CB-00000276-0000", f.wardName(ad("TJ-00CB-00000276-0000", listOf(feaa))))
        assertEquals("XTJ-ffCB-1", f.wardName(ad("XTJ-ffCB-1", listOf(feaa.uppercase()))))
        assertNull(f.wardName(ad("Other-Eddystone", listOf(feaa))))           // 다른 회사 Eddystone
        assertNull(f.wardName(ad(null, listOf(feaa))))                         // 이름 없음
        assertEquals("TJ-10CB", f.wardName(ad("TJ-10CB", apple = ibeacon)))   // iBeacon
        assertNull(f.wardName(ad("TJ-10CB", apple = byteArrayOf(0x02, 0x16))))
        assertNull(f.wardName(ad("TJ-10CB")))                                 // ward 도 iBeacon 도 아님
    }

    @Test
    fun scanModes() {
        fun f(m: ScanMode) = WardFilter(RfdConfig(scanMode = m))
        assertNull(f(ScanMode.ONLY_WARD).wardName(ad("TJ-10CB", apple = ibeacon)))
        assertEquals("TJ-10CB", f(ScanMode.ONLY_WARD).wardName(ad("TJ-10CB", listOf(feaa))))
        assertNull(f(ScanMode.ONLY_IBEACON).wardName(ad("TJ-10CB", listOf(feaa))))
        assertEquals("NI-011-0000-7", f(ScanMode.ONLY_SEI).wardName(ad("NI-011-0000-7")))
        assertEquals("NI-011-0000-7", f(ScanMode.WARD_SEI).wardName(ad("NI-011-0000-7")))
        assertEquals("TJ-10CB", f(ScanMode.WARD_SEI).wardName(ad("TJ-10CB", listOf(feaa))))
        assertEquals("anything", f(ScanMode.NO_FILTER).wardName(ad("anything")))
        assertNull(f(ScanMode.NO_FILTER).wardName(ad("")))
    }

    @Test
    fun invalidRegexIsLiteral() {
        val f = WardFilter(RfdConfig(wardNamePattern = "TJ-[("))
        assertEquals("aTJ-[(b", f.wardName(ad("aTJ-[(b", listOf(feaa))))
        assertNull(f.wardName(ad("TJ-00CB", listOf(feaa))))
    }

    /** [C-Common-71] 경계 포함. core §1. */
    @Test
    fun rssiRangeInclusive() {
        val w = RssiWindow(-100, -40)
        assertTrue(w.add("a", -100, 0)); assertTrue(w.add("a", -40, 0))
        assertFalse(w.add("a", -101, 0)); assertFalse(w.add("a", -39, 0))
        assertEquals(mapOf("a" to -70.0), w.aggregate(0))
    }

    /** core rfd/02-aggregate.md §3 표. */
    @Test
    fun floorTwoDecimals() {
        fun mean(vararg v: Int): Double? {
            val w = RssiWindow(-100, -40)
            v.forEach { w.add("x", it, 10) }
            return w.aggregate(10)["x"]
        }
        assertEquals(-75.5, mean(-75, -76))
        assertEquals(-75.67, mean(-75, -76, -76))
        assertEquals(-80.67, mean(-80, -81, -81))
        assertEquals(-62.0, mean(-62))
    }

    /** 창 [now − 1 s, now]. 밖은 지운다 ([C-Common-05] 빈 맵). */
    @Test
    fun window() {
        val w = RssiWindow(-100, -40)
        val s = 1_000_000_000L
        w.add("a", -60, 10 * s - s)       // 경계: 포함
        w.add("b", -70, 10 * s - s - 1)   // 창 밖
        w.add("a", -80, 10 * s)
        assertEquals(mapOf("a" to -70.0), w.aggregate(10 * s))
        assertEquals(emptyMap<String, Double>(), w.aggregate(12 * s))
        w.add("c", -50, 12 * s); w.clear()
        assertTrue(w.aggregate(12 * s).isEmpty())
    }

    @Test
    fun throttle() {
        val t = ScanStartThrottle()
        repeat(4) { assertEquals(0L, t.delayBeforeStart(1000L + it)); t.recordStart(1000L + it) }
        assertEquals(30_000L + 1000 - 2000, t.delayBeforeStart(2000))
        assertEquals(0L, t.delayBeforeStart(31_000))
    }
}
