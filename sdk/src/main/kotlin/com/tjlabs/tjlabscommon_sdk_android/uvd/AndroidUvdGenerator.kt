package com.tjlabs.tjlabscommon_sdk_android.uvd

import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import com.tjlabs.tjlabscommon_sdk_android.CommonLog
import com.tjlabs.tjlabscommon_sdk_android.MagBias
import com.tjlabs.tjlabscommon_sdk_android.PressureSource
import com.tjlabs.tjlabscommon_sdk_android.SensorKind
import com.tjlabs.tjlabscommon_sdk_android.SensorSample
import com.tjlabs.tjlabscommon_sdk_android.UserMode
import com.tjlabs.tjlabscommon_sdk_android.UserVelocity
import com.tjlabs.tjlabscommon_sdk_android.UvdConfig
import com.tjlabs.tjlabscommon_sdk_android.UvdError
import com.tjlabs.tjlabscommon_sdk_android.UvdGenerator
import com.tjlabs.tjlabscommon_sdk_android.UvdState
import com.tjlabs.tjlabscommon_sdk_android.VehicleStop
import com.tjlabs.tjlabscommon_sdk_android.record.FileMeasurementRecorder
import com.tjlabs.tjlabscommon_sdk_android.tap.LegacySensorLine
import com.tjlabs.tjlabscommon_sdk_android.tap.MeasurementTap
import com.tjlabs.tjlabscommon_sdk_android.uvd.common.AttitudeSource
import com.tjlabs.tjlabscommon_sdk_android.uvd.vehicle.VehicleSpeedModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

private const val TAG = "UvdGenerator"
private const val TICK_MS = 25L // 40 Hz

/** SDK 에 넣은 차량 속도 모델 ([C-Common-88]). 불변이라 프로세스에 하나. */
internal object VehicleModel {
    val model: VehicleSpeedModel by lazy { VehicleSpeedModel.loadDefault() }
}

/**
 * Android UVD 생성기 (design.md "UvdGenerator", platform.md "UvdGenerator").
 * 센서 이벤트는 전용 HandlerThread 로 받아 최신값만 들고, 틱(인스턴스 전용 스레드, 25 ms 고정 주기)이 복사본을 읽는다.
 */
