# Common SDK 3.0 — 호스트 앱이 minify 할 때 적용되는 규칙.
# 3.0 공개 타입을 빠짐없이 유지한다 (platform.md "플랫폼 전용 항목"). 내부 구현은 줄여도 된다.
-keep class com.tjlabs.tjlabscommon_sdk_android.CommonModule { *; }
-keep class com.tjlabs.tjlabscommon_sdk_android.Common { public *; }
-keep class com.tjlabs.tjlabscommon_sdk_android.CommonInternalApi
-keep public class com.tjlabs.tjlabscommon_sdk_android.* { public *; }
-keep public class com.tjlabs.tjlabscommon_sdk_android.*$* { public *; }
-keep public interface com.tjlabs.tjlabscommon_sdk_android.tap.MeasurementTap { *; }
# 차량 속도 모델 파일은 Java 리소스로 읽는다 (VehicleSpeedModel.RESOURCE, 절대 경로).
-keepnames class com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle.VehicleSpeedModel
