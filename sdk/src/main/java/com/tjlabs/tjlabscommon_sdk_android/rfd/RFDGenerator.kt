package com.tjlabs.tjlabscommon_sdk_android.rfd
import android.app.Application
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import com.tjlabs.tjlabscommon_sdk_android.simulation.JupiterDataFunctions
import com.tjlabs.tjlabscommon_sdk_android.simulation.JupiterDataFunctions.bleMutableList
import com.tjlabs.tjlabscommon_sdk_android.simulation.JupiterDataFunctions.bleSimulationIndex
import com.tjlabs.tjlabscommon_sdk_android.simulation.JupiterDataFunctions.loadRfdJsonData
import com.tjlabs.tjlabscommon_sdk_android.simulation.JupiterDataFunctions.parseStringToMap
import com.tjlabs.tjlabscommon_sdk_android.simulation.JupiterDataFunctions.saveRfdResultAsJson
import com.tjlabs.tjlabscommon_sdk_android.TJLabsErrorCodeManager
import com.tjlabs.tjlabscommon_sdk_android.utils.TJLabsCommonLog
import com.tjlabs.tjlabscommon_sdk_android.utils.TJLabsUtilFunctions
import java.util.Timer
import java.util.TimerTask

const val BLE_RESTART_INTERVAL = 5 * 60 * 1000L // 5분
private const val TAG = "RFDGenerator"
private const val SCAN_RESTART_GAP_MILLIS = 500L

class RFDGenerator(private val application: Application, val userId : String = "") {
    interface RFDCallback {
        fun onRfdResult(rfd: ReceivedForce)

        fun onRfdError(code : Int, msg : String)

        fun onRfdEmptyMillis(time : Long)
    }

    private var tjLabsBluetoothManager: TJLabsBluetoothManager = TJLabsBluetoothManager(application)
    private var bleScanInfoSet = mutableSetOf<BLEScanInfo>()
    private var rfdGenerationTimeMillis = 0L
    private var rfdTimer: Timer? = null
    private var isBackGround = false
    private val simulationHandler = Handler(Looper.getMainLooper())
    private var simulationRunnable: Runnable? = null
    private val rfdIntervalMillis = 500L
    private val bleScanWindowTimeMillis = 1000L

    // 백그라운드 스캔 정책 (1.0.34) — 상태는 main 스레드에서 바꾸고, 5 분 재시작 타이머(Timer 스레드)는 읽기만 한다.
    @Volatile private var backgroundScanEnabled = false
    /** generateRfd 로 실제 BLE 스캔을 돌리는 중인지 (시뮬레이션 제외) */
    @Volatile private var isBleScanSession = false
    /** 백그라운드라 스캔을 멈춰 둔 상태 — 결과를 받을 수 있게 되면(포그라운드 · 잠금 해제) 다시 시작 */
    @Volatile private var isScanPausedForBackground = false
    private var foregroundTracker: AppForegroundTracker? = null
    private val scanStartThrottle = ScanStartThrottle()
    private var pendingScanStart: Runnable? = null

    init {
        setSeiScanSpec()
        setScanMode(ScanMode.WARD_ALL_SCAN)
    }

    fun setSeiScanSpec(
        beaconNamePrefix: String = TJLabsBluetoothManager.DEFAULT_SEI_BEACON_NAME_PREFIX
    ) {
        tjLabsBluetoothManager.setSeiScanSpec(beaconNamePrefix)
    }

    fun setWardScanSpec(serviceUuid: String? = TJLabsBluetoothManager.TJLABS_WARD_UUID) {
        tjLabsBluetoothManager.setWardScanSpec(serviceUuid)
    }

    fun setWardSeiScanSpec(
        wardServiceUuid: String? = TJLabsBluetoothManager.TJLABS_WARD_UUID,
        seiBeaconNamePrefix: String = TJLabsBluetoothManager.DEFAULT_SEI_BEACON_NAME_PREFIX
    ) {
        tjLabsBluetoothManager.setWardSeiScanSpec(
            wardServiceUuid = wardServiceUuid,
            seiBeaconNamePrefix = seiBeaconNamePrefix
        )
    }