internal class AndroidUvdGenerator(
    private val app: Application,
    private val legacyHeader: () -> LegacySensorLine.HeaderInfo,
) : UvdGenerator {
    private val sensorManager by lazy { app.getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    private val lock = Any()

    private val _uvd = MutableSharedFlow<UserVelocity>(replay = 0, extraBufferCapacity = Int.MAX_VALUE)
    private val _stop = MutableSharedFlow<VehicleStop>(replay = 0, extraBufferCapacity = Int.MAX_VALUE)
    private val _state = MutableStateFlow(UvdState.IDLE)
    override val uvd: Flow<UserVelocity> = _uvd.asSharedFlow()
    override val vehicleStop: Flow<VehicleStop> = _stop.asSharedFlow()
    override val state: StateFlow<UvdState> = _state.asStateFlow()

    @Volatile override var tap: MeasurementTap? = null

    private var run: Run? = null

    override val pressureSource: PressureSource = PressureSource {
        val r = synchronized(lock) { run }
        if (r == null || !r.realtime || _state.value != UvdState.RUNNING) 0.0 else r.latestPressure()
    }

    override fun checkAvailability() {
        val missing = ArrayList<SensorKind>()
        if (sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) == null) missing.add(SensorKind.ACCELEROMETER)
        if (sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) == null) missing.add(SensorKind.GYROSCOPE)
        if (sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED) == null) missing.add(SensorKind.MAGNETOMETER)
        if (sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) == null) missing.add(SensorKind.ATTITUDE)
        if (missing.isNotEmpty()) throw UvdError.SensorUnavailable(missing)
    }

    override fun start(config: UvdConfig) {
        synchronized(lock) {
            if (_state.value != UvdState.IDLE) return
            checkAvailability()
            val bias = MagBiasStore.load(app) // [C-Common-83]
            val engine = UvdEngine(VehicleModel.model, bias, config.mode)
            (config.recorder as? FileMeasurementRecorder)?.setSensorHeader(bias ?: MagBias.ZERO, VehicleModel.model.version)
            val r = Run(engine, config, realtime = true)
            run = r
            _state.value = UvdState.RUNNING
            r.startRealtime()
        }
    }

    override fun startUvdReplay(uvds: List<UserVelocity>, stops: List<VehicleStop>, originTime: Long) {
        synchronized(lock) {
            if (_state.value != UvdState.IDLE) return
            if (uvds.isEmpty() && stops.isEmpty()) return
            // 같은 시각이면 UVD 먼저
            val items: List<Pair<Long, Any>> = (uvds.map { it.mobileTime to it as Any } + stops.map { it.mobileTime to it as Any })
                .sortedWith(compareBy<Pair<Long, Any>> { it.first }.thenBy { if (it.second is UserVelocity) 0 else 1 })
            val r = Run(null, null, realtime = false)
            run = r
            _state.value = UvdState.REPLAYING
            r.chain(items, { it.first }, originTime) { (_, v) -> // [C-Common-80], [C-Common-81]
                when (v) {
                    is UserVelocity -> emitUvd(r, v)
                    is VehicleStop -> emitStop(r, v)
                }
            }
        }
    }

    override fun startSensorReplay(samples: List<SensorSample>, config: UvdConfig, bias: MagBias?, originTime: Long) {
        synchronized(lock) {
            if (_state.value != UvdState.IDLE) return
            if (samples.isEmpty()) return
            val engine = UvdEngine(VehicleModel.model, bias, config.mode) // [C-Common-87] 저장소를 쓰지 않는다
            val r = Run(engine, config, realtime = false)
            run = r
            _state.value = UvdState.REPLAYING
            r.chain(samples, { it.mobileTime }, originTime) { s -> // [C-Common-88]~[C-Common-90]: 넣은 때 바로 낸다
                val out = synchronized(r) { engine.onTick(s) } ?: return@chain
                out.uvd?.let { emitUvd(r, it) }
                out.stop?.let { emitStop(r, it) }
            }
        }
    }

    override fun stop() {
        val r = synchronized(lock) {
            val r = run ?: return
            run = null
            r.closed = true
            _state.value = UvdState.IDLE
            r
        }
        r.shutdown()
        if (r.realtime && r.engine != null) {
            val bias = synchronized(r) { r.engine.bias }
            MagBiasStore.save(app, bias) // [C-Common-85]
        }
    }

    override fun setMode(mode: UserMode) {
        synchronized(lock) { run?.engine?.setMode(mode) }
    }

    private fun emitUvd(r: Run, u: UserVelocity) {
        synchronized(lock) {
            if (r.closed || run !== r) return
            _uvd.tryEmit(u)
        }
        if (r.realtime) r.config?.recorder?.recordUvd(u)
        runCatching { tap?.onUvd(u) }
    }

    private fun emitStop(r: Run, s: VehicleStop) {
        synchronized(lock) {
            if (r.closed || run !== r) return
            _stop.tryEmit(s)
        }
    }

    private fun finishReplay(r: Run) {
        synchronized(lock) {
            if (run !== r) return
            run = null
            r.closed = true
            _state.value = UvdState.IDLE
        }
        r.executor.shutdown()
    }

    // ---- 실행 한 번 ----

    private inner class Run(val engine: UvdEngine?, val config: UvdConfig?, val realtime: Boolean) : SensorEventListener {
        @Volatile var closed = false
        val executor: ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "tjcommon-uvd").apply { isDaemon = true } }
        private var sensorThread: HandlerThread? = null

        private val rawLock = Any()
        private val raw = LegacySensorLine.Raw()
        private var grvArrived = false
        private var tapOn = false

        fun latestPressure(): Double = synchronized(rawLock) { raw.pressure.toDouble() }

        fun startRealtime() {
            val t = tap
            tapOn = t != null
            if (t != null) runCatching { t.onSensorLine(LegacySensorLine.header(legacyHeader(), t.sensorHeaderExtras())) }
            val th = HandlerThread("tjcommon-sensor").also { it.start() }
            sensorThread = th
            val h = Handler(th.looper)
            val types = mutableListOf(
                Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED,
                Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_PRESSURE,
            )
            if (tapOn) types.add(Sensor.TYPE_ROTATION_VECTOR) // 2.0 형식의 rot_vector 칸
            for (type in types) {
                sensorManager.getDefaultSensor(type)?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME, h) }
            }
            executor.scheduleAtFixedRate({ tick() }, 0, TICK_MS, TimeUnit.MILLISECONDS)
        }

        override fun onSensorChanged(event: SensorEvent) {
            synchronized(rawLock) {
                when (event.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> copy(event.values, raw.acc)
                    Sensor.TYPE_GYROSCOPE -> copy(event.values, raw.gyro)
                    Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> copy(event.values, raw.magRaw)
                    Sensor.TYPE_GAME_ROTATION_VECTOR -> { copy(event.values, raw.gameVector); grvArrived = true }
                    Sensor.TYPE_ROTATION_VECTOR -> copy(event.values, raw.rotVector)
                    Sensor.TYPE_PRESSURE -> if (event.values.isNotEmpty()) raw.pressure = event.values[0]
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

        private fun copy(src: FloatArray, dst: FloatArray) = System.arraycopy(src, 0, dst, 0, minOf(src.size, dst.size))

        private fun tick() {
            if (closed) return
            try {
                val t = System.currentTimeMillis()
                val c = LegacySensorLine.Raw()
                val grv: Boolean
                synchronized(rawLock) {
                    copy(raw.acc, c.acc); copy(raw.gyro, c.gyro); copy(raw.magRaw, c.magRaw)
                    copy(raw.gameVector, c.gameVector); copy(raw.rotVector, c.rotVector); c.pressure = raw.pressure
                    grv = grvArrived
                }
                val att = if (grv) AttitudeSource.fromGameRotationVector(DoubleArray(4) { c.gameVector[it].toDouble() })
                else doubleArrayOf(Double.NaN, Double.NaN)
                val s = SensorSample(
                    mobileTime = t,
                    acc = c.acc.map { it.toDouble() },
                    gyro = c.gyro.map { it.toDouble() },
                    mag = c.magRaw.map { it.toDouble() },
                    roll = att[0],
                    pitch = att[1],
                    pressure = c.pressure.toDouble(),
                )
                config?.recorder?.recordSensor(s)
                if (tapOn) runCatching { tap?.onSensorLine(LegacySensorLine.sample(t, c)) }
                val out = synchronized(this) { engine!!.onTick(s) } ?: return
                out.uvd?.let { emitUvd(this, it) }
                out.stop?.let { emitStop(this, it) }
            } catch (e: Throwable) {
                CommonLog.e(TAG, "tick", e)
            }
        }

        /** 기록된 시각 간격대로 하나씩. 첫 값은 바로. */
        /** 값마다 재생을 시작한 순간 + (`timeOf − originTime`) 에 낸다. 지난 값은 바로, 순서는 그대로. 간격을 앞 값 기준으로 이어 재지 않아 오차가 쌓이지 않는다. */
        fun <T> chain(items: List<T>, timeOf: (T) -> Long, originTime: Long, emit: (T) -> Unit) {
            val start = android.os.SystemClock.elapsedRealtime()
            fun step(i: Int) {
                if (closed) return
                try { emit(items[i]) } catch (e: Throwable) { CommonLog.e(TAG, "replay", e) }
                if (i == items.lastIndex) { finishReplay(this); return }
                val due = start + (timeOf(items[i + 1]) - originTime)
                val wait = (due - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)
                executor.schedule({ step(i + 1) }, wait, TimeUnit.MILLISECONDS)
            }
            val first = (timeOf(items[0]) - originTime).coerceAtLeast(0)
            executor.schedule({ step(0) }, first, TimeUnit.MILLISECONDS)
        }

        fun shutdown() {
            executor.shutdownNow()
            if (realtime) {
                runCatching { sensorManager.unregisterListener(this) }
                sensorThread?.quitSafely()
                sensorThread = null
            }
        }
    }
}
