package com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle

import com.tjlabs.tjlabscommon_sdk_android.uvd.common.AttitudeHeading
import com.tjlabs.tjlabscommon_sdk_android.uvd.common.AttitudeSource
import com.tjlabs.tjlabscommon_sdk_android.util.Decimals
import com.tjlabs.tjlabscommon_sdk_android.util.MiniJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VehicleSpeedTest {
    private val model by lazy { VehicleSpeedModel.loadDefault() }

    @Test
    fun modelLoads() {
        assertEquals("inv11-d4-trf-2026-12-17", model.version)
        assertEquals(11, model.nFeatures)
        assertEquals(66, model.nInputs)
        assertEquals(200, model.roots.size)
        assertEquals(6042, model.feat.size)
        assertEquals(67, model.w.size)
        assertEquals(0.1, model.lr)
        assertEquals(40.0, model.speedMaxKmh)
        assertEquals(8.0, model.stopClip)
        assertEquals(0.5, model.stopThreshold)
        assertEquals(listOf("mcrMed", "mcrMean", "mcrP90", "accStd", "accNJerk", "aE1", "aE2", "aE3", "aE4", "aHiFrac", "yawRate"), model.features)
    }

    /** 손으로 만든 트리 2개로 분기(≤ 는 왼쪽)와 base + Σ lr·leaf 를 확인. */
    @Test
    fun treePrediction() {
        val json = """
            {"version":"t","features":["mcrMed","mcrMean","mcrP90","accStd","accNJerk","aE1","aE2","aE3","aE4","aHiFrac","yawRate"],
             "context":["now","lag1s","lag2s","mean5s","mean10s","square"],
             "gbdt":{"base":10.0,"lr":0.5,"roots":[0,3],
               "feat":[3,-1,-1, 65,-1,-1],"thr":[1.5,0,0, 0.25,0,0],
               "left":[1,-1,-1, 4,-1,-1],"right":[2,-1,-1, 5,-1,-1],
               "value":[0,-4.0,6.0, 0,1.0,2.0]},
             "stop":{"mu":[${List(66) { "0" }.joinToString(",")}],"sd":[${List(66) { "1" }.joinToString(",")}],
                     "w":[${List(67) { "0" }.joinToString(",")}],"clip":8,"threshold":0.5},
             "speedMaxKmh":40}
        """.trimIndent()
        val m = VehicleSpeedModel.fromJson(json)
        val x = DoubleArray(66)
        x[3] = 1.5; x[65] = 0.25             // 둘 다 경계와 같음 → 왼쪽
        assertEquals(-4.0, m.leaf(0, x)); assertEquals(1.0, m.leaf(1, x))
        assertEquals(10.0 + 0.5 * -4.0 + 0.5 * 1.0, m.rawSpeed(x))
        x[3] = Math.nextUp(1.5); x[65] = 0.3  // 경계 위 → 오른쪽
        assertEquals(10.0 + 0.5 * 6.0 + 0.5 * 2.0, m.rawSpeed(x))
        assertEquals(0.5, m.stopProbability(x)) // w 가 모두 0 → z = 0 → p = 0.5 (정지 아님)
    }

    /** 실제 모델: 첫 트리를 직접 따라 내려간 값과 leaf() 가 같은지. */
    @Test
    fun realModelFirstTree() {
        val x = DoubleArray(66) { j -> model.mu[j] }
        var n = model.roots[0]
        var depth = 0
        while (model.feat[n] >= 0) { n = if (x[model.feat[n]] <= model.thr[n]) model.left[n] else model.right[n]; depth++ }
        assertTrue(depth <= 4)
        assertEquals(model.value[n], model.leaf(0, x))
        val v = model.rawSpeed(x)
        assertTrue(v.isFinite())
    }

    @Test
    fun roundHalfEven() {
        assertEquals(0.12346, Decimals.roundHalfEven(0.123456, 5))
        // 정확히 가운데(이진으로 표현 가능한 값): 짝수 쪽
        assertEquals(0.0, Decimals.roundHalfEven(0.5, 0))
        assertEquals(2.0, Decimals.roundHalfEven(2.5, 0))
        assertEquals(4.0, Decimals.roundHalfEven(3.5, 0))
        assertEquals(0.125, Decimals.roundHalfEven(0.125, 3))
        assertEquals(0.12, Decimals.roundHalfEven(0.125, 2))   // 0.125 는 이진으로 정확 → 짝수 쪽 0.12
        assertEquals(0.38, Decimals.roundHalfEven(0.375, 2))   // 0.375 정확 → 짝수 쪽 0.38
        // 이진 값 기준: 1.000025 의 실제 이진 값은 1.0000249999999999417… → 내림 (십진 half-even 이면 1.00002 와 같지만 이유가 다름)
        assertEquals(1.00002, Decimals.roundHalfEven(1.000025, 5))
        // 0.100005 의 이진 값은 0.1000049999… → 내림 (십진 문자열로 반올림하면 0.10001 로 틀림)
        assertEquals(0.1, Decimals.roundHalfEven(0.100005, 5))
        // 1.000005 의 이진 값은 1.00000500000000003… → 올림
        assertEquals(1.00001, Decimals.roundHalfEven(1.000005, 5))
        // 0.000015 의 이진 값은 0.0000150000000000000003… → 올림
        assertEquals(0.00002, Decimals.roundHalfEven(0.000015, 5))
        assertEquals(-0.12346, Decimals.roundHalfEven(-0.123455000001, 5))
        assertEquals("0.62", Decimals.format(0.6200001, 3))
        assertEquals("-37.5", Decimals.format(-37.5, 3))
    }

    @Test
    fun quantile() {
        val v = doubleArrayOf(1.0, 2.0, 3.0, 4.0)
        assertEquals(2.5, VehicleSpeedEstimator.quantileSorted(v, 4, 0.5))
        assertEquals(3.7, VehicleSpeedEstimator.quantileSorted(v, 4, 0.9), 1e-12)
        assertEquals(7.0, VehicleSpeedEstimator.quantileSorted(doubleArrayOf(7.0), 1, 0.9))
    }

    @Test
    fun miniJson() {
        val o = MiniJson.parse("""{"a":[1,-2.5e-3,true,null],"b":"x\"y"}""") as Map<*, *>
        assertEquals(listOf(1.0, -0.0025, true, null), o["a"])
        assertEquals("x\"y", o["b"])
    }

    /** 정지한 기기: 계산이 0.5초마다 생기고, 첫 계산 전·정지 중 속도 0, UVD 없음. */
    @Test
    fun stationaryStreaming() {
        val gen = VehicleUvdGenerator(model)
        val comps = ArrayList<VehicleSpeedEstimator.Computation>()
        gen.speed.listener = { comps.add(it) }
        val t0 = 1_700_000_000_000L
        var uvd = 0
        for (i in 0 until 40 * 20) {
            val t = t0 + 25L * i
            val u = gen.onTick(t, doubleArrayOf(0.01, 0.02, 9.81), doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(20.0, -5.0, -40.0), 0.0, 0.0)
            if (u != null) uvd++
            if (t - t0 < 1000) assertEquals(0.0, gen.speed.speedKmh)
        }
        // t_k = t0+1000+500k, t ≥ t_k 표본 2개(t_k, t_k+25)를 받은 틱에서 계산
        assertEquals(t0 + 1000, comps[0].tk)
        assertEquals(t0 + 1025, comps[0].tickTime)
        assertEquals(38, comps.size) // 마지막 표본 t0+19975 → t_k ≤ t0+19950 인 계산 = k 0..37
        assertTrue(comps.all { it.speedKmh == 0.0 || !it.stop })
        assertEquals(0, uvd)
    }

    @Test
    fun accAttitudeAndHeading() {
        // 화면 위(z>0): roll = −a
        val ra = AttitudeSource.fromAcc(doubleArrayOf(1.0, 0.0, 9.0))
        assertEquals(-StrictMath.atan(1.0 / 9.0), ra[0])
        // 단위 쿼터니언 (0,0,0,1) → roll = pitch = 0
        val rg = AttitudeSource.fromGameRotationVector(doubleArrayOf(0.0, 0.0, 0.0, 1.0))
        assertEquals(0.0, rg[0], 0.0); assertEquals(0.0, rg[1], 0.0)
        // 수평에서 z 축 1 rad/s 로 1초 → heading ≈ 57.2958°
        val h = AttitudeHeading()
        for (i in 0..40) h.update(25L * i, doubleArrayOf(0.0, 0.0, 1.0), 0.0, 0.0)
        assertEquals(57.29577951308232, h.headingDeg, 1e-9)
    }

    @Test
    fun uvdEmittedAtOneMeter() {
        // 흔들리는 합성 입력. UVD 가 나오면 길이 ≥ 1, index 는 1부터 1씩
        val gen = VehicleUvdGenerator(model)
        val rnd = java.util.Random(7)
        var idx = 0
        for (i in 0 until 40 * 60) {
            val t = 25L * i
            val ph = i * 0.9
            val acc = doubleArrayOf(0.3 * Math.sin(ph) + rnd.nextGaussian() * 0.5, 0.2 * Math.cos(ph * 1.3) + rnd.nextGaussian() * 0.5, 9.8 + rnd.nextGaussian() * 0.8)
            val gyro = doubleArrayOf(rnd.nextGaussian() * 0.02, rnd.nextGaussian() * 0.02, 0.05 * Math.sin(i * 0.01))
            val mag = doubleArrayOf(20.0 + 8 * Math.sin(i * 0.2), -5.0 + 6 * Math.cos(i * 0.17), -40.0 + 5 * Math.sin(i * 0.23))
            val u = gen.onTick(t, acc, gyro, mag, 0.0, 0.0)
            if (u != null) { idx++; assertEquals(idx, u.index); assertTrue(u.length >= 1.0); assertEquals("DR", u.mode); assertTrue(u.looking) }
        }
    }
}