    fun configureWardSeiScan(
        wardServiceUuid: String? = TJLabsBluetoothManager.TJLABS_WARD_UUID,
        seiBeaconNamePrefix: String = TJLabsBluetoothManager.DEFAULT_SEI_BEACON_NAME_PREFIX
    ) {
        setWardSeiScanSpec(
            wardServiceUuid = wardServiceUuid,
            seiBeaconNamePrefix = seiBeaconNamePrefix
        )
        setScanMode(ScanMode.WARD_SEI_SCAN)
    }

    fun setWardNameSpec(
        nameKeyword: String = TJLabsBluetoothManager.DEFAULT_WARD_NAME_KEYWORD
    ) {
        tjLabsBluetoothManager.setWardNameSpec(nameKeyword)
    }

    fun setScanMode(scanMode: ScanMode) {
        tjLabsBluetoothManager.setScanMode(scanMode)
        val scanFilters = when (scanMode) {
            ScanMode.NO_FILTER_SCAN -> listOf()
            ScanMode.ONLY_WARD_SCAN -> listOf(
                ScanFilter.Builder()
                    .setServiceUuid(ParcelUuid.fromString(TJLabsBluetoothManager.TJLABS_WARD_UUID))
                    .build()
            )
            ScanMode.ONLY_SEI_SCAN -> listOf()
            ScanMode.WARD_SEI_SCAN -> listOf()
            ScanMode.ONLY_IBEACON_SCAN -> listOf()
            ScanMode.WARD_ALL_SCAN -> listOf(
                ScanFilter.Builder()
                    .setServiceUuid(ParcelUuid.fromString(TJLabsBluetoothManager.TJLABS_WARD_UUID))
                    .build(),
                ScanFilter.Builder()
                    .setManufacturerData(
                        0x004C,
                        byteArrayOf(0x02, 0x15),
                        byteArrayOf(0xFF.toByte(), 0xFF.toByte())
                    )
                    .build()
            )
        }
        tjLabsBluetoothManager.setScanFilters(scanFilters)
    }

    fun checkIsAvailableRfd(callback: RFDCallback, completion : (Boolean, String) -> Unit) {
        if (rfdTimer != null) {
            rfdTimer?.cancel()
            rfdTimer = null
            callback.onRfdError(RFDErrorCode.DUPLICATE_SCAN_START, "duplicate scan start error")
        }

        val (isCheckBleAvailable, msgCheckBleAvailable) = tjLabsBluetoothManager.checkBleAvailable()
        val (isCheckBlePermission, msgCheckBlePermission) = tjLabsBluetoothManager.checkPermissions()
        val (isCheckBleActivation, msgCheckBleActivation) = tjLabsBluetoothManager.checkBleActivation()

        if (!isCheckBleAvailable) {
            completion(false, msgCheckBleAvailable)
            callback.onRfdError(RFDErrorCode.BLUETOOTH_NOT_SUPPORTED, msgCheckBleAvailable)
        }

        if (!isCheckBlePermission) {
            completion(false, msgCheckBlePermission)
            callback.onRfdError(RFDErrorCode.PERMISSION_DENIED, msgCheckBlePermission)
            return
        }

        if (!isCheckBleActivation) {
            completion(false, msgCheckBleActivation)
            callback.onRfdError(RFDErrorCode.BLUETOOTH_DISABLED, msgCheckBleActivation)
            return
        }

        completion(true, "RFD check passed. All conditions met.")
    }

    fun isBleScanAvailable() : Boolean {
        val (isCheckBleAvailable, _) = tjLabsBluetoothManager.checkBleAvailable()
        val (isCheckBlePermission, _) = tjLabsBluetoothManager.checkPermissions()
        val (isCheckBleActivation, _) = tjLabsBluetoothManager.checkBleActivation()

        //하나라도 만족하지않으면 false
        return isCheckBleAvailable && isCheckBlePermission && isCheckBleActivation
    }

    /**
     * BLE 스캔 준비 상태 종합 진단. startService 호출 전 pre-check 또는 실패 후 원인 분석에 사용.
     * `neverForLocation` flag + Location 미승인 mismatch 등 특수 케이스를 사람이 이해할 수 있는
     * remediation 문구로 표면화한다. 자세한 내용은 [PermissionDiagnostic.diagnoseBleScanReadiness] 참고.
     */
    fun diagnoseBleScanReadiness(): BleScanReadinessReport {
        return PermissionDiagnostic.diagnoseBleScanReadiness(application)
    }

