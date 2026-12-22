package com.tjlabs.tjlabscommon_sdk_android.uvd

import android.content.Context
import com.tjlabs.tjlabscommon_sdk_android.CommonLog
import com.tjlabs.tjlabscommon_sdk_android.MagBias
import com.tjlabs.tjlabscommon_sdk_android.record.JsonLines
import java.io.File

/**
 * 자기장 바이어스 저장 ([C-Common-83], [C-Common-85]). 기기에 하나, `noBackupFilesDir/tjlabs-common/uvd-mag-bias.json`.
 * 실시간 `start` 만 읽고 `stop` 만 쓴다.
 */
internal object MagBiasStore {
    private const val TAG = "MagBiasStore"

    fun file(context: Context) = File(File(context.noBackupFilesDir, "tjlabs-common"), "uvd-mag-bias.json")

    @Synchronized
    fun load(context: Context): MagBias? = loadFrom(file(context))

    @Synchronized
    fun save(context: Context, bias: MagBias) = saveTo(file(context), bias)

    fun loadFrom(f: File): MagBias? = runCatching {
        if (!f.exists()) null else JsonLines.parseBiasJson(f.readText(Charsets.UTF_8))
    }.getOrNull()

    fun saveTo(f: File, bias: MagBias) {
        runCatching {
            if (bias.h.any { !it.isFinite() } || bias.g.any { !it.isFinite() }) return
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(JsonLines.bias(bias), Charsets.UTF_8)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }.onFailure { CommonLog.w(TAG, "save", it) }
    }
}
