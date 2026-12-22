package com.tjlabs.tjlabscommon_sdk_android.uvd

import com.tjlabs.tjlabscommon_sdk_android.MagBias
import com.tjlabs.tjlabscommon_sdk_android.SensorSample
import com.tjlabs.tjlabscommon_sdk_android.UserMode
import com.tjlabs.tjlabscommon_sdk_android.UserVelocity
import com.tjlabs.tjlabscommon_sdk_android.VehicleStop
import com.tjlabs.tjlabscommon_sdk_android.uvd.common.AttitudeHeading
import com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle.VehicleSpeedEstimator
import com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle.VehicleSpeedModel
import com.tjlabs.tjlabscommon_sdk_android.util.Decimals

/**
 * 틱 하나 → UVD · 차량 정지. 실시간과 센서 재생이 같은 절차를 쓴다 ([C-Common-50]). 스레드 하나에서만 부른다.
 *
 * 차량 모드의 계산은 [com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle.VehicleUvdGenerator] (엔진 v17 검증용 UVD 3.0 을 만든
 * 프로토타입)과 수치가 같다: 같은 자세 · heading 적분, 같은 속도 추정, 첫 틱 dt = 1/40 s, `distance ≥ 1` 이면 UVD.
 * 프로토타입 변환 도구처럼 가속도가 세 축 모두 0 인 표본(센서 값이 아직 오지 않은 틱)은 틱으로 쓰지 않는다.
 *
 * - 속도 추정기와 heading 은 모드와 상관없이 틱마다 돈다. 거리는 차량 모드에서만 쌓고, 모드가 바뀌면 0 에서 다시 쌓는다.
 * - TODO(3.0): 보행자(PDR) 걸음 검출 · 보폭 · looking 은 아직 없다. 보행자 모드에서는 UVD 를 내지 않는다.
 */
internal class UvdEngine(
    model: VehicleSpeedModel,
    bias: MagBias?,
    initialMode: UserMode,
) {
    class Output(val uvd: UserVelocity?, val stop: VehicleStop?)

    private val speed = VehicleSpeedEstimator(model, bias?.h?.toDoubleArray(), bias?.g?.toDoubleArray())
    private val attitude = AttitudeHeading()

    @Volatile private var pendingMode: UserMode = initialMode
    var mode: UserMode = initialMode
        private set

    private var distance = 0.0
    private var preTime = 0L
    private var first = true
    private var vehicleIndex = 0
    @Suppress("unused") private var pedestrianIndex = 0
    private var stopEmitted = false

    /** 다음 틱부터 쓰인다 ([C-Common-27]). 아무 스레드에서 불러도 된다. */
    fun setMode(m: UserMode) { pendingMode = m }

    /** 지금 바이어스 누적값 (stop 때 저장). */
    val bias: MagBias get() = MagBias(speed.biasH.toList(), speed.biasG.toList())

    val speedKmh: Double get() = speed.speedKmh

    fun onTick(s: SensorSample): Output? {
        val acc = s.acc.toDoubleArray()
        if (acc.size < 3 || (acc[0] == 0.0 && acc[1] == 0.0 && acc[2] == 0.0)) return null
        val gyro = s.gyro.toDoubleArray()
        val mag = s.mag.toDoubleArray()
        if (gyro.size < 3 || mag.size < 3) return null

        val m = pendingMode
        if (m != mode) {
            mode = m
            distance = 0.0
        }
        val t = s.mobileTime
        val heading = attitude.update(t, gyro, s.roll, s.pitch)
        val v = speed.onSample(t, acc, gyro, mag)
        val dtS = if (first) 1.0 / 40.0 else (t - preTime) / 1000.0
        first = false
        preTime = t

        if (mode != UserMode.VEHICLE) return null // TODO(3.0): 보행자 UVD

        distance += v / 3.6 * dtS
        if (distance >= 1.0) {
            vehicleIndex++
            val u = UserVelocity(
                mobileTime = t,
                index = vehicleIndex,
                length = r3(distance),
                heading = r3(heading),
                looking = true,
                mode = UserMode.VEHICLE,
                velocity = r3(v),
            )
            distance = 0.0
            stopEmitted = false
            return Output(u, null)
        }
        if (speed.stopped && !stopEmitted) {
            stopEmitted = true
            return Output(null, VehicleStop(t, vehicleIndex))
        }
        return null
    }

    private fun r3(x: Double) = Decimals.roundHalfEven(x, 3)
}