    fun setIsBackground(flag: Boolean) {
        isBackGround = flag
    }

    /**
     * 앱이 백그라운드일 때(화면 꺼짐 · 다른 앱 · 홈) BLE 스캔을 계속할지. **기본 false — 백그라운드에서는 스캔을 멈춘다.**
     *
     * - false (기본): 백그라운드로 가면 스캔을 멈추고, 포그라운드 · 잠금 해제로 돌아오면 바로 다시 시작한다.
     *   멈춘 동안 RFD 는 빈 값으로 계속 나온다 (`onRfdEmptyMillis` 증가).
     * - true: 백그라운드에서도 스캔을 계속한다. 백그라운드에서 결과를 정상적으로 받으려면 앱이 **포그라운드 서비스**
     *   (connectedDevice · location 등) 로 실행돼야 한다 — 없으면 OS 가 스캔을 저전력으로 낮추거나 결과를 보내지 않는다.
     *   삼성 기기에서는 화면 꺼짐 동안 받은 스캔 결과가 시간당 800 건(8 시간 평균 480 건)을 넘으면 디바이스 케어가
     *   「배터리 사용량 줄이기」 알림을 띄울 수 있다 — Bluetooth 모듈 AppCurrentConsumptionStats 판정, sdhms 이상 유형 1022.
     *   화면을 끈 직후 몇 분의 결과만으로도 넘는다 (실측 소모는 작음, 2026-12 s26 재현).
     *
     * 두 경우 모두 포그라운드 복귀 때 스캔을 다시 시작한다 (백그라운드에서 시작 · 저전력으로 낮춰진 스캔을 정상 스캔으로).
     * 실행 중 바꾸면 바로 적용된다. main 스레드 밖에서 불러도 된다.
     */
    fun setBackgroundScanEnabled(enabled: Boolean) {
        runOnMain {
            if (backgroundScanEnabled == enabled) return@runOnMain
            backgroundScanEnabled = enabled
            TJLabsCommonLog.i(TAG, "background scan ${if (enabled) "enabled" else "disabled"}")
            val tracker = foregroundTracker ?: return@runOnMain
            if (!isBleScanSession) return@runOnMain
            if (enabled && isScanPausedForBackground) {
                // 백그라운드에서도 스캔하기로 — 지금 다시 시작 (결과는 포그라운드 서비스가 있을 때만)
                resumeScan("background scan enabled")
            } else if (!enabled && !tracker.isForeground) {
                pauseScanForBackground()
            }
        }
    }

    fun isBackgroundScanEnabled(): Boolean = backgroundScanEnabled

