package com.tjlabs.tjlabscommon_sdk_android.tap

import com.tjlabs.tjlabscommon_sdk_android.CommonInternalApi
import com.tjlabs.tjlabscommon_sdk_android.ReceivedForce
import com.tjlabs.tjlabscommon_sdk_android.UserVelocity

/**
 * 사내 테스트 빌드(VM SDK 테스트 빌드 등)가 생성기의 값을 세션 파일로 남기기 위한 탭. 기본은 꺼짐(생성기의 `tap = null`).
 *
 * - [onSensorLine]: UVD 생성기가 40 Hz 틱마다 읽은 원시 센서 값을 **2.0 Common 1.0.33 `_sensor.jsonl` 형식**의 한 줄로 준다
 *   (끝의 줄바꿈 없음). 실시간 `start` 직후 첫 줄은 머리 줄(`type=header`)이다. 재생 중에는 부르지 않는다.
 * - [onRfd], [onUvd]: 생성기가 낸 값 그대로 (실시간과 재생 모두).
 *
 * 생성기 스레드에서 동기로 부른다. 오래 걸리는 일(파일 쓰기)은 구현이 버퍼링한다. 던진 예외는 무시한다.
 * 설계 문서(design.md)에 없는 추가 API 다.
 */
@CommonInternalApi
interface MeasurementTap {
    /** 센서 머리 줄에 더할 키·값 (예: `sector_id`, `simulated`, `tenant_user_name`). 값은 String · Number · Boolean · null. */
    fun sensorHeaderExtras(): Map<String, Any?> = emptyMap()

    fun onSensorLine(line: String) {}

    fun onRfd(rfd: ReceivedForce) {}

    fun onUvd(uvd: UserVelocity) {}
}
