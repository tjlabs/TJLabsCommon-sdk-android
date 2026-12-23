package com.tjlabs.tjlabscommon_sdk_android

import com.tjlabs.tjlabscommon_sdk_android.tap.MeasurementTap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * RFD 생성기 (design.md "RfdGenerator"). [Common.makeRfdGenerator] 로 만든다.
 * `rfd` 는 SharedFlow(replay 0, 버퍼 무제한), `state` 는 StateFlow.
 */
@CommonInternalApi
interface RfdGenerator {
    /** 스캔할 수 있으면 반환, 아니면 [RfdError] 를 던진다. 상태는 바뀌지 않는다. */
    suspend fun checkAvailability()

    /** [C-Common-03]~[C-Common-08]. 실패하면 [RfdError]. `idle` 이 아니면 아무 일도 하지 않는다. */
    suspend fun start(config: RfdConfig)

    /**
     * 기록한 RFD 를 다시 낸다. 각 값은 재생을 시작한 순간에서 `mobileTime + 500 − originTime`(ms) 뒤 [C-Common-79],
     * 이미 지난 값은 바로, 순서대로 [C-Common-81]. [originTime] 은 보통 `RecordingSession.startTime`.
     */
    fun startReplay(rfds: List<ReceivedForce>, originTime: Long)

    fun stop()

    val rfd: Flow<ReceivedForce>
    val state: StateFlow<RfdState>

    /** Android 전용 (platform.md). 기본 false: 백그라운드에서 스캔을 멈춘다. */
    var isBackgroundScanEnabled: Boolean

    /** 사내 테스트 빌드용 탭. 기본 null(꺼짐). 설계 문서에 없는 추가 API. */
    var tap: MeasurementTap?
}

/**
 * UVD 생성기 (design.md "UvdGenerator"). [Common.makeUvdGenerator] 로 만든다.
 *
 * TODO(3.0): 보행자(PDR) 걸음 검출은 아직 없다. 보행자 모드에서는 heading 만 갱신하고 UVD 를 내지 않는다.
 */
@CommonInternalApi
interface UvdGenerator {
    /** 필수 센서(가속도, 자이로, 보정 전 자기장, game rotation vector)가 없으면 [UvdError.SensorUnavailable]. */
    fun checkAvailability()

    fun start(config: UvdConfig)

    /** UVD 와 정지를 재생을 시작한 순간에서 `mobileTime − originTime`(ms) 뒤에 낸다 [C-Common-80], 지난 값은 바로 [C-Common-81]. */
    fun startUvdReplay(uvds: List<UserVelocity>, stops: List<VehicleStop>, originTime: Long)

    /** 표본을 재생을 시작한 순간에서 `mobileTime − originTime`(ms) 뒤에 넣는다 [C-Common-88]~[C-Common-90]. [bias]: 기록 머리 줄의 `uvd_bias`. */
    fun startSensorReplay(samples: List<SensorSample>, config: UvdConfig, bias: MagBias?, originTime: Long)

    fun stop()

    fun setMode(mode: UserMode)

    val pressureSource: PressureSource

    val uvd: Flow<UserVelocity>
    val vehicleStop: Flow<VehicleStop>
    val state: StateFlow<UvdState>

    /** 사내 테스트 빌드용 탭. 기본 null(꺼짐). 실시간 `start` 전에 넣어야 센서 탭 머리 줄이 나간다. 설계 문서에 없는 추가 API. */
    var tap: MeasurementTap?
}

@CommonInternalApi
interface MeasurementRecorder {
    val session: RecordingSession
    fun recordRfd(rfd: ReceivedForce)
    fun recordUvd(uvd: UserVelocity)
    fun recordSensor(sample: SensorSample)
    fun recordEvent(event: RecordEvent)
    suspend fun close()

    /** 그 기록에서 만든 파일, 종류 순서(rfd, uvd, sensor, event). 쓰지 않은 종류는 없다. 업로드는 [close] 뒤에 부른다 ([C-Common-91]). */
    fun files(): List<RecordedFile>
}

@CommonInternalApi
interface MeasurementReplayer {
    fun sessions(): List<RecordingSession>
    suspend fun load(session: RecordingSession): Recording
    fun delete(session: RecordingSession)
}