    fun generateRfd(
        minRssiThreshold : Int = -100,
        maxRssiThreshold : Int = -40,
        getPressure: () -> Float = {0f},
        isSaveData : Boolean = false,
        callback: RFDCallback
    ) {

        rfdGenerationTimeMillis = System.currentTimeMillis()
        val timer = Timer()
        rfdTimer = timer


        //bleManager 에서 scan 결과가 나옴.
        tjLabsBluetoothManager.getBleScanResult(object :
            TJLabsBluetoothManager.ScanResultListener {
            override fun onScanBleSetResultOrNull(bleScanInfoSet: MutableSet<BLEScanInfo>) {
                this@RFDGenerator.bleScanInfoSet = bleScanInfoSet
            }
        })

        tjLabsBluetoothManager.setBleScanInfoSetTimeLimitNanos(TJLabsUtilFunctions.millis2nanos(bleScanWindowTimeMillis))
        tjLabsBluetoothManager.setMinRssiThreshold(minRssiThreshold)
        tjLabsBluetoothManager.setMaxRssiThreshold(maxRssiThreshold)

        isBleScanSession = true
        isScanPausedForBackground = false
        if (isBleScanAvailable()) {
            if (!backgroundScanEnabled && !isAppForegroundNow()) {
                // 백그라운드에서 시작 — 스캔은 포그라운드 복귀 때 (스캔 결과 콜백 · RFD 타이머는 그대로 돈다)
                isScanPausedForBackground = true
                TJLabsCommonLog.i(TAG, "generateRfd in background: BLE scan paused until foreground")
            } else {
                scanStartThrottle.recordStart(SystemClock.elapsedRealtime())
                val (isStartSuccess, startMessage) = tjLabsBluetoothManager.startScan()
                if (!isStartSuccess) {
                    callback.onRfdError(RFDErrorCode.PERMISSION_DENIED, startMessage)
                }
            }
        } else {
            tjLabsBluetoothManager.stopScan()
            this@RFDGenerator.bleScanInfoSet.clear()
            callback.onRfdError(
                RFDErrorCode.PERMISSION_DENIED,
                "BLE scan is unavailable. Check Bluetooth state and required permissions."
            )
        }

        //bleManager 에서 scan 결과가 나온 것을 0.5초마다 평균하여 콜백함..
        timer.schedule(object : TimerTask() {
            override fun run() {
                val currentBleScanInfoSet = this@RFDGenerator.bleScanInfoSet
                val averageBleMap =  TJLabsBluetoothFunctions.averageBleScanInfoSet(currentBleScanInfoSet)
                val rfdResult = ReceivedForce(
                    userId,
                    System.currentTimeMillis() - (bleScanWindowTimeMillis / 2),
                    averageBleMap,
                    getPressure()
                )
                callback.onRfdResult(rfdResult) // 결과 리턴

                if (averageBleMap.isEmpty()) {
                    callback.onRfdEmptyMillis(System.currentTimeMillis() - rfdGenerationTimeMillis)
                } else{
                    rfdGenerationTimeMillis = System.currentTimeMillis()
                    callback.onRfdEmptyMillis(0)
                }

                saveRfdResultAsJson(
                    app = application,
                    saveFlag = isSaveData,
                    isBackGround = isBackGround,
                    rfd = rfdResult
                )
            }
        }, 0, rfdIntervalMillis)

        //BLE_RESTART_INTERVAL 마다 동작하는 타이머
        //ble manager를 재시작한다.
        timer.schedule(object : TimerTask() {
            override fun run() {
                // 백그라운드라 멈춰 둔 스캔은 다시 켜지 않는다 (포그라운드 복귀 때 시작)
                if (isScanPausedForBackground) return
                tjLabsBluetoothManager.stopScan(restart = true)
                //이용 불가인 경우 다음 타이머 동작 시 다시 체크 후 시작됨.
                if (isBleScanAvailable()) {
                    scanStartThrottle.recordStart(SystemClock.elapsedRealtime())
                    tjLabsBluetoothManager.startScan()
                }
            }
        }, BLE_RESTART_INTERVAL, BLE_RESTART_INTERVAL)

        runOnMain { startForegroundTracking() }
    }

    // ---- 백그라운드 스캔 정책 (main 스레드) ----

    private fun startForegroundTracking() {
        if (!isBleScanSession) return
        foregroundTracker?.unregister()
        foregroundTracker = AppForegroundTracker(application) { foreground, usable ->
            onAppStateChanged(foreground, usable)
        }.also { it.register() }
        // 이미 백그라운드면 (등록 시점엔 콜백이 없으므로) 여기서 멈춘다
        if (!backgroundScanEnabled && foregroundTracker?.isForeground == false) pauseScanForBackground()
    }

    private fun stopForegroundTracking() {
        foregroundTracker?.unregister()
        foregroundTracker = null
        pendingScanStart?.let { simulationHandler.removeCallbacks(it) }
        pendingScanStart = null
    }

    private fun onAppStateChanged(foreground: Boolean, usable: Boolean) {
        if (!isBleScanSession) return
        TJLabsCommonLog.i(TAG, "app state: foreground=$foreground usable=$usable backgroundScanEnabled=$backgroundScanEnabled")
        when {
            !foreground && !backgroundScanEnabled -> pauseScanForBackground()
            // 포그라운드 복귀 (잠금 해제까지) — 멈춰 둔 스캔은 시작, 계속 돌던 스캔(백그라운드 허용)은 정상 스캔으로 다시 시작
            usable -> resumeScan(if (isScanPausedForBackground) "foreground" else "foreground restart")
        }
    }

