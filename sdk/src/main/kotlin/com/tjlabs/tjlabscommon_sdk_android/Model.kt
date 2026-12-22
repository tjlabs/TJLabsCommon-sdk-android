package com.tjlabs.tjlabscommon_sdk_android

/*
 * Common 3.0 데이터 모델 (jupiter-sdk-3.0 docs/Common/design.md "데이터 모델", "에러").
 * 필드의 뜻과 단위는 core3 docs/input-output/input 의 RFD · UVD · 센서 형식을 따른다.
 */

/** `RfdGenerator.start` 의 입력. 기본값은 design.md 표와 같다. */
@CommonInternalApi
data class RfdConfig(
    val scanMode: ScanMode = ScanMode.WARD_ALL,
    val wardServiceUuid: String = DEFAULT_WARD_SERVICE_UUID,
    val wardNamePattern: String = DEFAULT_WARD_NAME_PATTERN,
    val seiNamePrefix: String = DEFAULT_SEI_NAME_PREFIX,
    val minRssi: Int = -100,
    val maxRssi: Int = -40,
    val pressureSource: PressureSource? = null,
    val recorder: MeasurementRecorder? = null,
) {
    companion object {
        const val DEFAULT_WARD_SERVICE_UUID = "0000feaa-0000-1000-8000-00805f9b34fb"
        const val DEFAULT_WARD_NAME_PATTERN = "TJ-[0-9A-Fa-f]{2}CB"
        const val DEFAULT_SEI_NAME_PREFIX = "NI-011-0000"
    }
}

@CommonInternalApi
enum class ScanMode { WARD_ALL, ONLY_WARD, ONLY_IBEACON, ONLY_SEI, WARD_SEI, NO_FILTER }

@CommonInternalApi
sealed interface RfdState {
    data object Idle : RfdState
    data object Running : RfdState
    data class Interrupted(val error: RfdError) : RfdState
    data object Replaying : RfdState
}

@CommonInternalApi
enum class PermissionReason {
    MISSING_SCAN_PERMISSION,
    MISSING_LOCATION_PERMISSION,
    NEVER_FOR_LOCATION,
    LOCATION_SERVICE_OFF,
    RESTRICTED,
}

/**
 * RFD 하나. core `rfd/03-format.md` 의 `mobile_time`, `rssi`, `pressure_hpa` 와 1:1.
 * `rfs` 값은 ward 별 평균 RSSI(dBm, 소수 둘째 자리 내림), `pressure` 는 hPa(없으면 0).
 */
@CommonInternalApi
data class ReceivedForce(
    val mobileTime: Long,
    val rfs: Map<String, Double>,
    val pressure: Double,
)

/** 최신 기압(hPa)을 주는 곳. 기다리지 않는다. 얻을 수 없으면 0. */
@CommonInternalApi
fun interface PressureSource {
    fun pressure(): Double
}

/** `UvdGenerator.start` 의 입력. */
@CommonInternalApi
data class UvdConfig(
    val mode: UserMode = UserMode.PEDESTRIAN,
    val stepLength: StepLength = StepLength(),
    val recorder: MeasurementRecorder? = null,
)

/** JSON 값은 [json] (`PDR`, `DR`). */
@CommonInternalApi
enum class UserMode(val json: String) {
    PEDESTRIAN("PDR"),
    VEHICLE("DR");

    companion object {
        fun fromJson(s: String): UserMode = entries.firstOrNull { it.json == s || it.name == s }
            ?: throw IllegalArgumentException("알 수 없는 mode: $s")
    }
}

@CommonInternalApi
data class StepLength(
    val defaultLength: Double = 0.6,
    val minLength: Double = 0.5,
    val maxLength: Double = 0.7,
)

/** 차량 속도 모델의 자기장 바이어스 누적값. `h` 는 3×3 행 순서 9개, `g` 는 3개. */
@CommonInternalApi
data class MagBias(
    val h: List<Double>,
    val g: List<Double>,
) {
    init {
        require(h.size == 9) { "MagBias.h 는 9개여야 한다: ${h.size}" }
        require(g.size == 3) { "MagBias.g 는 3개여야 한다: ${g.size}" }
    }

    companion object {
        val ZERO = MagBias(List(9) { 0.0 }, List(3) { 0.0 })
    }
}

