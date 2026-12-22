package com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle

import com.tjlabs.tjlabscommon_sdk_android.util.Decimals

/**
 * 차량 속도 3.0 (core uvd/dr/02-vehicle-speed.md §1~§8, 수 계산은 §11).
 *
 * 틱마다 [onSample] 로 표본 `(t, a, ω, m)` 하나를 넣는다. 0.5초마다(§2) 특징 11개 → 문맥 66개 →
 * 정지 판정·GBDT 로 속도를 계산하고, 그 값을 다음 계산까지 돌려준다. 첫 계산 전 속도는 0.
 *
 * - 표본 시각은 감소하지 않는다고 본다 (창은 시각으로 이분 탐색).
 * - 수학 함수는 fdlibm 결과를 위해 [StrictMath] 를 쓴다. JVM 은 곱셈·덧셈을 FMA 로 합치지 않는다.
 * - 바이어스 누적값 `H`(3×3, 행 우선 9개), `g`(3)는 [biasH], [biasG] 로 꺼내 저장하고, 생성자로 넣어 이어 쓴다.
 */
internal class VehicleSpeedEstimator(
    private val model: VehicleSpeedModel,
    initialH: DoubleArray? = null,
    initialG: DoubleArray? = null,
) {
    /** 계산 한 번의 결과. 검증·로그용. */
    class Computation(
        val k: Long,
        val tk: Long,
        val tickTime: Long,
        val features: DoubleArray,
        val stopProb: Double,
        val rawSpeed: Double,
        val speedKmh: Double,
        val stop: Boolean,
        /** 1초 창이 모자라 직전 특징(또는 0)을 쓴 계산 */
        val window1sShort: Boolean,
        /** 2초 창이 모자란 계산 */
        val window2sShort: Boolean,
    )

    var listener: ((Computation) -> Unit)? = null

    /** 현재 속도 km/h. 계산 사이에는 직전 계산 값. */
    var speedKmh: Double = 0.0
        private set

    /** 현재 정지 상태 (직전 계산의 p > 문턱). */
    var stopped: Boolean = false
        private set

    var computations: Long = 0
        private set

    private val H = initialH?.copyOf()?.also { require(it.size == 9) } ?: DoubleArray(9)
    private val g = initialG?.copyOf()?.also { require(it.size == 3) } ?: DoubleArray(3)
    private val b = DoubleArray(3)

    val biasH: DoubleArray get() = H.copyOf()
    val biasG: DoubleArray get() = g.copyOf()
    val biasEstimate: DoubleArray get() = b.copyOf()

    // ---- 표본 저장 (절대 번호, 앞쪽은 주기적으로 버림) ----
    private var cap = 1024
    private var base = 0L           // 저장된 첫 표본의 절대 번호
    private var n = 0L              // 받은 표본 수
    private var ts = LongArray(cap)
    private var acc = DoubleArray(cap * 3)
    private var gyr = DoubleArray(cap * 3)
    private var mag = DoubleArray(cap * 3)
    private var accN = DoubleArray(cap)
    private var mBar = DoubleArray(cap * 3)
    private var cVec = DoubleArray(cap * 3)
    private var okv = BooleanArray(cap)

    private fun s(i: Long): Int = (i - base).toInt()

    // ---- 계산 시각 ----
    private var t0 = 0L
    private var k = 0L
    private var nextTk = 0L

    // ---- 특징 이력 ----
    private val hist = ArrayList<DoubleArray>()   // F_{k-HIST+1} … F_k
    private var histFirstK = 0L
    private var last: DoubleArray? = null
    private var lastT = 0L
    private var lastBands: DoubleArray? = null    // 6~10 (aE1~aE4, aHiFrac)
    private var lastBandsT = 0L

    private val decay = StrictMath.pow(0.98, 0.5)

    // 진동 대역 상수
    private val hann = DoubleArray(80) { j -> 0.5 - 0.5 * StrictMath.cos(2.0 * Math.PI * j / 79.0) }
    private val cosT = DoubleArray(41 * 80)
    private val sinT = DoubleArray(41 * 80)

    init {
        for (q in 0..40) for (j in 0 until 80) {
            val ang = 2.0 * Math.PI * q * j / 80.0
            cosT[q * 80 + j] = StrictMath.cos(ang)
            sinT[q * 80 + j] = StrictMath.sin(ang)
        }
        solveBias()
    }

    /**
     * 틱의 표본 하나. [mag] 는 앞 3값(보정하지 않은 x, y, z)만 쓴다.
     * @return 이 틱의 속도 km/h (이 틱에 계산이 있었으면 새 값)
     */
    fun onSample(t: Long, a: DoubleArray, w: DoubleArray, m: DoubleArray): Double {
        ensureCapacity()
        val i = n
        val r = s(i)
        ts[r] = t
        for (d in 0..2) { acc[r * 3 + d] = a[d]; gyr[r * 3 + d] = w[d]; mag[r * 3 + d] = m[d] }
        accN[r] = StrictMath.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
        okv[r] = if (i == 0L) false else {
            val dt = (t - ts[s(i - 1)]) / 1000.0
            dt > 0.0 && dt <= 0.1
        }
        n++
        if (i == 0L) { t0 = t; nextTk = t0 + 1000 }
        // m̄_{i−2} 는 표본 i 가 들어오면 정해진다
        if (i >= 2) smooth(i - 2)

        // t ≥ t_k 인 표본 2개를 받은 틱에서 t_k 를 계산한다
        while (countAtOrAfter(nextTk) >= 2) {
            compute(nextTk, t)
            k++
            nextTk = t0 + 1000 + 500 * k
        }
        return speedKmh
    }

    private fun countAtOrAfter(tt: Long): Int {
        var c = 0
        var j = n - 1
        while (j >= base && ts[s(j)] >= tt) { c++; if (c >= 2) break; j-- }
        return c
    }

    private fun ensureCapacity() {
        // 2초 창 앞의 표본은 필요 없다. 평활에 앞 2개가 더 필요하므로 여유를 둔다.
        val keepFrom = maxOf(base, lower(nextTk - 2000 - 500) - 8)
        if (n - base < cap) {
            if (keepFrom - base > cap / 2) compact(keepFrom)
            return
        }
        compact(keepFrom)
        if (n - base >= cap) grow()
    }

    private fun compact(from: Long) {
        val cnt = (n - from).toInt()
        val off = (from - base).toInt()
        System.arraycopy(ts, off, ts, 0, cnt)
        System.arraycopy(accN, off, accN, 0, cnt)
        System.arraycopy(okv, off, okv, 0, cnt)
        for (arr in arrayOf(acc, gyr, mag, mBar, cVec)) System.arraycopy(arr, off * 3, arr, 0, cnt * 3)
        base = from
    }

    private fun grow() {
        cap *= 2
        ts = ts.copyOf(cap); accN = accN.copyOf(cap); okv = okv.copyOf(cap)
        acc = acc.copyOf(cap * 3); gyr = gyr.copyOf(cap * 3); mag = mag.copyOf(cap * 3)
        mBar = mBar.copyOf(cap * 3); cVec = cVec.copyOf(cap * 3)
    }

    /** §3. m̄_j, 그리고 ok_j 이면 c_j = ṁ_j + ω_j × m̄_j. */
    private fun smooth(j: Long) {
        val r = s(j)
        for (d in 0..2) {
            var sum = 0.0
            for (o in -2..2) {
                val q = j + o
                sum += if (q >= 0) mag[s(q) * 3 + d] else 0.0
            }
            mBar[r * 3 + d] = sum / 5.0
        }
        if (okv[r]) {
            val p = s(j - 1)
            val dt = (ts[r] - ts[p]) / 1000.0
            val d0 = (mBar[r * 3] - mBar[p * 3]) / dt
            val d1 = (mBar[r * 3 + 1] - mBar[p * 3 + 1]) / dt
            val d2 = (mBar[r * 3 + 2] - mBar[p * 3 + 2]) / dt
            val w0 = gyr[r * 3]; val w1 = gyr[r * 3 + 1]; val w2 = gyr[r * 3 + 2]
            val m0 = mBar[r * 3]; val m1 = mBar[r * 3 + 1]; val m2 = mBar[r * 3 + 2]
            cVec[r * 3] = d0 + (w1 * m2 - w2 * m1)
            cVec[r * 3 + 1] = d1 + (w2 * m0 - w0 * m2)
            cVec[r * 3 + 2] = d2 + (w0 * m1 - w1 * m0)
        } else {
            cVec[r * 3] = 0.0; cVec[r * 3 + 1] = 0.0; cVec[r * 3 + 2] = 0.0
        }
    }

    /** t ≥ tt 인 첫 표본 번호. */
    private fun lower(tt: Long): Long {
        var lo = base
        var hi = n
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (ts[s(mid)] < tt) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun compute(tk: Long, tickTime: Long) {
        val i1 = lower(tk)
        val i0 = lower(tk - 1000)
        val s0 = lower(tk - 2000)
        val F: DoubleArray
        var short1 = false
        var short2 = false
        if (i1 - i0 < 10) {
            short1 = true
            F = if (last != null && tk - lastT <= 3000) last!!.copyOf() else DoubleArray(VehicleSpeedModel.N_FEATURES)
        } else {
            F = features(i0, i1)
            // §5.1 진동 대역
            val nb = (i1 - s0).toInt()
            val L = (ts[s(i1 - 1)] - ts[s(s0)]) / 1000.0
            val bandsOk = !(nb <= 20 || L <= 1.5)
            val E = DoubleArray(4)
            if (bandsOk) bands(s0, i1, L, E)
            F[5] = StrictMath.log1p(E[0]); F[6] = StrictMath.log1p(E[1])
            F[7] = StrictMath.log1p(E[2]); F[8] = StrictMath.log1p(E[3])
            val tot = E[0] + E[1] + E[2] + E[3]
            F[9] = if (tot == 0.0) 0.0 else (E[2] + E[3]) / tot
            for (j in F.indices) F[j] = Decimals.roundHalfEven(F[j], 5)
            if (bandsOk) {
                lastBands = F.copyOfRange(5, 10); lastBandsT = tk
            } else {
                short2 = true
                val lb = lastBands
                if (lb != null && tk - lastBandsT <= 3000) for (j in 0..4) F[5 + j] = lb[j]
                else for (j in 0..4) F[5 + j] = 0.0
            }
            last = F.copyOf(); lastT = tk
        }

        // §4 바이어스 누적 갱신 (특징 계산 뒤). 새 b̂ 는 다음 계산부터.
        updateBias(tk, i1)

        // §7 문맥, §8 정지·속도
        hist.add(F)
        if (hist.size > HIST) { hist.removeAt(0); histFirstK++ }
        val x = context()
        val p = model.stopProbability(x)
        val vRaw = model.rawSpeed(x)
        val stop = p > model.stopThreshold
        var v = vRaw
        if (v < 0.0) v = 0.0
        if (v > model.speedMaxKmh) v = model.speedMaxKmh
        if (stop) v = 0.0
        speedKmh = v
        stopped = stop
        computations++
        solveBias()
        listener?.invoke(Computation(k, tk, tickTime, F.copyOf(), p, vRaw, v, stop, short1, short2))
    }

    /** §5 1~5, 11. 6~10 은 호출한 쪽이 채운다. */
    private fun features(i0: Long, i1: Long): DoubleArray {
        val F = DoubleArray(VehicleSpeedModel.N_FEATURES)
        // 1~3: ‖r_i‖, i = i0+1 … i1−1 가운데 ok_i
        val rn = DoubleArray((i1 - i0).toInt())
        var nr = 0
        for (i in i0 + 1 until i1) {
            val r = s(i)
            if (!okv[r]) continue
            val w0 = gyr[r * 3]; val w1 = gyr[r * 3 + 1]; val w2 = gyr[r * 3 + 2]
            val x0 = cVec[r * 3] - (w1 * b[2] - w2 * b[1])
            val x1 = cVec[r * 3 + 1] - (w2 * b[0] - w0 * b[2])
            val x2 = cVec[r * 3 + 2] - (w0 * b[1] - w1 * b[0])
            rn[nr++] = StrictMath.sqrt(x0 * x0 + x1 * x1 + x2 * x2)
        }
        if (nr == 0) { rn[0] = 0.0; nr = 1 }
        var sm = 0.0
        for (j in 0 until nr) sm += rn[j]
        val mean = sm / nr
        java.util.Arrays.sort(rn, 0, nr)
        F[0] = StrictMath.log1p(quantileSorted(rn, nr, 0.5))
        F[1] = StrictMath.log1p(mean)
        F[2] = StrictMath.log1p(quantileSorted(rn, nr, 0.9))

        // 4: ‖a_i‖ 표준편차 (n 으로 나눔)
        val cnt = (i1 - i0).toInt()
        var ma = 0.0
        for (i in i0 until i1) ma += accN[s(i)]
        ma /= cnt
        var vs = 0.0
        for (i in i0 until i1) { val d = accN[s(i)] - ma; vs += d * d }
        F[3] = StrictMath.sqrt(vs / cnt)

        // 5: accNJerk
        val jk = DoubleArray(cnt)
        var nj = 0
        for (i in i0 + 1 until i1) {
            val dt = (ts[s(i)] - ts[s(i - 1)]) / 1000.0
            if (dt > 0.0 && dt <= 0.1) jk[nj++] = Math.abs(accN[s(i)] - accN[s(i - 1)]) / dt
        }
        F[4] = if (nj == 0) 0.0 else { java.util.Arrays.sort(jk, 0, nj); StrictMath.log1p(quantileSorted(jk, nj, 0.5)) }

        // 11: yawRate = abs(mean(ω_i · u)), u = ā / ‖ā‖
        var ax = 0.0; var ay = 0.0; var az = 0.0
        for (i in i0 until i1) { val r = s(i); ax += acc[r * 3]; ay += acc[r * 3 + 1]; az += acc[r * 3 + 2] }
        ax /= cnt; ay /= cnt; az /= cnt
        val an = StrictMath.sqrt(ax * ax + ay * ay + az * az)
        if (an > 0.0) {
            val u0 = ax / an; val u1 = ay / an; val u2 = az / an
            var sy = 0.0
            for (i in i0 until i1) { val r = s(i); sy += gyr[r * 3] * u0 + gyr[r * 3 + 1] * u1 + gyr[r * 3 + 2] * u2 }
            F[10] = Math.abs(sy / cnt)
        } else F[10] = 0.0
        return F
    }

    /** §5.1 E_1~E_4. */
    private fun bands(s0: Long, i1: Long, L: Double, E: DoubleArray) {
        val tFirst = ts[s(s0)]
        val xs = DoubleArray(80)
        var p = s0   // t_p ≥ tau 인 첫 표본을 찾는 포인터
        for (j in 0 until 80) {
            val tau = j * L / 80.0
            while (p < i1 - 1 && (ts[s(p)] - tFirst) / 1000.0 < tau) p++
            val tb = (ts[s(p)] - tFirst) / 1000.0
            xs[j] = if (tb == tau || p == s0) accN[s(p)] else {
                val ta = (ts[s(p - 1)] - tFirst) / 1000.0
                val xa = accN[s(p - 1)]; val xb = accN[s(p)]
                if (tb < tau) xb else xa + (xb - xa) * (tau - ta) / (tb - ta)
            }
        }
        var mean = 0.0
        for (j in 0 until 80) mean += xs[j]
        mean /= 80.0
        for (j in 0 until 80) xs[j] = (xs[j] - mean) * hann[j]
        for (q in 0..40) {
            val f = 2.0 * q / L
            val band = when {
                f >= 1.0 && f < 4.0 -> 0
                f >= 4.0 && f < 8.0 -> 1
                f >= 8.0 && f < 12.0 -> 2
                f >= 12.0 && f < 19.5 -> 3
                else -> -1
            }
            if (band < 0) continue
            var re = 0.0; var im = 0.0
            for (j in 0 until 80) { re += xs[j] * cosT[q * 80 + j]; im -= xs[j] * sinT[q * 80 + j] }
            E[band] += re * re + im * im
        }
    }

    /** §4. i: t_k − 500 ≤ t_i < t_k 이고 ok_i. [ω]×ᵀ[ω]× 와 [ω]×ᵀ c 는 행렬곱 그대로 (k 순서로 더함). */
    private fun updateBias(tk: Long, i1: Long) {
        for (j in 0..8) H[j] = decay * H[j]
        for (j in 0..2) g[j] = decay * g[j]
        val dH = DoubleArray(9)
        val dg = DoubleArray(3)
        val M = DoubleArray(9)
        for (i in lower(tk - 500) until i1) {
            val r = s(i)
            if (!okv[r]) continue
            val w0 = gyr[r * 3]; val w1 = gyr[r * 3 + 1]; val w2 = gyr[r * 3 + 2]
            // [ω]× = [[0, −w2, w1], [w2, 0, −w0], [−w1, w0, 0]]
            M[0] = 0.0; M[1] = -w2; M[2] = w1
            M[3] = w2; M[4] = 0.0; M[5] = -w0
            M[6] = -w1; M[7] = w0; M[8] = 0.0
            for (rr in 0..2) for (cc in 0..2) {
                var e = 0.0
                for (kk in 0..2) e += M[kk * 3 + rr] * M[kk * 3 + cc]
                dH[rr * 3 + cc] += e
            }
            for (rr in 0..2) {
                var e = 0.0
                for (kk in 0..2) e += M[kk * 3 + rr] * cVec[r * 3 + kk]
                dg[rr] += e
            }
        }
        for (j in 0..8) H[j] += dH[j]
        for (j in 0..2) g[j] += dg[j]
    }

    /** b̂ = (H + 0.5 I)⁻¹ g, 부분 피벗 LU. */
    private fun solveBias() {
        val A = Array(3) { r -> DoubleArray(3) { c -> if (r == c) H[r * 3 + c] + 0.5 else H[r * 3 + c] } }
        val y = g.copyOf()
        for (col in 0..2) {
            var piv = col
            for (r in col + 1..2) if (Math.abs(A[r][col]) > Math.abs(A[piv][col])) piv = r
            if (piv != col) {
                val tA = A[col]; A[col] = A[piv]; A[piv] = tA
                val ty = y[col]; y[col] = y[piv]; y[piv] = ty
            }
            for (r in col + 1..2) {
                val f = A[r][col] / A[col][col]
                for (c in col..2) A[r][c] -= f * A[col][c]
                y[r] -= f * y[col]
            }
        }
        for (r in 2 downTo 0) {
            var sum = y[r]
            for (c in r + 1..2) sum -= A[r][c] * b[c]
            b[r] = sum / A[r][r]
        }
    }

    /** §7 x = [F_k | lag(1) | lag(2) | mean(5) | mean(10) | F_k²]. */
    private fun context(): DoubleArray {
        val nf = VehicleSpeedModel.N_FEATURES
        val x = DoubleArray(VehicleSpeedModel.N_INPUTS)
        val kk = k
        fun fk(idx: Long) = hist[(idx - histFirstK).toInt()]
        val Fk = fk(kk)
        val l1 = fk(kk - 2 * minOf(1L, kk / 2))
        val l2 = fk(kk - 2 * minOf(2L, kk / 2))
        for (j in 0 until nf) {
            x[j] = Fk[j]
            x[nf + j] = l1[j]
            x[2 * nf + j] = l2[j]
            x[5 * nf + j] = Fk[j] * Fk[j]
        }
        for ((blk, wn) in arrayOf(3 to 5, 4 to 10)) {
            val off = blk * nf
            var cn = 0
            for (jj in 0 until wn) {
                val idx = kk - 2 * jj
                if (idx < 0) break
                val f = fk(idx)
                for (j in 0 until nf) x[off + j] += f[j]
                cn++
            }
            for (j in 0 until nf) x[off + j] /= cn.toDouble()
        }
        return x
    }

    companion object {
        private const val HIST = 19   // F_{k−18} … F_k (10초 평균)

        /** 오름차순 정렬된 [v] 의 앞 [n] 개에서 위치 (n−1)q 를 앞뒤 값으로 선형 보간. */
        fun quantileSorted(v: DoubleArray, n: Int, q: Double): Double {
            val pos = (n - 1) * q
            val lo = Math.floor(pos).toInt()
            val frac = pos - lo
            if (frac == 0.0 || lo + 1 >= n) return v[lo]
            return v[lo] + (v[lo + 1] - v[lo]) * frac
        }
    }
}
