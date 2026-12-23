package com.tjlabs.tjlabscommon_sdk_android.rfd

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import com.tjlabs.tjlabscommon_sdk_android.CommonLog
import com.tjlabs.tjlabscommon_sdk_android.PermissionReason
import com.tjlabs.tjlabscommon_sdk_android.ReceivedForce
import com.tjlabs.tjlabscommon_sdk_android.RfdConfig
import com.tjlabs.tjlabscommon_sdk_android.RfdError
import com.tjlabs.tjlabscommon_sdk_android.RfdGenerator
import com.tjlabs.tjlabscommon_sdk_android.RfdState
import com.tjlabs.tjlabscommon_sdk_android.ScanMode
import com.tjlabs.tjlabscommon_sdk_android.tap.MeasurementTap
import com.tjlabs.tjlabscommon_sdk_android.util.Decimals
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

private const val TAG = "RfdGenerator"
private const val RFD_INTERVAL_MS = 500L
private const val RESTART_INTERVAL_MS = 5 * 60 * 1000L
private const val RESTART_GAP_MS = 500L
private const val RETRY_MIN_MS = 2_000L
private const val RUNNING_CONFIRM_MS = 1_000L

/**
 * Android RFD 생성기 (design.md "RfdGenerator", platform.md "RfdGenerator").
 *
 * - 스캔 제어(시작 · 멈춤 · 재시작 · 블루투스 상태 · 포그라운드 추적)는 main 스레드, RFD 틱은 인스턴스 전용 스레드 하나.
 * - 실행 한 번의 자원은 [Session] 하나에 묶는다. `stop` 은 그 세션을 닫고, 다시 `start` 하면 새 세션이다 ([C-Common-13]).
 */
internal class AndroidRfdGenerator(private val app: Application) : RfdGenerator {
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    private val _rfd = MutableSharedFlow<ReceivedForce>(replay = 0, extraBufferCapacity = Int.MAX_VALUE)
    private val _state = MutableStateFlow<RfdState>(RfdState.Idle)
    override val rfd: Flow<ReceivedForce> = _rfd.asSharedFlow()
    override val state: StateFlow<RfdState> = _state.asStateFlow()

    @Volatile override var tap: MeasurementTap? = null

    /** 지금 실시간 세션 또는 재생. lock 아래에서 바꾼다. */
    private var session: Session? = null
    private var replay: ScheduledExecutorService? = null

    @Volatile private var backgroundScanEnabled = false
    override var isBackgroundScanEnabled: Boolean
        get() = backgroundScanEnabled
        set(value) {
            backgroundScanEnabled = value
            runOnMain { synchronized(lock) { session }?.onBackgroundPolicyChanged() }
        }

    override suspend fun checkAvailability() {
        BlePermissions.check(app)?.let { throw it }
    }

    override suspend fun start(config: RfdConfig) {
        synchronized(lock) { if (_state.value != RfdState.Idle) return }
        BlePermissions.check(app)?.let { throw it }
        val s = synchronized(lock) {
            if (_state.value != RfdState.Idle) return
            Session(config).also {
                session = it
                _state.value = RfdState.Running
            }
        }
        s.startTicks()
        // 포그라운드 추적 · 수신기 등록 · 첫 스캔은 main 에서. 끝날 때까지 기다린다 (platform.md "에러").
        awaitOnMain { s.startOnMain() }
    }

