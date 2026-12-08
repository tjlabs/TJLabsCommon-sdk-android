package com.tjlabs.tjlabscommon_sdk_android.rfd

/**
 * Android startScan 스로틀(같은 앱 30 초에 5 회 넘게 시작하면 SCAN_FAILED_SCANNING_TOO_FREQUENTLY · 결과 없음) 회피.
 * 포그라운드 ⇄ 백그라운드를 빠르게 오가도 30 초 창 안의 시작을 [maxStarts] 회로 묶는다 (기본 4 회 — 앱의 다른 스캔 몫 1 회 여유).
 * 시각은 호출하는 쪽이 넘긴다 (elapsedRealtime) — 순수 계산이라 단위 테스트 대상.
 */
internal class ScanStartThrottle(
    private val windowMillis: Long = 30_000L,
    private val maxStarts: Int = 4,
) {
    private val starts = ArrayDeque<Long>()

    /** 지금 시작해도 되면 0, 아니면 기다려야 할 시간(ms) */
    @Synchronized
    fun delayBeforeStart(nowMillis: Long): Long {
        prune(nowMillis)
        if (starts.size < maxStarts) return 0L
        return (starts.first() + windowMillis - nowMillis).coerceAtLeast(1L)
    }

    @Synchronized
    fun recordStart(nowMillis: Long) {
        prune(nowMillis)
        starts.addLast(nowMillis)
    }

    private fun prune(nowMillis: Long) {
        while (starts.isNotEmpty() && nowMillis - starts.first() >= windowMillis) starts.removeFirst()
    }
}