    private fun pauseScanForBackground() {
        if (isScanPausedForBackground) return
        isScanPausedForBackground = true
        pendingScanStart?.let { simulationHandler.removeCallbacks(it) }
        pendingScanStart = null
        tjLabsBluetoothManager.stopScan(restart = true)
        bleScanInfoSet.clear()
        TJLabsCommonLog.i(TAG, "BLE scan paused: app in background (background scan disabled)")
    }

    /** 스캔을 (다시) 시작 — 이미 돌고 있으면 멈췄다가 시작한다. 30 초 5 회 스로틀에 걸리지 않게 필요하면 미룬다. */
    private fun resumeScan(reason: String) {
        pendingScanStart?.let { simulationHandler.removeCallbacks(it) }
        val wasPaused = isScanPausedForBackground
        isScanPausedForBackground = false
        if (!wasPaused) tjLabsBluetoothManager.stopScan(restart = true)
        val start = Runnable {
            pendingScanStart = null
            if (!isBleScanSession || isScanPausedForBackground) return@Runnable
            val wait = scanStartThrottle.delayBeforeStart(SystemClock.elapsedRealtime())
            if (wait > 0L) {
                TJLabsCommonLog.w(TAG, "BLE scan start ($reason) delayed ${wait}ms: startScan throttle (5 per 30 s)")
                val retry = Runnable { pendingScanStart = null; resumeScanNow(reason) }
                pendingScanStart = retry
                simulationHandler.postDelayed(retry, wait)
                return@Runnable
            }
            resumeScanNow(reason)
        }
        pendingScanStart = start
        // 멈춘 직후 바로 시작하면 스캐너 슬롯 정리가 안 될 수 있어 잠깐 둔다 (기존 재시작들과 같은 0.5 s)
        simulationHandler.postDelayed(start, if (wasPaused) 0L else SCAN_RESTART_GAP_MILLIS)
    }

    private fun resumeScanNow(reason: String) {
        if (!isBleScanSession || isScanPausedForBackground) return
        if (!isBleScanAvailable()) {
            TJLabsCommonLog.w(TAG, "BLE scan start ($reason) skipped: BLE unavailable")
            return
        }
        scanStartThrottle.recordStart(SystemClock.elapsedRealtime())
        val (ok, msg) = tjLabsBluetoothManager.startScan()
        TJLabsCommonLog.i(TAG, "BLE scan started ($reason): $msg")
        if (!ok) TJLabsCommonLog.w(TAG, "BLE scan start ($reason) failed: $msg")
    }

    private fun isAppForegroundNow(): Boolean {
        foregroundTracker?.let { return it.isForeground }
        return runCatching {
            val info = android.app.ActivityManager.RunningAppProcessInfo()
            android.app.ActivityManager.getMyMemoryState(info)
            info.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        }.getOrDefault(true)
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else simulationHandler.post(block)
    }

    fun loadRfdData(application: Application, fileName : String) : Boolean {
        return JupiterDataFunctions.loadBleData(application, fileName)
    }

    fun generateSimulationRfd(
        rfdIntervalMillis: Long = 500,
        bleScanWindowTimeMillis: Long = 1000,
        minRssiThreshold: Int = -100,
        maxRssiThreshold: Int = -40,
        getPressure: () -> Float = { 0f },
        baseFileName: String,
        isSaveData: Boolean = false,
        callback: RFDCallback
    ) {
        rfdGenerationTimeMillis = System.currentTimeMillis()

        if (JupiterDataFunctions.loadRfdData) {
            bleSimulationIndex = 0 // index 초기화

            val timer = Timer()
            rfdTimer = timer

            timer.schedule(object : TimerTask() {
                override fun run() {
                    if (bleSimulationIndex < bleMutableList.size) {
                        val index = bleSimulationIndex % bleMutableList.size
                        val element = bleMutableList[index]
                        val averageBleMap = parseStringToMap(element)
                        bleSimulationIndex++

                        val rfdResult = ReceivedForce(
                            userId,
                            System.currentTimeMillis() - (bleScanWindowTimeMillis / 2),
                            averageBleMap,
                            getPressure()
                        )
                        callback.onRfdResult(rfdResult)

                        if (averageBleMap.isEmpty()) {
                            callback.onRfdEmptyMillis(System.currentTimeMillis() - rfdGenerationTimeMillis)
                        } else {
                            rfdGenerationTimeMillis = System.currentTimeMillis()
                            callback.onRfdEmptyMillis(0)
                        }

                        saveRfdResultAsJson(
                            app = application,
                            saveFlag = isSaveData,
                            isBackGround = isBackGround,
                            rfd = rfdResult
                        )
                    } else {
                        timer.cancel()
                    }
                }
            }, 0, rfdIntervalMillis)
        } else {
            callback.onRfdError(1502, "Load BLE Simulation Data Error!")
        }
    }

