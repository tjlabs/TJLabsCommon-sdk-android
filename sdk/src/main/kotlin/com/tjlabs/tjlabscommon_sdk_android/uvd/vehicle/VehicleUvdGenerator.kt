package com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle

import com.tjlabs.tjlabscommon_sdk_android.uvd.common.AttitudeHeading

/** UVD 하나 (core uvd/common/02-format.md). 수 값은 내부 정밀도 그대로이고, 내보낼 때 소수 셋째 자리로 반올림한다. */
internal data class VehicleUvd(
    val mobileTime: Long,
    val index: Int,
    val length: Double,
    val heading: Double,
    val looking: Boolean,
    val mode: String,
    val speedKmh: Double,
)

/**
 * 차량 모드 UVD 생성 (core uvd/00-index.md §2, uvd/dr/02-vehicle-speed.md §9).
 * 틱마다 [onTick] 을 부르면, 누적 거리가 1 m 이상이 된 틱에서 UVD 하나를 돌려준다.
 * 자세·heading 은 UVD 를 내지 않는 틱에도 갱신한다. index 는 1부터.
 */
internal class VehicleUvdGenerator(
    model: VehicleSpeedModel,
    initialH: DoubleArray? = null,
    initialG: DoubleArray? = null,
) {
    val speed = VehicleSpeedEstimator(model, initialH, initialG)
    val attitude = AttitudeHeading()

    private var distance = 0.0
    private var index = 0
    private var preTime = 0L
    private var first = true

    /**
     * @param time 틱 시각 (Unix epoch ms)
     * @param acc m/s², 중력 포함
     * @param gyro rad/s
     * @param mag 보정하지 않은 자기장. 앞 3값만 쓴다
     * @param roll 자세 출처 roll (rad), [com.tjlabs.tjlabscommon_sdk_android.uvd.common.AttitudeSource]
     * @param pitch 자세 출처 pitch (rad)
     */
    fun onTick(time: Long, acc: DoubleArray, gyro: DoubleArray, mag: DoubleArray, roll: Double, pitch: Double): VehicleUvd? {
        val heading = attitude.update(time, gyro, roll, pitch)
        val v = speed.onSample(time, acc, gyro, mag)
        val dtS = if (first) 1.0 / 40.0 else (time - preTime) / 1000.0
        first = false
        preTime = time
        distance += v / 3.6 * dtS
        if (distance >= 1.0) {
            index++
            val u = VehicleUvd(time, index, distance, heading, true, MODE, v)
            distance = 0.0
            return u
        }
        return null
    }

    companion object {
        const val MODE = "DR"
    }
}
