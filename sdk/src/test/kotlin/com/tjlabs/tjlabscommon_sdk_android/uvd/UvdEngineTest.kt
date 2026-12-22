package com.tjlabs.tjlabscommon_sdk_android.uvd

import com.tjlabs.tjlabscommon_sdk_android.MagBias
import com.tjlabs.tjlabscommon_sdk_android.SensorSample
import com.tjlabs.tjlabscommon_sdk_android.UserMode
import com.tjlabs.tjlabscommon_sdk_android.UserVelocity
import com.tjlabs.tjlabscommon_sdk_android.VehicleStop
import com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle.VehicleSpeedModel
import com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle.VehicleUvdGenerator
import com.tjlabs.tjlabscommon_sdk_android.util.Decimals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class UvdEngineTest {
    private val model by lazy { VehicleSpeedModel.loadDefault() }

    /** 흔들림 + 주기적 정지가 섞인 합성 주행. 같은 seed 면 같은 표본. */
    private fun drive(seconds: Int, seed: Long = 7, t0: Long = 1_700_000_000_000L): List<SensorSample> {
        val rnd = java.util.Random(seed)
        return List(40 * seconds) { i ->
            val moving = (i / (40 * 15)) % 2 == 0 // 15초 주행, 15초 정지
            val amp = if (moving) 1.0 else 0.02
            val ph = i * 0.9
            SensorSample(
                mobileTime = t0 + 25L * i + (if (i % 97 == 0) 3 else 0),
                acc = listOf(amp * (0.3 * Math.sin(ph) + rnd.nextGaussian() * 0.5), amp * (0.2 * Math.cos(ph * 1.3) + rnd.nextGaussian() * 0.5), 9.8 + amp * rnd.nextGaussian() * 0.8),
                gyro = listOf(amp * rnd.nextGaussian() * 0.02, amp * rnd.nextGaussian() * 0.02, amp * 0.05 * Math.sin(i * 0.01)),
                mag = listOf(20.0 + amp * 8 * Math.sin(i * 0.2), -5.0 + amp * 6 * Math.cos(i * 0.17), -40.0 + amp * 5 * Math.sin(i * 0.23), 1.0, 2.0, 3.0),
                roll = if (i < 3) Double.NaN else 0.01 * Math.sin(i * 0.05),
                pitch = if (i < 3) Double.NaN else 0.02,
                pressure = 1013.25,
            )
        }
    }

    private fun run(e: UvdEngine, samples: List<SensorSample>): Pair<List<UserVelocity>, List<VehicleStop>> {
        val u = ArrayList<UserVelocity>(); val s = ArrayList<VehicleStop>()
        samples.forEach { x -> e.onTick(x)?.let { o -> o.uvd?.let(u::add); o.stop?.let(s::add) } }
        return u to s
    }

    /** 차량 모드 수치가 프로토타입(VehicleUvdGenerator, UVD 3.0 생성기)과 같다. 값은 소수 셋째 자리 반올림. */
    @Test
    fun vehicleMatchesPrototype() {
        val samples = drive(120)
        val proto = VehicleUvdGenerator(model)
        val expected = samples.mapNotNull { s ->
            proto.onTick(s.mobileTime, s.acc.toDoubleArray(), s.gyro.toDoubleArray(), s.mag.toDoubleArray(), s.roll, s.pitch)
        }
        val (got, _) = run(UvdEngine(model, null, UserMode.VEHICLE), samples)
        assertTrue(expected.isNotEmpty(), "합성 주행에서 UVD 가 나와야 비교가 된다")
        assertEquals(expected.size, got.size)
        expected.zip(got).forEach { (p, g) ->
            assertEquals(p.mobileTime, g.mobileTime); assertEquals(p.index, g.index)
            assertEquals(Decimals.roundHalfEven(p.length, 3), g.length)
            assertEquals(Decimals.roundHalfEven(p.heading, 3), g.heading)
            assertEquals(Decimals.roundHalfEven(p.speedKmh, 3), g.velocity)
            assertEquals(UserMode.VEHICLE, g.mode); assertTrue(g.looking)
        }
    }

    /** 바이어스를 넣으면 프로토타입에 같은 초기값을 준 것과 같다 ([C-Common-87]). */
    @Test
    fun initialBias() {
        val samples = drive(40, seed = 3)
        val b = MagBias(List(9) { if (it % 4 == 0) 2.0 else 0.1 }, listOf(1.0, -2.0, 0.5))
        val proto = VehicleUvdGenerator(model, b.h.toDoubleArray(), b.g.toDoubleArray())
        val expected = samples.mapNotNull { s -> proto.onTick(s.mobileTime, s.acc.toDoubleArray(), s.gyro.toDoubleArray(), s.mag.toDoubleArray(), s.roll, s.pitch) }
        val e = UvdEngine(model, b, UserMode.VEHICLE)
        val (got, _) = run(e, samples)
        assertEquals(expected.map { it.mobileTime }, got.map { it.mobileTime })
        assertEquals(proto.speed.biasH.toList(), e.bias.h)
        assertEquals(proto.speed.biasG.toList(), e.bias.g)
    }

    /** [C-Common-66], [C-Common-67]: 정지 판정이면 VehicleStop 하나, 다음 UVD 전에는 다시 내지 않는다. index 는 마지막 UVD. */
    @Test
    fun vehicleStopOncePerUvd() {
        val (u, s) = run(UvdEngine(model, null, UserMode.VEHICLE), drive(120))
        assertTrue(s.isNotEmpty(), "정지 구간에서 VehicleStop 이 나와야 한다")
        val all = (u.map { it.mobileTime to "u${it.index}" } + s.map { it.mobileTime to "s${it.index}" }).sortedBy { it.first }.map { it.second }
        for (i in 1 until all.size) assertTrue(!(all[i].startsWith("s") && all[i - 1].startsWith("s")), "정지가 연달아 나옴: $all")
        s.forEach { st -> assertEquals(u.filter { it.mobileTime <= st.mobileTime }.maxOfOrNull { it.index } ?: 0, st.index) }
    }

    /** 보행자 모드(TODO)에서는 UVD 가 없고, 모드를 바꿔도 차량 index 는 이어진다 ([C-Common-27], [C-Common-28]). */
    @Test
    fun modeSwitch() {
        val samples = drive(120)
        val e = UvdEngine(model, null, UserMode.PEDESTRIAN)
        val (u0, s0) = run(e, samples.subList(0, 40 * 30))
        assertTrue(u0.isEmpty() && s0.isEmpty())
        e.setMode(UserMode.VEHICLE)
        val (u1, _) = run(e, samples.subList(40 * 30, 40 * 60))
        e.setMode(UserMode.PEDESTRIAN)
        val (u2, _) = run(e, samples.subList(40 * 60, 40 * 75))
        e.setMode(UserMode.VEHICLE)
        val (u3, _) = run(e, samples.subList(40 * 75, samples.size))
        assertTrue(u2.isEmpty())
        val idx = (u1 + u3).map { it.index }
        assertEquals((1..idx.size).toList(), idx)
    }

    /** 가속도가 모두 0 인 표본(센서 도착 전)은 틱으로 쓰지 않는다 (프로토타입 변환 도구와 같다). */
    @Test
    fun zeroAccSkipped() {
        val e = UvdEngine(model, null, UserMode.VEHICLE)
        assertNull(e.onTick(SensorSample(0, listOf(0.0, 0.0, 0.0), listOf(0.0, 0.0, 0.0), listOf(0.0, 0.0, 0.0), 0.0, 0.0, 0.0)))
    }

    @Test
    fun magBiasStoreRoundTrip(@org.junit.jupiter.api.io.TempDir dir: File) {
        val f = File(File(dir, "tjlabs-common"), "uvd-mag-bias.json")
        assertNull(MagBiasStore.loadFrom(f))
        val b = MagBias(List(9) { 0.1 * it + 1e-17 }, listOf(Math.PI, -0.0, 1e300))
        MagBiasStore.saveTo(f, b)
        assertEquals(b, MagBiasStore.loadFrom(f))
        f.writeText("{broken")
        assertNull(MagBiasStore.loadFrom(f))
    }
}