    fun generateSimulationRfdFromJson(
        simulationUserId: String = userId,
        serviceStartTime: String = JupiterDataFunctions.getServiceStartTime(),
        isSaveData: Boolean = false,
        callback: RFDCallback
    ) {
        val serviceStartTimeMillis = serviceStartTime.toLongOrNull()
        if (serviceStartTimeMillis == null) {
            callback.onRfdError(1204, "Invalid serviceStartTime. It must be epoch millis.")
            return
        }
        JupiterDataFunctions.setReplayEventFileContext(simulationUserId)

        val records = loadRfdJsonData(application, simulationUserId, serviceStartTime)
        if (records.isEmpty()) {
            callback.onRfdError(1502, "Load RFD JSON Simulation Data Error!")
            return
        }

        rfdGenerationTimeMillis = System.currentTimeMillis()
        simulationRunnable?.let { simulationHandler.removeCallbacks(it) }

        var recordIndex = 0
        val playbackStartElapsed = SystemClock.elapsedRealtime()

        fun scheduleNext() {
            if (recordIndex >= records.size) {
                simulationRunnable = null
                return
            }

            val nextRecord = records[recordIndex]
            val relativeTime = (nextRecord.mobileTime + rfdIntervalMillis) - serviceStartTimeMillis
            val targetElapsed = playbackStartElapsed + relativeTime
            val delay = (targetElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

            val runnable = Runnable {
                if (recordIndex >= records.size) return@Runnable

                val record = records[recordIndex]
                recordIndex++

                val rfdResult = ReceivedForce(
                    tenant_user_name = simulationUserId,
                    mobile_time = record.mobileTime,
                    rfs = record.rfs,
                    pressure = record.pressureHpa
                )
                callback.onRfdResult(rfdResult)

                saveRfdResultAsJson(
                    app = application,
                    saveFlag = isSaveData,
                    isBackGround = isBackGround,
                    rfd = ReceivedForce(
                        tenant_user_name = simulationUserId,
                        mobile_time = System.currentTimeMillis(),
                        rfs = record.rfs,
                        pressure = record.pressureHpa
                    )
                )

                if (record.rfs.isEmpty()) {
                    callback.onRfdEmptyMillis(System.currentTimeMillis() - rfdGenerationTimeMillis)
                } else {
                    rfdGenerationTimeMillis = System.currentTimeMillis()
                    callback.onRfdEmptyMillis(0)
                }

                scheduleNext()
            }
            simulationRunnable = runnable
            simulationHandler.postDelayed(runnable, delay)
        }

        scheduleNext()
    }

    fun stopRfdGeneration() {
        isBleScanSession = false
        isScanPausedForBackground = false
        runOnMain { stopForegroundTracking() }
        rfdTimer?.cancel()
        rfdTimer = null
        simulationRunnable?.let { simulationHandler.removeCallbacks(it) }
        simulationRunnable = null
        tjLabsBluetoothManager.stopScan()
        // TODO() stopScan 리턴 활용하기
        bleScanInfoSet.clear()
    }

    fun checkRfdException(callback: RFDCallback){
        //1. RFD 발생마다 exception 이 발생하는지 체크하기?
        //2. RFD State 가 변하는 것을 감지하고 에러 체크하기?
        //3,,,
        //TODO()
        val errorCode = TJLabsErrorCodeManager.UNKNOWN.code
        val errorMsg = TJLabsErrorCodeManager.UNKNOWN.meaning
        callback.onRfdError(errorCode, errorMsg)
    }

    fun isBleAvailable(context: Context): Boolean {
        val hasBleFeature = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val bluetoothAdapter = bluetoothManager?.adapter

        return hasBleFeature && bluetoothAdapter != null && bluetoothAdapter.isEnabled
    }

}
