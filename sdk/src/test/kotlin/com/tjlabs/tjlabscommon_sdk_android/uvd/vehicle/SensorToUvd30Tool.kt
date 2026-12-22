package com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle

import com.tjlabs.tjlabscommon_sdk_android.uvd.common.AttitudeSource
import com.tjlabs.tjlabscommon_sdk_android.util.Decimals
import com.tjlabs.tjlabscommon_sdk_android.util.MiniJson
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File

/**
 * JVM 변환 도구: 센서 기록 jsonl → UVD 3.0 jsonl (차량 모드).
 *
 * 환경 변수 `UVD30_JOBS` 가 있을 때만 돈다.
 *   ./gradlew :sdk:testDebugUnitTest --tests '*SensorToUvd30Tool*'  (UVD30_JOBS=jobs.tsv UVD30_RESULT=result.jsonl)
 * jobs.tsv 한 줄: data_id \t os(android|ios) \t sensor 경로 \t UVD 출력 경로 \t 계산별 속도 출력 경로(없으면 -)
 * 결과: UVD30_RESULT 에 세션마다 JSON 한 줄.
 *
 * 입력 처리: header 줄은 tenant_user_name 만 읽는다 (없으면 data_id 셋째 칸).
 * acc 가 전부 0 인 표본(센서 미도착)은 틱으로 쓰지 않는다. 나머지 표본은 파일 순서대로 한 틱씩.
 */
class SensorToUvd30Tool {
    @Test
    @EnabledIfEnvironmentVariable(named = "UVD30_JOBS", matches = ".+")
    fun run() {
        val jobs = File(System.getenv("UVD30_JOBS")).readLines().filter { it.isNotBlank() }
        val resultFile = File(System.getenv("UVD30_RESULT") ?: "uvd30_result.jsonl")
        val model = VehicleSpeedModel.loadDefault()
        resultFile.bufferedWriter().use { res ->
            for (line in jobs) {
                val c = line.split('\t')
                val dataId = c[0]
                val r = try {
                    convert(model, dataId, c[1], File(c[2]), File(c[3]), c.getOrNull(4)?.takeIf { it != "-" }?.let { File(it) })
                } catch (e: Throwable) {
                    "{\"data_id\":${q(dataId)},\"error\":${q(e.toString())}}"
                }
                res.write(r); res.write("\n"); res.flush()
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun convert(model: VehicleSpeedModel, dataId: String, os: String, sensor: File, out: File, speedsOut: File?): String {
        if (!sensor.exists()) return "{\"data_id\":${q(dataId)},\"error\":\"sensor file missing\"}"
        var tenant = dataId.split(':').getOrNull(2) ?: ""
        val gen = VehicleUvdGenerator(model)
        val sp = speedsOut?.bufferedWriter()
        var nStop = 0L; var nComp = 0L
        gen.speed.listener = { cp ->
            nComp++; if (cp.stop) nStop++
            sp?.write("${cp.k}\t${cp.tk}\t${cp.tickTime}\t${cp.speedKmh}\t${cp.stopProb}\t${cp.features.joinToString(",")}\n")
        }
        var ticks = 0L; var skipped = 0L; var nUvd = 0; var total = 0.0
        var firstT = -1L; var lastT = -1L; var stopTicksMs = 0L; var prevT = -1L
        out.parentFile?.mkdirs()
        out.bufferedWriter().use { w ->
            sensor.forEachLine { l ->
                if (l.isBlank()) return@forEachLine
                val d = MiniJson.parse(l) as Map<String, Any?>
                val ty = d["type"] as String?
                if (ty == "header") { (d["tenant_user_name"] as String?)?.let { tenant = it }; return@forEachLine }
                if (ty != null && ty != "sample") return@forEachLine
                fun arr(k: String) = (d[k] as List<Any?>?)?.map { (it as Number).toDouble() }?.toDoubleArray()
                val acc = arr("acc")!!
                if (acc[0] == 0.0 && acc[1] == 0.0 && acc[2] == 0.0) { skipped++; return@forEachLine }
                val gyro = arr("gyro")!!
                val mag = arr("mag_raw")!!
                val t = (d["mobile_time"] as Number).toLong()
                val att = if (os == "android") {
                    val gv = arr("game_vector")
                    if (gv == null) doubleArrayOf(Double.NaN, Double.NaN) else AttitudeSource.fromGameRotationVector(gv)
                } else AttitudeSource.fromAcc(acc)
                if (prevT >= 0 && gen.speed.stopped) stopTicksMs += t - prevT
                val u = gen.onTick(t, acc, gyro, mag, att[0], att[1])
                prevT = t
                ticks++
                if (firstT < 0) firstT = t
                lastT = t
                if (u != null) {
                    nUvd++; total += u.length
                    w.write("{\"mobile_time\":${u.mobileTime},\"index\":${u.index},\"length\":${Decimals.format(u.length, 3)}," +
                        "\"heading\":${Decimals.format(u.heading, 3)},\"looking\":true,\"mode\":\"${u.mode}\"," +
                        "\"speed_kmh\":${Decimals.format(u.speedKmh, 3)},\"tenant_user_name\":${q(tenant)}}\n")
                }
            }
        }
        sp?.close()
        val dur = if (lastT > firstT) lastT - firstT else 0L
        return "{\"data_id\":${q(dataId)},\"os\":${q(os)},\"tenant_user_name\":${q(tenant)},\"ticks\":$ticks,\"skipped_zero_acc\":$skipped," +
            "\"duration_s\":${dur / 1000.0},\"computations\":$nComp,\"stop_computations\":$nStop," +
            "\"stop_ratio\":${if (nComp > 0) nStop.toDouble() / nComp else 0.0},\"stop_time_ratio\":${if (dur > 0) stopTicksMs.toDouble() / dur else 0.0}," +
            "\"uvd\":$nUvd,\"total_m\":$total,\"error\":null}"
    }

    private fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
