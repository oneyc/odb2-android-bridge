package com.oneyc.obdbridge.telemetry

import com.oneyc.obdbridge.core.Clock
import com.oneyc.obdbridge.core.SystemClock
import com.oneyc.obdbridge.gps.LocationProvider
import com.oneyc.obdbridge.gps.LocationReading
import com.oneyc.obdbridge.obd.Frame
import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.obd.Pid
import com.oneyc.obdbridge.obd.PidReading
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * TelemetryEngine — Normalize readings into [TelemetryFrame], assign frameId + timestampUtcMs,
 * and fuse GPS from [LocationProvider].
 *
 * One [TelemetryFrame] is produced per polling cycle: raw per-PID [Frame]s are ingested into
 * the latest-reading cache and the fused frame is built from that snapshot.
 */
class TelemetryEngine(
    private val obdDataSource: ObdDataSource,
    private val locationProvider: LocationProvider,
    private val clock: Clock = SystemClock,
    /** GPS readings older than this are dropped (plan §6: 30 s). */
    private val maxGpsAgeMs: Long = 30_000L,
    /** GPS readings less accurate than this are dropped (plan §14: default 50 m). */
    private val gpsAccuracyThresholdM: Float = 50f
) {
    private val latestReadings = ConcurrentHashMap<Pid, PidReading>()

    @Volatile
    var latestFrame: TelemetryFrame? = null
        private set

    @Volatile
    var sessionId: UUID
        private set

    init {
        sessionId = UUID.randomUUID()
    }

    /**
     * Rotate to a new session. Pass the trip's session id so telemetry and trip agree.
     */
    fun startSession(newSessionId: UUID = UUID.randomUUID()) {
        sessionId = newSessionId
        latestReadings.clear()
        latestFrame = null
    }

    /** Feed a raw per-PID reading into the latest-reading cache. */
    fun ingest(frame: Frame) {
        latestReadings[frame.pid] = PidReading(
            pid = frame.pid,
            value = frame.value,
            rawResponse = frame.rawResponse,
            timestampMs = frame.timestampMs
        )
    }

    /**
     * Start polling. Emits exactly one fused [TelemetryFrame] per [pollingIntervalMs]
     * cycle, regardless of how many PIDs are reported in that cycle.
     */
    fun startPolling(pollingIntervalMs: Long): Flowable<TelemetryFrame> {
        return obdDataSource.startPolling(pollingIntervalMs)
            .doOnNext { ingest(it) }
            .throttleLast(pollingIntervalMs, TimeUnit.MILLISECONDS)
            .map { buildFrame() }
            .doOnNext { latestFrame = it }
            .subscribeOn(Schedulers.io())
    }

    fun stopPolling(): Completable = obdDataSource.stopPolling()

    fun pollSingleFrame(): Single<TelemetryFrame> = Single.fromCallable { buildFrame() }

    private fun isGpsStale(reading: LocationReading?, now: Long): Boolean {
        if (reading == null) return true
        return (now - reading.timestampUtcMs) > maxGpsAgeMs ||
            reading.accuracyM > gpsAccuracyThresholdM
    }

    private fun buildFrame(): TelemetryFrame {
        val now = clock.nowUtcMs()
        val gps = locationProvider.lastKnownLocation
        val gpsValid = !isGpsStale(gps, now)

        return TelemetryFrame(
            frameId = UUID.randomUUID(),
            sessionId = sessionId,
            timestampUtcMs = now,
            rpm = latestReadings[Pid.RPM]?.value,
            speedKph = latestReadings[Pid.SPEED]?.value,
            coolantTempC = latestReadings[Pid.COOLANT_TEMP]?.value,
            throttlePosPct = latestReadings[Pid.THROTTLE_POS]?.value,
            latitude = if (gpsValid) gps?.latitude else null,
            longitude = if (gpsValid) gps?.longitude else null,
            gpsAccuracyM = if (gpsValid) gps?.accuracyM else null,
            gpsTimestampUtcMs = if (gpsValid) gps?.timestampUtcMs else null,
            valuesJson = latestReadings.entries.associate { it.key.name to it.value.rawResponse }
        )
    }
}
