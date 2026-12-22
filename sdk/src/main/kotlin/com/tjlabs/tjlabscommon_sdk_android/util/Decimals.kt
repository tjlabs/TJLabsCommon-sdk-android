package com.tjlabs.tjlabscommon_sdk_android.util

import java.math.BigDecimal
import java.math.RoundingMode

/** 이진 값 그대로(BigDecimal(double) 은 정확한 이진 값)를 소수 [scale] 자리로 반올림. 정확히 가운데면 짝수 쪽. */
internal object Decimals {
    fun roundHalfEven(x: Double, scale: Int): Double {
        if (x.isNaN() || x.isInfinite()) return x
        return BigDecimal(x).setScale(scale, RoundingMode.HALF_EVEN).toDouble()
    }

    /** JSON 출력용 문자열. 소수 [scale] 자리 half-even, 뒤의 0 제거. */
    fun format(x: Double, scale: Int): String {
        if (x.isNaN() || x.isInfinite()) return "null"
        val s = BigDecimal(x).setScale(scale, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
        return if (s == "-0") "0" else s
    }
}
