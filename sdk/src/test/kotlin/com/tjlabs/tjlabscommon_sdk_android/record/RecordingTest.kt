package com.tjlabs.tjlabscommon_sdk_android.record

import com.tjlabs.tjlabscommon_sdk_android.MagBias
import com.tjlabs.tjlabscommon_sdk_android.ReceivedForce
import com.tjlabs.tjlabscommon_sdk_android.RecordEvent
import com.tjlabs.tjlabscommon_sdk_android.RecordKind
import com.tjlabs.tjlabscommon_sdk_android.RecordError
import com.tjlabs.tjlabscommon_sdk_android.RecordingSession
import com.tjlabs.tjlabscommon_sdk_android.ReplayError
import com.tjlabs.tjlabscommon_sdk_android.SensorSample
import com.tjlabs.tjlabscommon_sdk_android.UserMode
import com.tjlabs.tjlabscommon_sdk_android.UserVelocity
import com.tjlabs.tjlabscommon_sdk_android.util.MiniJson
import com.tjlabs.tjlabscommon_sdk_android.uvd.common.AttitudeSource
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class RecordingTest {
    private val env = HeaderEnv("samsung", "SM-S938N", 35, "Android", "35", "com.example", "1.0")

    @Test
    fun rfdLineIsCoreFormat() {
        val line = JsonLines.rfd(ReceivedForce(1762300000500, linkedMapOf("TJ-00CB-00000276-0000" to -69.03, "TJ-00CB-000000D4-0000" to -81.64), 1013.25))
        assertEquals("{\"mobile_time\":1762300000500,\"rssi\":{\"TJ-00CB-00000276-0000\":-69.03,\"TJ-00CB-000000D4-0000\":-81.64},\"pressure_hpa\":1013.25}", line)
        assertEquals(ReceivedForce(1762300000500, mapOf("TJ-00CB-00000276-0000" to -69.03, "TJ-00CB-000000D4-0000" to -81.64), 1013.25), JsonLines.parseRfd(line))
    }

    @Test
    fun uvdLineIsCoreFormat() {
        val u = UserVelocity(1762300000525, 12, 0.62, -37.5, true, UserMode.PEDESTRIAN, 4.46)
        val line = JsonLines.uvd(u)
        assertEquals("{\"mobile_time\":1762300000525,\"index\":12,\"length\":0.62,\"heading\":-37.5,\"looking\":true,\"mode\":\"PDR\",\"speed_kmh\":4.46}", line)
        assertEquals(u, JsonLines.parseUvd(line))
        assertEquals(UserMode.VEHICLE, JsonLines.parseUvd(line.replace("PDR", "DR")).mode)
    }

    /** [C-Common-77] 센서 값은 최단 왕복 표기라 다시 읽으면 같은 double. NaN 자세는 null. */
    @Test
    fun sensorRoundTrip() {
        val s = SensorSample(5, listOf(0.1 + 0.2, -9.80665, 1e-20), listOf(0.0, -0.0, 1.0 / 3), listOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0), Double.NaN, 0.123456789012345, 1013.25)
        val back = JsonLines.parseSensor(JsonLines.sensor(s)) {}!!
        assertEquals(s.acc, back.acc); assertEquals(s.gyro, back.gyro); assertEquals(s.mag, back.mag)
        assertTrue(back.roll.isNaN()); assertEquals(s.pitch, back.pitch); assertEquals(s.pressure, back.pressure)
    }

    /** 2.0 센서 줄(mag_raw, game_vector)도 읽는다. 자세는 game vector 로 구한다 (프로토타입 변환 도구와 같다). */
    @Test
    fun legacySensorLine() {
        val line = "{\"type\":\"sample\",\"mobile_time\":7,\"acc\":[0.1,0.2,9.8],\"gyro\":[0,0,0.01],\"mag_raw\":[1,2,3,4,5,6],\"game_vector\":[0.01,0.02,0.03,0.99],\"rot_vector\":[0,0,0,1,0],\"pressure\":1000.5}"
        val s = JsonLines.parseSensor(line) {}!!
        val att = AttitudeSource.fromGameRotationVector(doubleArrayOf(0.01, 0.02, 0.03, 0.99))
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0), s.mag)
        assertEquals(att[0], s.roll); assertEquals(att[1], s.pitch); assertEquals(1000.5, s.pressure)
    }

    @Test
    fun recordAndLoad(@TempDir dir: File) = runBlocking {
        val rec = FileMeasurementRecorder.create(dir, "user 1", 1000L, env)
        val bias = MagBias(List(9) { it * 0.5 }, listOf(1.0, 2.0, 3.0))
        rec.setSensorHeader(bias, "inv11-d4-trf-2026-12-17")
        rec.recordRfd(ReceivedForce(2000, mapOf("TJ-00CB" to -70.5), 0.0))
        rec.recordRfd(ReceivedForce(1500, emptyMap(), 1000.12))
        rec.recordUvd(UserVelocity(1600, 1, 1.002, 3.5, true, UserMode.VEHICLE, 12.345))
        rec.recordSensor(SensorSample(1550, listOf(0.1, 0.2, 9.8), listOf(0.0, 0.0, 0.0), listOf(1.0, 2.0, 3.0, 0.0, 0.0, 0.0), 0.1, 0.2, 0.0))
        rec.recordEvent(RecordEvent(1700, 301, "stop \"x\""))
        rec.close()
        rec.recordEvent(RecordEvent(1800, 0, "after close")) // [C-Common-42]

        val names = dir.list()!!.sorted()
        assertEquals(listOf("user_1_1000_event.jsonl", "user_1_1000_rfd.jsonl", "user_1_1000_sensor.jsonl", "user_1_1000_uvd.jsonl"), names)
        val header = MiniJson.parse(File(dir, "user_1_1000_sensor.jsonl").readLines().first()) as Map<*, *>
        assertEquals("header", header["type"]); assertEquals("inv11-d4-trf-2026-12-17", header["uvd_model"])
        assertEquals("Android", header["os_type"]); assertEquals(40.0, header["sample_hz"])

        val rp = FileMeasurementReplayer(dir)
        val s = RecordingSession("user_1", 1000L)
        assertEquals(listOf(s), rp.sessions())
        val r = rp.load(s)
        assertEquals(listOf(1500L, 2000L), r.rfds.map { it.mobileTime }) // [C-Common-45] 오름차순
        assertEquals(1, r.uvds.size); assertEquals(12.345, r.uvds[0].velocity)
        assertEquals(1, r.sensors.size); assertEquals(bias, r.sensorBias)
        assertEquals(listOf(RecordEvent(1700, 301, "stop \"x\"")), r.events)
        rp.delete(s)
        assertTrue(rp.sessions().isEmpty())
        assertThrows(ReplayError.NotFound::class.java) { rp.loadNow(s) }
    }

    /** [C-Common-40] 쓰지 않은 종류의 파일은 없다. [C-Common-46] 없는 종류는 빈 목록, 머리 줄이 없으면 bias null. */
    @Test
    fun onlyWrittenKinds(@TempDir dir: File) = runBlocking {
        val rec = FileMeasurementRecorder.create(dir, "", 5L, env)
        rec.recordUvd(UserVelocity(1, 1, 1.0, 0.0, true, UserMode.VEHICLE, 3.6))
        rec.close()
        assertEquals(listOf("unknown_5_uvd.jsonl"), dir.list()!!.toList())
        val r = FileMeasurementReplayer(dir).load(RecordingSession("unknown", 5))
        assertTrue(r.rfds.isEmpty() && r.sensors.isEmpty() && r.events.isEmpty())
        assertNull(r.sensorBias)
    }

    /** [C-Common-60] 읽을 수 없는 줄은 파일 이름과 1부터 센 줄 번호. */
    /** [C-Common-91] files(): 쓴 종류만, 종류 순서로, close 뒤에도 같다. */
    @Test
    fun filesListsWrittenKindsInOrder(@TempDir dir: File) = runBlocking {
        val rec = FileMeasurementRecorder.create(dir, "user 1", 42L, env)
        assertTrue(rec.files().isEmpty())
        rec.recordEvent(RecordEvent(43, 1, ""))
        rec.recordRfd(ReceivedForce(44, mapOf("TJ-1" to -70.0), 1000.0))
        rec.close()
        val f = rec.files()
        assertEquals(listOf(RecordKind.RFD, RecordKind.EVENT), f.map { it.kind })
        assertEquals(listOf("user_1_42_rfd.jsonl", "user_1_42_event.jsonl"), f.map { it.fileName })
        assertTrue(f.all { File(it.path).isFile && File(it.path).parentFile == dir.absoluteFile })
    }

    @Test
    fun invalidFormat(@TempDir dir: File) {
        File(dir, "a_9_rfd.jsonl").writeText(JsonLines.rfd(ReceivedForce(1, emptyMap(), 0.0)) + "\n{oops\n")
        val e = assertThrows(ReplayError.InvalidFormat::class.java) { FileMeasurementReplayer(dir).loadNow(RecordingSession("a", 9)) }
        assertEquals("a_9_rfd.jsonl", e.file); assertEquals(2, e.line)
    }

    @Test
    fun storageUnavailable(@TempDir dir: File) {
        val file = File(dir, "plain").apply { writeText("x") }
        assertThrows(RecordError.StorageUnavailable::class.java) { FileMeasurementRecorder.create(File(file, "sub"), "n", 1, env) }
        assertFalse(File(file, "sub").exists())
    }
}
