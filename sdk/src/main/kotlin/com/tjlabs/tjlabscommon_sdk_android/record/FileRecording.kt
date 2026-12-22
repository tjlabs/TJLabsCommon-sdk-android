package com.tjlabs.tjlabscommon_sdk_android.record

import com.tjlabs.tjlabscommon_sdk_android.CommonLog
import com.tjlabs.tjlabscommon_sdk_android.MagBias
import com.tjlabs.tjlabscommon_sdk_android.MeasurementRecorder
import com.tjlabs.tjlabscommon_sdk_android.MeasurementReplayer
import com.tjlabs.tjlabscommon_sdk_android.ReceivedForce
import com.tjlabs.tjlabscommon_sdk_android.RecordError
import com.tjlabs.tjlabscommon_sdk_android.RecordEvent
import com.tjlabs.tjlabscommon_sdk_android.RecordKind
import com.tjlabs.tjlabscommon_sdk_android.RecordedFile
import com.tjlabs.tjlabscommon_sdk_android.Recording
import com.tjlabs.tjlabscommon_sdk_android.RecordingSession
import com.tjlabs.tjlabscommon_sdk_android.ReplayError
import com.tjlabs.tjlabscommon_sdk_android.SensorSample
import com.tjlabs.tjlabscommon_sdk_android.UserVelocity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.File

private const val TAG = "Recorder"

internal fun recordingBaseName(name: String): String = name.trim().ifEmpty { "unknown" }.replace("\\s+".toRegex(), "_")

internal fun recordingFile(dir: File, s: RecordingSession, kind: RecordKind) =
    File(dir, "${recordingBaseName(s.name)}_${s.startTime}_${kind.suffix}.jsonl")

/** 센서 머리 줄에 들어갈 단말 · 앱 값. Android 값은 [com.tjlabs.tjlabscommon_sdk_android.Common] 이 채운다. */
internal class HeaderEnv(
    val manufacturer: String,
    val model: String,
    val sdkInt: Int,
    val osType: String,
    val osVersion: String,
    val appId: String,
    val appVersion: String,
)

/**
 * 기록기 (design.md "기록"). 종류마다 파일을 처음 쓸 때 연다 ([C-Common-40]). 줄은 버퍼에 쌓고 [close] 에서 모두 쓴다.
 * 쓰기 실패는 알리지 않고 그 줄을 버린다.
 */