    override fun startReplay(rfds: List<ReceivedForce>, originTime: Long) {
        synchronized(lock) {
            if (_state.value != RfdState.Idle) return
            if (rfds.isEmpty()) return
            val ex = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "tjcommon-rfd-replay").apply { isDaemon = true } }
            replay = ex
            _state.value = RfdState.Replaying
            // [C-Common-79] mobileTime + 500 − originTime 뒤, [C-Common-81] 지난 값은 바로 (같은 지연은 넣은 순서대로 돈다)
            rfds.forEachIndexed { i, r ->
                val delay = (r.mobileTime + RFD_INTERVAL_MS - originTime).coerceAtLeast(0)
                ex.schedule({
                    synchronized(lock) {
                        if (replay !== ex) return@schedule
                        _rfd.tryEmit(r)
                        runCatching { tap?.onRfd(r) }
                        if (i == rfds.lastIndex) {
                            replay = null
                            _state.value = RfdState.Idle
                            ex.shutdown()
                        }
                    }
                }, delay, TimeUnit.MILLISECONDS)
            }
        }
    }

    override fun stop() {
        val s: Session?
        synchronized(lock) {
            s = session
            session = null
            replay?.shutdownNow()
            replay = null
            s?.closed = true
            _state.value = RfdState.Idle
        }
        s?.ticks?.shutdownNow()
        if (s != null) runOnMain { s.cleanupOnMain() }
    }

    private fun setState(s: Session, v: RfdState) {
        synchronized(lock) {
            if (session !== s || s.closed) return
            if (_state.value != v) {
                CommonLog.i(TAG, "state $v")
                _state.value = v
            }
        }
    }

    // ---- 실행 한 번 ----

    private inner class Session(val config: RfdConfig) {
        @Volatile var closed = false
        val window = RssiWindow(config.minRssi.coerceIn(-128, 0), config.maxRssi.coerceIn(-128, 0))
        val filter = WardFilter(config)
        var ticks: ScheduledExecutorService? = null

        // main 스레드 전용
        private var scanner: BluetoothLeScanner? = null
        private var scanning = false
        private var pausedForBackground = false
        private var tracker: AppForegroundTracker? = null
        private var pending: Runnable? = null
        private var receiverRegistered = false
        private var lastFailureAt = 0L

        fun startTicks() {
            val ex = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "tjcommon-rfd").apply { isDaemon = true } }
            ticks = ex
            ex.scheduleAtFixedRate({ tick() }, 0, RFD_INTERVAL_MS, TimeUnit.MILLISECONDS)
            ex.scheduleAtFixedRate({ main.post { periodicRestart() } }, RESTART_INTERVAL_MS, RESTART_INTERVAL_MS, TimeUnit.MILLISECONDS)
        }

        private fun tick() {
            try {
                val rfs = window.aggregate(SystemClock.elapsedRealtimeNanos())
                val p = config.pressureSource?.let { runCatching { it.pressure() }.getOrDefault(0.0) } ?: 0.0
                val r = ReceivedForce(
                    mobileTime = System.currentTimeMillis() - RFD_INTERVAL_MS,
                    rfs = rfs,
                    pressure = if (p.isFinite()) Decimals.roundHalfEven(p, 2) else 0.0,
                )
                synchronized(lock) {
                    if (closed || session !== this) return
                    _rfd.tryEmit(r)
                }
                config.recorder?.recordRfd(r)
                runCatching { tap?.onRfd(r) }
            } catch (t: Throwable) {
                CommonLog.e(TAG, "tick", t)
            }
        }

        fun startOnMain() {
            if (closed) return
            runCatching {
                app.registerReceiver(btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
                receiverRegistered = true
            }.onFailure { CommonLog.w(TAG, "registerReceiver", it) }
            tracker = AppForegroundTracker(app) { fg, usable -> onAppStateChanged(fg, usable) }.also { it.register() }
            if (!backgroundScanEnabled && tracker?.isForeground == false) {
                pausedForBackground = true
                CommonLog.i(TAG, "start in background: scan paused until foreground")
            } else {
                startScanNow("start")
            }
        }

        fun cleanupOnMain() {
            pending?.let { main.removeCallbacks(it) }
            pending = null
            stopScanNow()
            tracker?.unregister()
            tracker = null
            if (receiverRegistered) runCatching { app.unregisterReceiver(btReceiver) }
            receiverRegistered = false
            window.clear()
        }

        // ---- 스캔 (main) ----

        @SuppressLint("MissingPermission")
        private fun startScanNow(reason: String) {
            if (closed || pausedForBackground) return
            BlePermissions.check(app)?.let { setState(this, RfdState.Interrupted(it)); return }
            val wait = ScanStartThrottle.shared.delayBeforeStart(SystemClock.elapsedRealtime())
            if (wait > 0L) {
                CommonLog.w(TAG, "scan start ($reason) delayed ${wait}ms: throttle")
                post(wait) { startScanNow(reason) }
                return
            }
            if (scanning) stopScanNow()
            val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            val sc = adapter?.bluetoothLeScanner
            if (sc == null) { setState(this, RfdState.Interrupted(RfdError.BluetoothOff)); return }
            scanner = sc
            ScanStartThrottle.shared.recordStart(SystemClock.elapsedRealtime())
            try {
                sc.startScan(scanFilters(config), scanSettings, scanCallback)
                scanning = true
                CommonLog.i(TAG, "scan started ($reason)")
                val startedAt = SystemClock.elapsedRealtime()
                if (_state.value is RfdState.Interrupted) {
                    // 시작 실패는 onScanFailed 로 늦게 온다. 1초 안에 실패가 없으면 running.
                    post(RUNNING_CONFIRM_MS) {
                        if (scanning && lastFailureAt < startedAt) setState(this, RfdState.Running)
                    }
                }
            } catch (e: SecurityException) {
                setState(this, RfdState.Interrupted(RfdError.PermissionDenied(BlePermissions.permissionReason(app) ?: PermissionReason.MISSING_SCAN_PERMISSION)))
            } catch (e: Exception) {
                CommonLog.w(TAG, "startScan", e)
                setState(this, RfdState.Interrupted(RfdError.ScanFailed(-1)))
                scheduleRetry()
            }
        }

        @SuppressLint("MissingPermission")
        private fun stopScanNow() {
            if (scanning) runCatching { scanner?.stopScan(scanCallback) }
            scanning = false
        }

        private fun scheduleRetry() {
            val wait = ScanStartThrottle.shared.delayBeforeStart(SystemClock.elapsedRealtime()).coerceAtLeast(RETRY_MIN_MS)
            post(wait) { startScanNow("retry") }
        }

        private fun post(delay: Long, block: () -> Unit) {
            pending?.let { main.removeCallbacks(it) }
            val r = Runnable { pending = null; if (!closed) block() }
            pending = r
            main.postDelayed(r, delay)
        }

        private fun periodicRestart() {
            if (closed || pausedForBackground) return
            stopScanNow()
            post(RESTART_GAP_MS) { startScanNow("periodic") }
        }

        fun onBackgroundPolicyChanged() {
            val t = tracker ?: return
            if (closed) return
            if (backgroundScanEnabled && pausedForBackground) {
                pausedForBackground = false
                startScanNow("background scan enabled")
            } else if (!backgroundScanEnabled && !t.isForeground) {
                pauseForBackground()
            }
        }

        private fun onAppStateChanged(foreground: Boolean, usable: Boolean) {
            if (closed) return
            CommonLog.i(TAG, "app foreground=$foreground usable=$usable bg=$backgroundScanEnabled")
            when {
                !foreground && !backgroundScanEnabled -> pauseForBackground()
                usable -> {
                    val wasPaused = pausedForBackground
                    pausedForBackground = false
                    if (wasPaused) startScanNow("foreground")
                    else { stopScanNow(); post(RESTART_GAP_MS) { startScanNow("foreground restart") } }
                }
            }
        }

        private fun pauseForBackground() {
            if (pausedForBackground) return
            pausedForBackground = true
            pending?.let { main.removeCallbacks(it) }
            pending = null
            stopScanNow()
            window.clear()
            CommonLog.i(TAG, "scan paused: background")
        }

        // ---- OS 콜백 (main) ----

        val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (closed) return
                val rec = result.scanRecord ?: return
                val uuids = ArrayList<String>(4)
                rec.serviceUuids?.forEach { uuids.add(it.uuid.toString()) }
                rec.serviceData?.keys?.forEach { uuids.add(it.uuid.toString()) }
                val ad = Advertisement(rec.deviceName, uuids, rec.getManufacturerSpecificData(0x004C))
                val name = filter.wardName(ad) ?: return
                window.add(name, result.rssi, result.timestampNanos)
                if (_state.value is RfdState.Interrupted && (_state.value as RfdState.Interrupted).error is RfdError.ScanFailed) {
                    setState(this@Session, RfdState.Running)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                if (closed) return
                CommonLog.w(TAG, "onScanFailed $errorCode")
                when (errorCode) {
                    SCAN_FAILED_ALREADY_STARTED -> Unit
                    SCAN_FAILED_FEATURE_UNSUPPORTED -> {
                        scanning = false
                        lastFailureAt = SystemClock.elapsedRealtime()
                        setState(this@Session, RfdState.Interrupted(RfdError.BluetoothUnsupported))
                    }
                    else -> {
                        scanning = false
                        lastFailureAt = SystemClock.elapsedRealtime()
                        setState(this@Session, RfdState.Interrupted(RfdError.ScanFailed(errorCode)))
                        scheduleRetry()
                    }
                }
            }
        }

        val btReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (closed) return
                when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                    BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                        pending?.let { main.removeCallbacks(it) }
                        pending = null
                        scanning = false
                        scanner = null
                        window.clear()
                        setState(this@Session, RfdState.Interrupted(RfdError.BluetoothOff))
                    }
                    BluetoothAdapter.STATE_ON -> post(RESTART_GAP_MS) { startScanNow("bluetooth on") }
                }
            }
        }
    }

    // ---- main 스레드 도우미 ----

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private suspend fun awaitOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) { block(); return }
        suspendCancellableCoroutine { cont ->
            main.post {
                try { block() } finally { if (cont.isActive) cont.resume(Unit) }
            }
        }
    }

    companion object {
        private val scanSettings: ScanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setReportDelay(0)
            .build()

        /** core platform/android-ble.md §2 하드웨어 필터. */
        private fun scanFilters(config: RfdConfig): List<ScanFilter> {
            val uuid = runCatching { ParcelUuid.fromString(config.wardServiceUuid) }.getOrNull()
            val ward = uuid?.let { ScanFilter.Builder().setServiceUuid(it).build() }
            val ibeacon = ScanFilter.Builder()
                .setManufacturerData(0x004C, byteArrayOf(0x02, 0x15), byteArrayOf(0xFF.toByte(), 0xFF.toByte()))
                .build()
            return when (config.scanMode) {
                ScanMode.WARD_ALL -> listOfNotNull(ward, ibeacon)
                ScanMode.ONLY_WARD -> listOfNotNull(ward)
                else -> emptyList()
            }
        }
    }
}
