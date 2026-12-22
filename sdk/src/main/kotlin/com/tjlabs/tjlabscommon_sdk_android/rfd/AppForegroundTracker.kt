package com.tjlabs.tjlabscommon_sdk_android.rfd

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * 앱이 BLE 스캔 결과를 받을 수 있는 상태(포그라운드 · 잠금 해제)인지 추적한다 — [AndroidRfdGenerator] 백그라운드 스캔 정책용.
 *
 * - 시작된 Activity 수가 0 이 되면 백그라운드 (화면 꺼짐 · 다른 앱 · 홈). 다시 생기면 포그라운드.
 *   등록 시점에 앱이 보이고 있으면 Activity 1 개로 센다 (Hana HanaAppLifecycleWatcher · Jupiter 2230/2231 과 같은 방식).
 * - 포그라운드인데 잠금 화면이면(잠금 위 표시 Activity 등) 아직 결과를 받을 수 없다 — 1 초마다 잠금 해제를 확인한다.
 *   백그라운드 · 잠금 화면에서 시작한 스캔은 OS 가 결과를 보내지 않는다 (2026-11-25 s25u · 11-27 fold7 재현).
 *
 * 콜백은 main 스레드에서, 상태가 바뀔 때만 부른다. [register] · [unregister] 도 main 스레드에서.
 */
internal class AppForegroundTracker(
    private val app: Application,
    private val onChange: (foreground: Boolean, usable: Boolean) -> Unit,
) : Application.ActivityLifecycleCallbacks {
    private val handler = Handler(Looper.getMainLooper())
    private val keyguardManager = app.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
    private var started = 0
    private var registered = false

    var isForeground: Boolean = true
        private set
    var isUsable: Boolean = true
        private set

    private val unlockPoller = object : Runnable {
        override fun run() {
            if (!registered || !isForeground) return
            update()
            if (!isUsable) handler.postDelayed(this, UNLOCK_POLL_MILLIS)
        }
    }

    fun register() {
        if (registered) return
        val foreground = isForegroundNow()
        started = if (foreground) 1 else 0
        isForeground = foreground
        isUsable = foreground && !isKeyguardLocked()
        app.registerActivityLifecycleCallbacks(this)
        registered = true
        if (isForeground && !isUsable) handler.postDelayed(unlockPoller, UNLOCK_POLL_MILLIS)
    }

    fun unregister() {
        if (!registered) return
        app.unregisterActivityLifecycleCallbacks(this)
        handler.removeCallbacks(unlockPoller)
        registered = false
    }

    override fun onActivityStarted(activity: Activity) {
        started++
        update()
        if (isForeground && !isUsable) {
            handler.removeCallbacks(unlockPoller)
            handler.postDelayed(unlockPoller, UNLOCK_POLL_MILLIS)
        }
    }

    override fun onActivityStopped(activity: Activity) {
        started = (started - 1).coerceAtLeast(0)
        update()
    }

    override fun onActivityResumed(activity: Activity) = update()
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private fun update() {
        if (!registered) return
        val foreground = started > 0
        val usable = foreground && !isKeyguardLocked()
        if (foreground == isForeground && usable == isUsable) return
        isForeground = foreground
        isUsable = usable
        onChange(foreground, usable)
    }

    private fun isKeyguardLocked(): Boolean = keyguardManager?.isKeyguardLocked == true

    private fun isForegroundNow(): Boolean = runCatching {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }.getOrDefault(true)

    private companion object {
        const val UNLOCK_POLL_MILLIS = 1_000L
    }
}
