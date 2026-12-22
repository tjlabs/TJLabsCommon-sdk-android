package com.tjlabs.tjlabscommon_sdk_android.tap

import java.util.Locale

/**
 * 2.0 Common 1.0.33 `SensorLogWriter` 의 `_sensor.jsonl` 한 줄 형식 (TJLabsCommon-sdk-android 22d1e57
 * simulation/SensorLogWriter.kt). 값 · 자릿수 · 키 순서를 그대로 쓴다. 분석 파이프라인(SensorToUvd30Tool 등)이 이 형식을 읽는다.
 *
 * 머리 줄은 2.0 키에 [MeasurementTap.sensorHeaderExtras] 를 더한다 (sector · simulated 등, location-hub ObdController 와 같은 이름 권장).
 */
internal object LegacySensorLine {
    const val SAMPLE_HZ = 40

    class Raw(
        val acc: FloatArray = FloatArray(3),
        val gyro: FloatArray = FloatArray(3),
        val magRaw: FloatArray = FloatArray(6),
        val gameVector: FloatArray = FloatArray(4),
        val rotVector: FloatArray = FloatArray(5),
        var pressure: Float = 0f,
    )

    fun sample(mobileTime: Long, s: Raw): String = StringBuilder(256)
        .append("{\"type\":\"sample\",\"mobile_time\":").append(mobileTime)
        .append(",\"acc\":").arr(s.acc, 5)
        .append(",\"gyro\":").arr(s.gyro, 5)
        .append(",\"mag_raw\":").arr(s.magRaw, 3)
        .append(",\"game_vector\":").arr(s.gameVector, 6)
        .append(",\"rot_vector\":").arr(s.rotVector, 6)
        .append(",\"pressure\":").append(num(s.pressure, 3))
        .append("}")
        .toString()

    class HeaderInfo(
        val userName: String,
        val serviceStartTime: Long,
        val manufacturer: String,
        val model: String,
        val sdkInt: Int,
        val osType: String,
        val osVersion: String,
        val appId: String,
        val appVersion: String,
    )

    /** 머리 줄. [extras] 는 같은 키의 기본값을 덮어쓴다 (`type`, `source`, `sample_hz`, `fields`, `units` 는 못 바꾼다). */
    fun header(h: HeaderInfo, extras: Map<String, Any?>): String {
        val m = LinkedHashMap<String, String>()
        m["type"] = str("header")
        m["source"] = str("common_uvd")
        m["tenant_user_name"] = str(h.userName)
        m["service_start_time"] = h.serviceStartTime.toString()
        m["sample_hz"] = SAMPLE_HZ.toString()
        m["device_manufacturer"] = str(h.manufacturer)
        m["device_model"] = str(h.model)
        m["os_sdk_int"] = h.sdkInt.toString()
        m["app_id"] = str(h.appId)
        m["app_version"] = str(h.appVersion)
        m["fields"] = "[\"mobile_time\",\"acc\",\"gyro\",\"mag_raw\",\"game_vector\",\"rot_vector\",\"pressure\"]"
        m["units"] = "{\"acc\":\"m/s^2\",\"gyro\":\"rad/s\",\"mag_raw\":\"uT (x,y,z,bias_x,bias_y,bias_z)\",\"pressure\":\"hPa\"}"
        m["os_type"] = str(h.osType)
        m["os_version"] = str(h.osVersion)
        for ((k, v) in extras) if (k !in RESERVED) m[k] = value(v)
        return m.entries.joinToString(",", "{", "}") { (k, v) -> str(k) + ":" + v }
    }

    private val RESERVED = setOf("type", "source", "sample_hz", "fields", "units")

    private fun value(v: Any?): String = when (v) {
        null -> "null"
        is Boolean -> v.toString()
        is Int, is Long, is Short, is Byte -> v.toString()
        is Number -> v.toDouble().let { if (it.isFinite()) it.toString() else "null" }
        else -> str(v.toString())
    }

    fun str(v: String): String {
        val sb = StringBuilder(v.length + 2).append('"')
        for (c in v) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append(String.format(Locale.US, "\\u%04x", c.code))
            else -> sb.append(c)
        }
        return sb.append('"').toString()
    }

    /** 2.0 과 같은 표기: 정수면 정수, 아니면 `%.Nf` 뒤의 0 제거. NaN · 무한대는 0. */
    fun num(v: Float, decimals: Int): String {
        if (v.isNaN() || v.isInfinite()) return "0"
        if (v % 1f == 0f) return v.toInt().toString()
        return String.format(Locale.US, "%.${decimals}f", v).trimEnd('0').trimEnd('.')
    }

    private fun StringBuilder.arr(values: FloatArray, decimals: Int): StringBuilder {
        append('[')
        values.forEachIndexed { i, v -> if (i > 0) append(','); append(num(v, decimals)) }
        return append(']')
    }
}
