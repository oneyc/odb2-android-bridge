package com.oneyc.obdbridge.telemetry

import com.oneyc.obdbridge.di.FakeClock
import com.oneyc.obdbridge.gps.LocationProvider
import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.obd.Pid
import com.oneyc.obdbridge.obd.PidReading
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.schedulers.Schedulers
import java.util.UUID

/**
 * TelemetryEngine — Normalize readings into TelemetryFrame, assign frameId + timestampUtcMs,
 * fuse GPS from LocationProvider.
 *
 * Accepts a clock for deterministic testing (defaults to system clock in production).
 */
class TelemetryEngine(
    private val obdDataSource: ObdDataSource,
    private val locationProvider: LocationProvider,
    private val clock: Clock = SystemClock
) {

    interface Clock {
        fun nowUtcMs(): Long
    }

    object SystemClock : Clock {
        override fun nowUtcMs(): Long = System.currentTimeMillis()
    }

    // GPS freshness rules from the plan
    private val maxGpsAgeMs = 30_000L
    private val maxGpsAccuracyM = 100f

    private val disposables = CompositeDisposable()
    private val latestReadings = mutableMapOf<Pid, PidReading>()

    var latestFrame: TelemetryFrame?
        private set

    var sessionId: UUID
        private set = UUID.randomUUID()

    fun startSession() {
        sessionId = UUID.randomUUID()
        latestReadings.clear()
        latestFrame = null
    }

    fun startPolling(pollingIntervalMs: Long): Flowable<TelemetryFrame> {
        return obdDataSource.startPolling(pollingIntervalMs)
            .doOnNext { frame ->
                latestReadings[frame.pid] = PidReading(
                    pid = frame.pid,
                    value = frame.value,
                    rawResponse = frame.rawResponse,
                    timestampMs = frame.timestampMs
                )
            }
            .flatMap { _ ->
                buildFrame().toFlowable()
            }
            .doOnNext { telemetryFrame ->
                latestFrame = telemetryFrame
            }
            .subscribeOn(Schedulers.io())
    }

    fun stopPolling(): Completable {
        disposables.clear()
        return obdDataSource.stopPolling()
    }

    fun pollSingleFrame(): Single<TelemetryFrame> = buildFrame()

    /**
     * Reject GPS readings older than 30s or with accuracy > 100m (per plan §6).
     */
    private fun isGpsStale(reading: com.oneyc.obdbridge.gps.LocationReading?, now: Long): Boolean {
        if (reading == null) return true
        return (now - reading.timestampUtcMs) > maxGpsAgeMs || reading.accuracyM > maxGpsAccuracyM
    }

    private fun buildFrame(): Single<TelemetryFrame> = Single.fromCallable {
        val now = clock.nowUtcMs()
        val gps = locationProvider.lastKnownLocation

        TelemetryFrame(
            frameId = UUID.randomUUID(),
            sessionId = sessionId,
            timestampUtcMs = now,
            rpm = latestReadings[Pid.RPM]?.value,
            speedKph = latestReadings[Pid.SPEED]?.value,
            coolantTempC = latestReadings[Pid.COOLANT_TEMP]?.value,
            throttlePosPct = latestReadings[Pid.THROTTLE_POS]?.value,
            latitude = if (!isGpsStale(gps, now)) gps?.latitude else null,
            longitude = if (!isGpsStale(gps, now)) gps?.longitude else null,
            gpsAccuracyM = if (!isGpsStale(gps, now)) gps?.accuracyM else null,
            gpsTimestampUtcMs = if (!isGpsStale(gps, now)) gps?.timestampUtcMs else null,
            valuesJson = latestReadings.mapValues { it.value.rawResponse }
        )
    }

    fun dispose() {
        disposables.dispose()
    }
}
