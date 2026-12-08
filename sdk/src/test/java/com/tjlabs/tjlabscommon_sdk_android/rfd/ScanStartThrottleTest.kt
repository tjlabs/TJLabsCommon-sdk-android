package com.tjlabs.tjlabscommon_sdk_android.rfd

import org.junit.Assert.assertEquals
import org.junit.Test

class ScanStartThrottleTest {
    @Test
    fun allowsUpToMaxStartsInWindow() {
        val t = ScanStartThrottle(windowMillis = 30_000L, maxStarts = 4)
        repeat(4) { i ->
            assertEquals(0L, t.delayBeforeStart(1_000L * i))
            t.recordStart(1_000L * i)
        }
        // 5 번째는 첫 시작(0 ms) + 30 s 까지 기다린다
        assertEquals(26_000L, t.delayBeforeStart(4_000L))
    }

    @Test
    fun windowSlides() {
        val t = ScanStartThrottle(windowMillis = 30_000L, maxStarts = 4)
        listOf(0L, 1_000L, 2_000L, 3_000L).forEach { t.recordStart(it) }
        assertEquals(0L, t.delayBeforeStart(30_000L))
        t.recordStart(30_000L)
        assertEquals(1_000L, t.delayBeforeStart(30_000L))
    }
}