@CommonInternalApi
enum class UvdState { IDLE, RUNNING, REPLAYING }

/**
 * UVD 하나. core `uvd/common/02-format.md` 와 1:1 (`velocity` 는 파일의 `speed_kmh`, km/h).
 * `length`, `heading`, `velocity` 는 소수 셋째 자리로 반올림한 값이다 (core 의 유효 자릿수).
 */
@CommonInternalApi
data class UserVelocity(
    val mobileTime: Long,
    val index: Int,
    val length: Double,
    val heading: Double,
    val looking: Boolean,
    val mode: UserMode,
    val velocity: Double,
)

/** 차량이 멈춘 순간. `index` 는 마지막으로 낸 차량 UVD 의 index (아직 없으면 0). */
@CommonInternalApi
data class VehicleStop(
    val mobileTime: Long,
    val index: Int,
)

@CommonInternalApi
enum class SensorKind { ACCELEROMETER, GYROSCOPE, MAGNETOMETER, ATTITUDE, PRESSURE }

/**
 * 틱 하나의 센서 값.
 * - `acc` m/s² (중력 포함), `gyro` rad/s, `mag` µT — Android 는 `TYPE_MAGNETIC_FIELD_UNCALIBRATED` 6값 그대로.
 * - `roll`, `pitch` rad — 자세 출처(game rotation vector). 아직 값이 없으면 NaN.
 * - `pressure` hPa, 없으면 0.
 */
@CommonInternalApi
data class SensorSample(
    val mobileTime: Long,
    val acc: List<Double>,
    val gyro: List<Double>,
    val mag: List<Double>,
    val roll: Double,
    val pitch: Double,
    val pressure: Double,
)

@CommonInternalApi
data class RecordingSession(
    val name: String,
    val startTime: Long,
)

/** 기록 파일의 종류 ([C-Common-91]). [suffix] 는 파일 이름 끝의 종류 이름이다. */
@CommonInternalApi
enum class RecordKind(val suffix: String) { RFD("rfd"), UVD("uvd"), SENSOR("sensor"), EVENT("event") }

/** 기록 한 건에서 만든 파일 하나 ([C-Common-91]). [fileName] 은 `<name>_<startTime>_<종류>.jsonl`, [path] 는 단말의 절대 경로. */
@CommonInternalApi
data class RecordedFile(
    val kind: RecordKind,
    val fileName: String,
    val path: String,
)

@CommonInternalApi
data class Recording(
    val session: RecordingSession,
    val rfds: List<ReceivedForce>,
    val uvds: List<UserVelocity>,
    val sensors: List<SensorSample>,
    val sensorBias: MagBias?,
    val events: List<RecordEvent>,
)

@CommonInternalApi
data class RecordEvent(
    val mobileTime: Long,
    val code: Int,
    val info: String,
)

@CommonInternalApi
data class DeviceInfo(
    val model: String,
    val osType: String,
    val osVersion: String,
)

// ---- 에러 ----

@CommonInternalApi
sealed class RfdError(message: String) : Exception(message) {
    data class PermissionDenied(val reason: PermissionReason) : RfdError("permission denied: $reason")
    data object BluetoothOff : RfdError("bluetooth off")
    data object BluetoothUnsupported : RfdError("bluetooth unsupported")
    data class ScanFailed(val code: Int) : RfdError("scan failed: $code")
}

@CommonInternalApi
sealed class UvdError(message: String) : Exception(message) {
    data class SensorUnavailable(val missing: List<SensorKind>) : UvdError("sensor unavailable: $missing")
}

@CommonInternalApi
sealed class RecordError(message: String) : Exception(message) {
    data object StorageUnavailable : RecordError("storage unavailable")
}

@CommonInternalApi
sealed class ReplayError(message: String) : Exception(message) {
    data object NotFound : ReplayError("recording not found")
    data class InvalidFormat(val file: String, val line: Int) : ReplayError("invalid format: $file:$line")
}
