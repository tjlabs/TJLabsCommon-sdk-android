package com.tjlabs.tjlabscommon_sdk_android.rfd

import com.tjlabs.tjlabscommon_sdk_android.CommonInternalApi
import com.tjlabs.tjlabscommon_sdk_android.RfdConfig
import com.tjlabs.tjlabscommon_sdk_android.ScanMode
import java.util.ArrayDeque

/** 광고 하나에서 판정에 필요한 것만 뺀 값. Android `ScanRecord` 에 기대지 않아 JVM 테스트가 된다. */
internal class Advertisement(
    val name: String?,
    /** service UUID 목록과 service data 키 (소문자 128비트 문자열) */
    val serviceUuids: Collection<String>,
    /** manufacturer `0x004C` 데이터. 없으면 null */
    val appleManufacturerData: ByteArray?,
)

/**
 * ward 판정 (core rfd/01-ward-name.md + design.md [C-Common-70]).
 * FEAA(ward) 광고도 이름이 [RfdConfig.wardNamePattern] 과 부분 일치해야 받는다. 정규식이 잘못되면 글자 그대로 찾는다.
 */
@OptIn(CommonInternalApi::class)
internal class WardFilter(config: RfdConfig) {
    private val mode = config.scanMode
    private val wardUuid = config.wardServiceUuid.lowercase()
    private val namePattern = runCatching { Regex(config.wardNamePattern) }.getOrElse { Regex(Regex.escape(config.wardNamePattern)) }
    private val seiPrefix = config.seiNamePrefix

    /** 받을 광고면 ward 이름(local name 전체), 아니면 null. */
    fun wardName(ad: Advertisement): String? {
        val name = ad.name?.takeIf { it.isNotEmpty() } ?: return null
        val ok = when (mode) {
            ScanMode.WARD_ALL -> isWard(ad, name) || isIBeacon(ad, name)
            ScanMode.ONLY_WARD -> isWard(ad, name)
            ScanMode.ONLY_IBEACON -> isIBeacon(ad, name)
            ScanMode.ONLY_SEI -> isSei(name)
            ScanMode.WARD_SEI -> isWard(ad, name) || isSei(name)
            ScanMode.NO_FILTER -> true
        }
        return if (ok) name else null
    }

    private fun isWard(ad: Advertisement, name: String): Boolean =
        ad.serviceUuids.any { it.equals(wardUuid, ignoreCase = true) } && namePattern.containsMatchIn(name)

    private fun isIBeacon(ad: Advertisement, name: String): Boolean {
        val d = ad.appleManufacturerData ?: return false
        return d.size >= 2 && d[0] == 0x02.toByte() && d[1] == 0x15.toByte() && namePattern.containsMatchIn(name)
    }

    private fun isSei(name: String): Boolean = name.startsWith(seiPrefix)
}

/**
 * RSSI 창 (core rfd/02-aggregate.md §1~§3).
 * 샘플 시각은 부팅 후 경과 시계(ns). [minRssi] ≤ rssi ≤ [maxRssi] 만 넣는다.
 */
internal class RssiWindow(
    private val minRssi: Int,
    private val maxRssi: Int,
    private val windowNanos: Long = 1_000_000_000L,
) {
    private class Sample(val name: String, val rssi: Int, val tNanos: Long)

    private val samples = ArrayDeque<Sample>()

    @Synchronized
    fun add(name: String, rssi: Int, tNanos: Long): Boolean {
        if (rssi < minRssi || rssi > maxRssi) return false
        samples.addLast(Sample(name, rssi, tNanos))
        return true
    }

    @Synchronized
    fun clear() = samples.clear()

    /** 창 `[now − 1 s, now]` 의 ward 별 평균, 소수 둘째 자리 내림. 창 밖 샘플은 지운다. */
    @Synchronized
    fun aggregate(nowNanos: Long): Map<String, Double> {
        val from = nowNanos - windowNanos
        samples.removeAll { it.tNanos < from }
        val sum = LinkedHashMap<String, LongArray>()
        for (s in samples) {
            if (s.tNanos > nowNanos) continue
            val a = sum.getOrPut(s.name) { LongArray(2) }
            a[0] += s.rssi.toLong(); a[1]++
        }
        val out = LinkedHashMap<String, Double>(sum.size)
        for ((k, a) in sum) out[k] = floor2(a[0].toDouble() / a[1])
        return out
    }

    companion object {
        /** `floor(mean × 100) / 100` (core §3). */
        fun floor2(mean: Double): Double = Math.floor(mean * 100.0) / 100.0
    }
}

/**
 * Android startScan 스로틀(같은 앱 30 초에 5 회 넘게 시작하면 결과 없음) 회피. 30 초에 4 회로 묶는다 (2.0 1.0.34 그대로).
 * 프로세스에 하나 ([shared]) — OS 가 앱 단위로 센다 (platform.md "인스턴스").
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

    companion object {
        val shared = ScanStartThrottle()
    }
}
