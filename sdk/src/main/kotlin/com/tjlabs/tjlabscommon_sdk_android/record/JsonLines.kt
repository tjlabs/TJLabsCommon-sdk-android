package com.tjlabs.tjlabscommon_sdk_android.record

import com.tjlabs.tjlabscommon_sdk_android.MagBias
import com.tjlabs.tjlabscommon_sdk_android.ReceivedForce
import com.tjlabs.tjlabscommon_sdk_android.RecordEvent
import com.tjlabs.tjlabscommon_sdk_android.SensorSample
import com.tjlabs.tjlabscommon_sdk_android.UserMode
import com.tjlabs.tjlabscommon_sdk_android.UserVelocity
import com.tjlabs.tjlabscommon_sdk_android.tap.LegacySensorLine
import com.tjlabs.tjlabscommon_sdk_android.util.Decimals
import com.tjlabs.tjlabscommon_sdk_android.util.MiniJson
import com.tjlabs.tjlabscommon_sdk_android.uvd.common.AttitudeSource

/**
 * 기록 파일 한 줄의 형식 (design.md "기록 파일").
 * 수 값은 core 자릿수(RFD 둘째, UVD 셋째)로 반올림한 뒤 최단 왕복 표기(`Double.toString`)로 쓴다. 센서는 반올림하지 않는다.
 */
internal object JsonLines {
    fun rfd(r: ReceivedForce): String {
        val sb = StringBuilder(128).append("{\"mobile_time\":").append(r.mobileTime).append(",\"rssi\":{")
        var first = true
        for ((k, v) in r.rfs) {
            if (!first) sb.append(',')
            first = false
            sb.append(LegacySensorLine.str(k)).append(':').append(num(Decimals.roundHalfEven(v, 2)))
        }
        return sb.append("},\"pressure_hpa\":").append(num(Decimals.roundHalfEven(r.pressure, 2))).append('}').toString()
    }

    fun uvd(u: UserVelocity): String = "{\"mobile_time\":${u.mobileTime},\"index\":${u.index}," +
        "\"length\":${num(Decimals.roundHalfEven(u.length, 3))},\"heading\":${num(Decimals.roundHalfEven(u.heading, 3))}," +
        "\"looking\":${u.looking},\"mode\":\"${u.mode.json}\",\"speed_kmh\":${num(Decimals.roundHalfEven(u.velocity, 3))}}"

    fun sensor(s: SensorSample): String = "{\"type\":\"sample\",\"mobile_time\":${s.mobileTime}," +
        "\"acc\":${arr(s.acc)},\"gyro\":${arr(s.gyro)},\"mag\":${arr(s.mag)}," +
        "\"roll\":${num(s.roll)},\"pitch\":${num(s.pitch)},\"pressure\":${num(s.pressure)}}"

    fun event(e: RecordEvent): String =
        "{\"mobile_time\":${e.mobileTime},\"event_code\":${e.code},\"event_info\":${LegacySensorLine.str(e.info)}}"

    fun bias(b: MagBias): String = "{\"h\":${arr(b.h)},\"g\":${arr(b.g)}}"

    /** 머리 줄 (design.md "센서 파일의 머리 줄"). */
    fun sensorHeader(
        name: String,
        startTime: Long,
        manufacturer: String,
        model: String,
        sdkInt: Int,
        osType: String,
        osVersion: String,
        appId: String,
        appVersion: String,
        bias: MagBias?,
        modelVersion: String?,
    ): String {
        val s = LegacySensorLine::str
        val sb = StringBuilder(512)
            .append("{\"type\":\"header\",\"source\":\"common_uvd\"")
            .append(",\"tenant_user_name\":").append(s(name))
            .append(",\"service_start_time\":").append(startTime)
            .append(",\"sample_hz\":40")
            .append(",\"device_manufacturer\":").append(s(manufacturer))
            .append(",\"device_model\":").append(s(model))
            .append(",\"os_sdk_int\":").append(sdkInt)
            .append(",\"os_type\":").append(s(osType))
            .append(",\"os_version\":").append(s(osVersion))
            .append(",\"app_id\":").append(s(appId))
            .append(",\"app_version\":").append(s(appVersion))
            .append(",\"fields\":[\"mobile_time\",\"acc\",\"gyro\",\"mag\",\"roll\",\"pitch\",\"pressure\"]")
            .append(",\"units\":{\"acc\":\"m/s^2\",\"gyro\":\"rad/s\",\"mag\":\"uT\",\"roll\":\"rad\",\"pitch\":\"rad\",\"pressure\":\"hPa\"}")
        if (bias != null) sb.append(",\"uvd_bias\":").append(bias(bias))
        if (modelVersion != null) sb.append(",\"uvd_model\":").append(s(modelVersion))
        return sb.append('}').toString()
    }

