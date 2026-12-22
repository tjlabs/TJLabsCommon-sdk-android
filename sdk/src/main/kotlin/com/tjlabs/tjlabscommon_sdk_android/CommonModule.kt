package com.tjlabs.tjlabscommon_sdk_android

import android.util.Log

/** Common 의 모듈 상수 (jupiter-sdk-3.0 docs/versioning.md "실행 중 버전 확인"). 호스트 앱에 공개한다. */
object CommonModule {
    const val name: String = "TJLabsCommon-sdk-android"
    val version: String get() = BuildConfig.TJLABS_COMMON_SDK_VERSION
    val specCore: String get() = BuildConfig.TJLABS_COMMON_SPEC_CORE
    val specDesign: String get() = BuildConfig.TJLABS_COMMON_SPEC_DESIGN
    val buildId: String get() = BuildConfig.TJLABS_COMMON_SDK_GIT_HASH

    /** [C-Common-69] Common 의 Logcat 로그를 켜고 끈다. 처음에는 꺼져 있다. */
    fun setLogEnabled(enabled: Boolean) {
        CommonLog.enabled = enabled
    }
}

internal object CommonLog {
    @Volatile var enabled: Boolean = false

    fun d(tag: String, msg: String) { if (enabled) runCatching { Log.d(PREFIX + tag, msg) } }
    fun i(tag: String, msg: String) { if (enabled) runCatching { Log.i(PREFIX + tag, msg) } }
    fun w(tag: String, msg: String, t: Throwable? = null) { if (enabled) runCatching { Log.w(PREFIX + tag, msg, t) } }
    fun e(tag: String, msg: String, t: Throwable? = null) { if (enabled) runCatching { Log.e(PREFIX + tag, msg, t) } }

    private const val PREFIX = "TJCommon/"
}
