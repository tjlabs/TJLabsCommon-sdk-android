package com.tjlabs.tjlabscommon_sdk_android

/**
 * 호스트 앱용이 아닌 Common API 표시 (jupiter-sdk-3.0 docs/Common/platform.md "공개 범위").
 * TJLabs 모듈(Jupiter, JupiterVM, Hana)과 사내 개발용 앱만 opt-in 해서 쓴다.
 */
@RequiresOptIn(
    message = "TJLabs 모듈 사이 전용 API 다. 호스트 앱에서 부르지 않는다.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY, AnnotationTarget.TYPEALIAS)
annotation class CommonInternalApi
