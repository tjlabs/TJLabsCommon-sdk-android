package com.tjlabs.tjlabscommon_sdk_android

import android.app.Application
import android.content.Context
import android.os.Build
import com.tjlabs.tjlabscommon_sdk_android.record.FileMeasurementRecorder
import com.tjlabs.tjlabscommon_sdk_android.record.FileMeasurementReplayer
import com.tjlabs.tjlabscommon_sdk_android.record.HeaderEnv
import com.tjlabs.tjlabscommon_sdk_android.rfd.AndroidRfdGenerator
import com.tjlabs.tjlabscommon_sdk_android.tap.LegacySensorLine
import com.tjlabs.tjlabscommon_sdk_android.uvd.AndroidUvdGenerator

/**
 * Common 진입점 (design.md "선언", platform.md "선언"). `make…` 는 부를 때마다 새 인스턴스를 만든다 ([C-Common-01]).
 * 안에서는 `applicationContext` 만 보관한다.
 */
@CommonInternalApi
object Common {
    fun makeRfdGenerator(context: Context): RfdGenerator = AndroidRfdGenerator(app(context))

    fun makeUvdGenerator(context: Context): UvdGenerator {
        val app = app(context)
        return AndroidUvdGenerator(app) { legacyHeader(app) }
    }

    /** 기록기. 파일은 `filesDir` 에 둔다. 쓸 수 없으면 [RecordError.StorageUnavailable]. */
    fun makeRecorder(context: Context, name: String): MeasurementRecorder {
        val app = app(context)
        return FileMeasurementRecorder.create(app.filesDir, name, System.currentTimeMillis(), headerEnv(app))
    }

    fun makeReplayer(context: Context): MeasurementReplayer = FileMeasurementReplayer(app(context).filesDir)

    fun deviceInfo(context: Context): DeviceInfo {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val joined = listOf(manufacturer, model).filter { it.isNotEmpty() }.joinToString(" ")
        return DeviceInfo(
            model = joined.ifEmpty { "unknown" },
            osType = "Android",
            osVersion = Build.VERSION.SDK_INT.toString(),
        )
    }

    private fun app(context: Context): Application = context.applicationContext as Application

    private fun appVersion(app: Application): String =
        runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull().orEmpty()

    private fun headerEnv(app: Application): HeaderEnv {
        val d = deviceInfo(app)
        return HeaderEnv(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            osType = d.osType,
            osVersion = d.osVersion,
            appId = app.packageName,
            appVersion = appVersion(app),
        )
    }

    private fun legacyHeader(app: Application): LegacySensorLine.HeaderInfo {
        val e = headerEnv(app)
        return LegacySensorLine.HeaderInfo(
            userName = "",
            serviceStartTime = System.currentTimeMillis(),
            manufacturer = e.manufacturer,
            model = e.model,
            sdkInt = e.sdkInt,
            osType = e.osType,
            osVersion = e.osVersion,
            appId = e.appId,
            appVersion = e.appVersion,
        )
    }
}
