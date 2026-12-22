package com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle

import com.tjlabs.tjlabscommon_sdk_android.util.MiniJson

/**
 * 차량 속도 모델 (core uvd/dr/02-vehicle-speed.md §8, §10).
 * 파일은 vehicle-speed-model.json 하나. 두 OS와 서버가 같은 파일을 쓴다.
 */
internal class VehicleSpeedModel(
    val version: String,
    val features: List<String>,
    val base: Double,
    val lr: Double,
    val roots: IntArray,
    val feat: IntArray,
    val thr: DoubleArray,
    val left: IntArray,
    val right: IntArray,
    val value: DoubleArray,
    val mu: DoubleArray,
    val sd: DoubleArray,
    val w: DoubleArray,
    val stopClip: Double,
    val stopThreshold: Double,
    val speedMaxKmh: Double,
) {
    val nFeatures: Int get() = features.size
    val nInputs: Int get() = mu.size

    init {
        require(features.size == N_FEATURES) { "특징 수 ${features.size} ≠ $N_FEATURES" }
        require(mu.size == N_INPUTS && sd.size == N_INPUTS) { "stop.mu/sd 길이 ≠ $N_INPUTS" }
        require(w.size == N_INPUTS + 1) { "stop.w 길이 ≠ ${N_INPUTS + 1}" }
        val n = feat.size
        require(thr.size == n && left.size == n && right.size == n && value.size == n) { "gbdt 노드 배열 길이 불일치" }
        for (j in 0 until n) if (feat[j] >= 0) {
            require(feat[j] < N_INPUTS) { "노드 $j feat=${feat[j]} 범위 밖" }
            require(left[j] in 0 until n && right[j] in 0 until n) { "노드 $j 자식 범위 밖" }
        }
        for (r in roots) require(r in 0 until n) { "뿌리 $r 범위 밖" }
    }

    /** §8 정지 판정 확률 p. */
    fun stopProbability(x: DoubleArray): Double {
        var z = w[0]
        for (j in 0 until N_INPUTS) {
            var q = (x[j] - mu[j]) / sd[j]
            if (q < -stopClip) q = -stopClip
            if (q > stopClip) q = stopClip
            z += w[j + 1] * q
        }
        if (z < -30.0) z = -30.0
        if (z > 30.0) z = 30.0
        return 1.0 / (1.0 + StrictMath.exp(-z))
    }

    /** 트리 하나의 잎 값. x[feat] ≤ thr 이면 왼쪽. */
    fun leaf(tree: Int, x: DoubleArray): Double {
        var n = roots[tree]
        while (feat[n] >= 0) n = if (x[feat[n]] <= thr[n]) left[n] else right[n]
        return value[n]
    }

    /** §8 v_raw = base + Σ lr × leaf_t(x). base 에서 시작해 트리 순서대로 더한다. */
    fun rawSpeed(x: DoubleArray): Double {
        var s = base
        for (t in roots.indices) s += lr * leaf(t, x)
        return s
    }

    companion object {
        const val N_FEATURES = 11
        const val N_INPUTS = 66
        const val RESOURCE = "/com/tjlabs/tjlabscommon_sdk_android/uvd/vehicle/vehicle-speed-model.json"

        /** SDK 에 들어 있는 모델 파일. */
        fun loadDefault(): VehicleSpeedModel {
            val s = VehicleSpeedModel::class.java.getResourceAsStream(RESOURCE)
                ?: throw IllegalStateException("모델 리소스 없음: $RESOURCE")
            return fromJson(s.use { it.readBytes().toString(Charsets.UTF_8) })
        }

        @Suppress("UNCHECKED_CAST")
        fun fromJson(text: String): VehicleSpeedModel {
            val root = MiniJson.parse(text) as Map<String, Any?>
            val g = root["gbdt"] as Map<String, Any?>
            val st = root["stop"] as Map<String, Any?>
            fun d(o: Any?) = (o as Number).toDouble()
            fun da(o: Any?) = (o as List<Any?>).map { d(it) }.toDoubleArray()
            fun ia(o: Any?) = (o as List<Any?>).map {
                val v = d(it); require(v == Math.rint(v)) { "정수가 아님: $v" }; v.toInt()
            }.toIntArray()
            return VehicleSpeedModel(
                version = root["version"] as String,
                features = (root["features"] as List<Any?>).map { it as String },
                base = d(g["base"]), lr = d(g["lr"]),
                roots = ia(g["roots"]), feat = ia(g["feat"]), thr = da(g["thr"]),
                left = ia(g["left"]), right = ia(g["right"]), value = da(g["value"]),
                mu = da(st["mu"]), sd = da(st["sd"]), w = da(st["w"]),
                stopClip = d(st["clip"]), stopThreshold = d(st["threshold"]),
                speedMaxKmh = d(root["speedMaxKmh"]),
            )
        }
    }
}