internal class FileMeasurementRecorder(
    private val dir: File,
    override val session: RecordingSession,
    private val env: HeaderEnv,
) : MeasurementRecorder {
    private val writers = HashMap<RecordKind, BufferedWriter?>()
    /** [closeNow] 뒤에도 [files] 가 연 종류를 알도록 남긴다. */
    private val opened = HashSet<RecordKind>()
    private var closed = false
    private var sensorBias: MagBias? = null
    private var sensorModel: String? = null
    private var sensorLines = 0

    /** UVD 생성기가 실시간 `start` 때 부른다 ([C-Common-86]). 머리 줄은 첫 센서 줄 앞에 한 번만 쓴다. */
    @Synchronized
    fun setSensorHeader(bias: MagBias?, modelVersion: String?) {
        if (writers.containsKey(RecordKind.SENSOR)) return
        sensorBias = bias
        sensorModel = modelVersion
    }

    override fun recordRfd(rfd: ReceivedForce) = write(RecordKind.RFD, JsonLines.rfd(rfd))
    override fun recordUvd(uvd: UserVelocity) = write(RecordKind.UVD, JsonLines.uvd(uvd))
    override fun recordSensor(sample: SensorSample) = write(RecordKind.SENSOR, JsonLines.sensor(sample))
    override fun recordEvent(event: RecordEvent) = write(RecordKind.EVENT, JsonLines.event(event))

    @Synchronized
    private fun write(kind: RecordKind, line: String) {
        if (closed) return
        val w = writers.getOrPut(kind) { open(kind) } ?: return
        runCatching {
            w.append(line).append('\n')
            if (kind == RecordKind.SENSOR && ++sensorLines % 40 == 0) w.flush()
        }.onFailure { CommonLog.w(TAG, "write ${kind.suffix}", it) }
    }

    private fun open(kind: RecordKind): BufferedWriter? = runCatching {
        val w = recordingFile(dir, session, kind).bufferedWriter(Charsets.UTF_8)
        if (kind == RecordKind.SENSOR) {
            w.append(
                JsonLines.sensorHeader(
                    session.name, session.startTime, env.manufacturer, env.model, env.sdkInt,
                    env.osType, env.osVersion, env.appId, env.appVersion, sensorBias, sensorModel,
                ),
            ).append('\n')
        }
        w
    }.onFailure { CommonLog.e(TAG, "open ${kind.suffix}", it) }.getOrNull()

    /** 한 번이라도 연 종류의 파일 ([C-Common-91], [C-Common-40]). 순서는 [RecordKind] 선언 순서. */
    @Synchronized
    override fun files(): List<RecordedFile> = RecordKind.entries
        .filter { writers.containsKey(it) || it in opened }
        .map { it to recordingFile(dir, session, it) }
        .filter { (_, f) -> f.exists() }
        .map { (k, f) -> RecordedFile(k, f.name, f.absolutePath) }

    override suspend fun close() {
        withContext(Dispatchers.IO) { closeNow() }
    }

    @Synchronized
    fun closeNow() {
        if (closed) return
        closed = true
        for (w in writers.values) runCatching { w?.flush(); w?.close() }
        opened.addAll(writers.keys)
        writers.clear()
    }

    companion object {
        fun create(dir: File, name: String, now: Long, env: HeaderEnv): FileMeasurementRecorder {
            if (!(dir.isDirectory || dir.mkdirs()) || !dir.canWrite()) throw RecordError.StorageUnavailable
            return FileMeasurementRecorder(dir, RecordingSession(name, now), env)
        }
    }
}

/** 재생기 (design.md "재생"). [dir] 안의 `<name>_<startTime>_<kind>.jsonl` 을 본다. */
internal class FileMeasurementReplayer(private val dir: File) : MeasurementReplayer {
    private val pattern = Regex("^(.*)_(\\d+)_(rfd|uvd|sensor|event)\\.jsonl$")

    override fun sessions(): List<RecordingSession> {
        val files = dir.listFiles() ?: return emptyList()
        return files.mapNotNull { f -> pattern.matchEntire(f.name)?.let { RecordingSession(it.groupValues[1], it.groupValues[2].toLong()) } }
            .distinct()
            .sortedByDescending { it.startTime }
    }

    override suspend fun load(session: RecordingSession): Recording = withContext(Dispatchers.IO) { loadNow(session) }

    fun loadNow(session: RecordingSession): Recording {
        val files = RecordKind.entries.associateWith { recordingFile(dir, session, it) }
        if (files.values.none { it.exists() }) throw ReplayError.NotFound
        fun <T> read(kind: RecordKind, parse: (String) -> T?): List<T> {
            val f = files.getValue(kind)
            if (!f.exists()) return emptyList()
            val out = ArrayList<T>()
            var n = 0
            f.forEachLine(Charsets.UTF_8) { line ->
                n++
                if (line.isBlank()) return@forEachLine
                val v = try { parse(line) } catch (e: Exception) { throw ReplayError.InvalidFormat(f.name, n) }
                if (v != null) out.add(v)
            }
            return out
        }
        var bias: MagBias? = null
        val rfds = read(RecordKind.RFD, JsonLines::parseRfd).sortedBy { it.mobileTime }
        val uvds = read(RecordKind.UVD, JsonLines::parseUvd).sortedBy { it.mobileTime }
        val sensors = read(RecordKind.SENSOR) { JsonLines.parseSensor(it) { h -> bias = JsonLines.parseBias(h["uvd_bias"]) } }
            .sortedBy { it.mobileTime }
        val events = read(RecordKind.EVENT, JsonLines::parseEvent).sortedBy { it.mobileTime }
        return Recording(session, rfds, uvds, sensors, bias, events)
    }

    override fun delete(session: RecordingSession) {
        RecordKind.entries.forEach { recordingFile(dir, session, it).delete() }
    }
}
