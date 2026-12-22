package com.tjlabs.tjlabscommon_sdk_android.uvd.common

/**
 * 자세 출처 (core uvd/common/01-attitude.md §1~§2, platform/android-sensor.md §3, platform/ios-sensor.md §2).
 * 값은 라디안 `(roll, pitch)`. 계산할 수 없으면 NaN 을 돌려주고, [AttitudeHeading] 이 직전 값으로 바꾼다.
 */
internal object AttitudeSource {
    /**
     * Android game rotation vector → (roll, pitch).
     * `R = getRotationMatrixFromVector(v)`, `o = getOrientation(R)`, roll = o[2], pitch = −o[1].
     * Android 프레임워크 식을 그대로 옮긴 것 (배정밀도로 계산).
     */
    fun fromGameRotationVector(v: DoubleArray): DoubleArray {
        if (v.size < 3) return doubleArrayOf(Double.NaN, Double.NaN)
        val q1 = v[0]; val q2 = v[1]; val q3 = v[2]
        val q0 = if (v.size >= 4) v[3] else {
            val t = 1 - q1 * q1 - q2 * q2 - q3 * q3
            if (t > 0) StrictMath.sqrt(t) else 0.0
        }
        val sqQ1 = 2 * q1 * q1; val sqQ2 = 2 * q2 * q2; val sqQ3 = 2 * q3 * q3
        val q1q2 = 2 * q1 * q2; val q3q0 = 2 * q3 * q0; val q1q3 = 2 * q1 * q3
        val q2q0 = 2 * q2 * q0; val q2q3 = 2 * q2 * q3; val q1q0 = 2 * q1 * q0
        val r = DoubleArray(9)
        r[0] = 1 - sqQ2 - sqQ3; r[1] = q1q2 - q3q0; r[2] = q1q3 + q2q0
        r[3] = q1q2 + q3q0; r[4] = 1 - sqQ1 - sqQ3; r[5] = q2q3 - q1q0
        r[6] = q1q3 - q2q0; r[7] = q2q3 + q1q0; r[8] = 1 - sqQ1 - sqQ2
        // getOrientation: [atan2(R1, R4), asin(−R7), atan2(−R6, R8)]
        val oPitch = StrictMath.asin(-r[7])
        val oRoll = StrictMath.atan2(-r[6], r[8])
        return doubleArrayOf(oRoll, -oPitch)
    }

    /** 가속도 자세 (01-attitude.md §2). iOS 의 자세 출처. */
    fun fromAcc(acc: DoubleArray): DoubleArray {
        val x = acc[0]; val y = acc[1]; val z = acc[2]
        val a = StrictMath.atan(x / StrictMath.sqrt(y * y + z * z))
        val roll = when {
            x > 0 && z < 0 -> a - Math.PI
            x < 0 && z < 0 -> a + Math.PI
            else -> -a
        }
        val pitch = StrictMath.atan(y / StrictMath.sqrt(x * x + z * z))
        return doubleArrayOf(roll, pitch)
    }
}

/**
 * 틱마다 자세 이동 평균과 heading 적분 (01-attitude.md §3~§4).
 * heading 은 라디안으로 적분하고 [headingDeg] 로 도를 준다.
 */
internal class AttitudeHeading {
    private var first = true
    private var srcRoll = 0.0
    private var srcPitch = 0.0
    var rollEma = 0.0; private set
    var pitchEma = 0.0; private set
    private var headingRad = 0.0
    private var lastDelta = 0.0
    private var preTime = 0L

    val headingDeg: Double get() = headingRad * (180.0 / Math.PI)

    /**
     * @param time 틱 시각(ms)
     * @param gyro rad/s
     * @param roll 자세 출처 roll (rad). NaN 이면 직전 값
     * @param pitch 자세 출처 pitch (rad). NaN 이면 직전 값
     */
    fun update(time: Long, gyro: DoubleArray, roll: Double, pitch: Double): Double {
        if (!roll.isNaN()) srcRoll = roll
        if (!pitch.isNaN()) srcPitch = pitch
        if (first) {
            rollEma = srcRoll
            pitchEma = srcPitch
            headingRad = 0.0
            first = false
        } else {
            rollEma = rollEma * (W - 1) / W + srcRoll / W
            pitchEma = pitchEma * (W - 1) / W + srcPitch / W
            val r = -rollEma
            val p = -pitchEma
            val cp = StrictMath.cos(p)
            val gyroNavZ = cp * StrictMath.sin(r) * gyro[0] - StrictMath.sin(p) * gyro[1] + cp * StrictMath.cos(r) * gyro[2]
            val dt = (time - preTime).toDouble()
            var delta = gyroNavZ * dt * 0.001
            if (delta.isNaN()) delta = lastDelta
            lastDelta = delta
            headingRad += delta
        }
        preTime = time
        return headingDeg
    }

    companion object {
        const val W = 20.0
    }
}