    private fun num(x: Double): String = if (x.isNaN() || x.isInfinite()) "null" else x.toString()
    private fun arr(v: List<Double>): String = v.joinToString(",", "[", "]") { num(it) }

    // ---- 읽기 ----

    @Suppress("UNCHECKED_CAST")
    private fun obj(line: String): Map<String, Any?> = MiniJson.parse(line) as Map<String, Any?>

    private fun d(o: Any?): Double = (o as Number?)?.toDouble() ?: Double.NaN
    private fun l(o: Any?): Long = (o as Number).toLong()
    private fun dl(o: Any?): List<Double>? = (o as List<*>?)?.map { d(it) }

    fun parseRfd(line: String): ReceivedForce {
        val m = obj(line)
        val rs = (m["rssi"] ?: m["rfs"]) as Map<*, *>? ?: emptyMap<String, Any?>()
        return ReceivedForce(
            mobileTime = l(m["mobile_time"]),
            rfs = rs.entries.associate { (k, v) -> k as String to d(v) },
            pressure = d(m["pressure_hpa"] ?: m["pressure"] ?: 0.0).let { if (it.isNaN()) 0.0 else it },
        )
    }

    fun parseUvd(line: String): UserVelocity {
        val m = obj(line)
        return UserVelocity(
            mobileTime = l(m["mobile_time"]),
            index = l(m["index"]).toInt(),
            length = d(m["length"]),
            heading = d(m["heading"]),
            looking = m["looking"] as Boolean? ?: true,
            mode = UserMode.fromJson(m["mode"] as String),
            velocity = d(m["speed_kmh"] ?: m["velocity"] ?: 0.0),
        )
    }

    fun parseEvent(line: String): RecordEvent {
        val m = obj(line)
        return RecordEvent(l(m["mobile_time"]), l(m["event_code"]).toInt(), m["event_info"]?.toString() ?: "")
    }

    /** 센서 줄. 머리 줄이면 null 과 [onHeader]. 2.0 형식(`mag_raw`, `game_vector`)도 읽는다 — 자세는 game vector 로 구한다. */
    fun parseSensor(line: String, onHeader: (Map<String, Any?>) -> Unit): SensorSample? {
        val m = obj(line)
        val type = m["type"] as String?
        if (type == "header") { onHeader(m); return null }
        if (type != null && type != "sample") return null
        val acc = dl(m["acc"]) ?: error("acc")
        val gyro = dl(m["gyro"]) ?: error("gyro")
        val mag = dl(m["mag"]) ?: dl(m["mag_raw"]) ?: error("mag")
        var roll = d(m["roll"])
        var pitch = d(m["pitch"])
        if (!m.containsKey("roll")) {
            val gv = dl(m["game_vector"])
            val att = if (gv == null) doubleArrayOf(Double.NaN, Double.NaN) else AttitudeSource.fromGameRotationVector(gv.toDoubleArray())
            roll = att[0]; pitch = att[1]
        }
        val p = d(m["pressure"] ?: m["pressure_hpa"] ?: 0.0)
        return SensorSample(l(m["mobile_time"]), acc, gyro, mag, roll, pitch, if (p.isNaN()) 0.0 else p)
    }

    fun parseBias(o: Any?): MagBias? {
        val m = o as Map<*, *>? ?: return null
        val h = dl(m["h"]) ?: return null
        val g = dl(m["g"]) ?: return null
        return runCatching { MagBias(h, g) }.getOrNull()
    }

    fun parseBiasJson(text: String): MagBias? = runCatching { parseBias(MiniJson.parse(text)) }.getOrNull()
}
