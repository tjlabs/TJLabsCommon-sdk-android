package com.tjlabs.tjlabscommon_sdk_android.tap

import com.tjlabs.tjlabscommon_sdk_android.util.MiniJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LegacySensorLineTest {
    /** 2.0 1.0.33 SensorLogWriter.append 와 같은 문자열. */
    @Test
    fun sampleLine() {
        val r = LegacySensorLine.Raw(
            acc = floatArrayOf(0.123456f, -9.8f, 0f),
            gyro = floatArrayOf(0.001f, 2f, -0.000004f),
            magRaw = floatArrayOf(12.3456f, -5f, 40.0004f, 1f, 2f, 3f),
            gameVector = floatArrayOf(0.1f, 0.2f, 0.3f, 0.9f),
            rotVector = floatArrayOf(0f, 0f, 0f, 1f, -1f),
            pressure = 1013.2549f,
        )
        assertEquals(
            "{\"type\":\"sample\",\"mobile_time\":42,\"acc\":[0.12346,-9.8,0],\"gyro\":[0.001,2,-0]," +
                "\"mag_raw\":[12.346,-5,40,1,2,3],\"game_vector\":[0.1,0.2,0.3,0.9],\"rot_vector\":[0,0,0,1,-1],\"pressure\":1013.255}",
            LegacySensorLine.sample(42, r),
        )
    }

    @Test
    fun headerWithExtras() {
        val h = LegacySensorLine.HeaderInfo("", 1000, "samsung", "SM-S938N", 35, "Android", "35", "com.tjlabs.vm", "3.0.0")
        val line = LegacySensorLine.header(h, mapOf("tenant_user_name" to "u1", "sector_id" to 20, "simulated" to false, "type" to "x", "sector_display" to "송도"))
        val m = MiniJson.parse(line) as Map<*, *>
        assertEquals("header", m["type"]); assertEquals("common_uvd", m["source"]); assertEquals("u1", m["tenant_user_name"])
        assertEquals(20.0, m["sector_id"]); assertEquals(false, m["simulated"]); assertEquals("송도", m["sector_display"])
        assertEquals(40.0, m["sample_hz"]); assertEquals(35.0, m["os_sdk_int"]); assertEquals("SM-S938N", m["device_model"])
        assertEquals(listOf("mobile_time", "acc", "gyro", "mag_raw", "game_vector", "rot_vector", "pressure"), m["fields"])
    }
}
