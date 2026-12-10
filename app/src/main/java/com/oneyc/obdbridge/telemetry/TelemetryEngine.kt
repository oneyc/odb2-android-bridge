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
import io.reactivex.rxjava3.core.Maybe
import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import org.reactivestreams.Subscription
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Default per-PID freshness, derived from plan §4: RPM/speed are refreshed every 2 Hz cycle
 * (500 ms), coolant/throttle every 5–10 cycles (2.5–5 s). Each value carries headroom over
 * its refresh period so normal jitter does not drop a healthy reading.
 */
fun defaultMaxReadingAgeMs(pid: Pid): Long = when (pid) {
    Pid.RPM, Pid.SPEED -> 3_000L
    Pid.COOLANT_TEMP, Pid.THROTTLE_POS -> 12_000L
}

/**
 * TelemetryEngine — Normalize readings into [TelemetryFrame], assign frameId + timestampUtcMs,
 * and fuse GPS from [LocationProvider].
 *
 * One [TelemetryFrame] is produced per polling cycle: raw per-PID [Frame]s are ingested into
 * the latest-reading cache and the fused frame is built from that snapshot.
 *
 * Session ownership lives in `TripManager`, which calls [startSession] with the trip id and
 * [endSession] when the trip ends. No frames are produced until a session has been started.
 * The coordinator can pass [startPolling]'s `onSample` callback to `TripManager` so the first
 * raw reading can start a trip even before/without an explicit connect event.
 */
class TelemetryEngine(
    private val obdDataSource: ObdDataSource,
    private val locationProvider: LocationProvider,
    private val clock: Clock = SystemClock,
    /** GPS readings older than this are dropped (plan §6: 30 s). */
    private val maxGpsAgeMs: Long = 30_000L,
    /** GPS readings less accurate than this are dropped (plan §14: default 50 m). */
    private val gpsAccuracyThresholdM: Float = 50f,
    /** Per-PID freshness budget; readings older than this are dropped, not repeated. */
    private val maxReadingAgeMs: (Pid) -> Long = ::defaultMaxReadingAgeMs,
    private val scheduler: Scheduler = Schedulers.io()
) {
    /**
     * Guards [sessionId], [latestReadings] clearing, and [latestFrame] publication so a
     * concurrent `startSession`/`endSession` cannot mix two trips' data into one frame.
     */
    private val stateLock = Any()
    private var activeSessionId: UUID? = null
    private val latestReadings = ConcurrentHashMap<Pid, PidReading>()

    /** Single-subscriber by design; a second subscription replaces the first. */
    private val pollingSubscription = AtomicReference<Subscription?>(null)
    private val subscriptionLock = Any()

    @Volatile
    var latestFrame: TelemetryFrame? = null
        private set

    /** Null until [startSession]; telemetry is not emitted without an active trip. */
    val sessionId: UUID?
        get() = synchronized(stateLock) { activeSessionId }

    /** True while a trip session is active. */
    val hasSession: Boolean
        get() = sessionId != null

    /**
     * Adopt the trip's session id (owned by `TripManager`) and clear cached readings so a
     * new trip never inherits the previous trip's last values.
     *
     * Clearing happens before the new id is published, so a frame built concurrently either
     * belongs to the old (now cleared) session or sees the new session with empty readings.
     */
    fun startSession(newSessionId: UUID) {
        synchronized(stateLock) {
            latestReadings.clear()
            latestFrame = null
            activeSessionId = newSessionId
        }
    }

    /** Clear telemetry for the trip that just ended; a newer session is left untouched. */
    fun endSession(expectedSessionId: UUID) {
        synchronized(stateLock) {
            if (activeSessionId != expectedSessionId) return
            activeSessionId = null
            latestReadings.clear()
            latestFrame = null
        }
    }

    /**
     * Feed a raw per-PID reading into the latest-reading cache.
     *
     * [Frame.timestampMs] must be produced by the same clock the engine was built with,
     * otherwise a genuine reading looks future-dated (and is dropped as stale).
     */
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
     * cycle once a session is active. Calling it again cancels the previous subscription;
     * [stopPolling] cancels the engine's subscription before stopping the underlying source.
     *
     * [onSample] receives every raw [Frame] before the session gate, so the coordinator can
     * use it to start a trip (`TripManager.onTelemetryReceived()`).
     */
    fun startPolling(
        pollingIntervalMs: Long,
        onSample: (Frame) -> Unit = {}
    ): Flowable<TelemetryFrame> {
        return obdDataSource.startPolling(pollingIntervalMs)
            .doOnNext { frame ->
                // Notify first: a session started by onSample clears stale readings, so the
                // sample that triggered it must be ingested afterwards to survive.
                onSample(frame)
                ingest(frame)
            }
            .throttleLast(pollingIntervalMs, TimeUnit.MILLISECONDS, scheduler)
            .flatMapMaybe { buildFrameMaybe() }
            .filter { frame -> isCurrentSession(frame.sessionId) }
            .doOnNext { publish(it) }
            .subscribeOn(scheduler)
            .doOnSubscribe { subscription -> replaceSubscription(subscription) }
    }

    fun stopPolling(): Completable =
        Completable.fromAction { clearSubscription()?.cancel() }
            .andThen(Completable.defer { obdDataSource.stopPolling() })

    fun pollSingleFrame(): Single<TelemetryFrame> = Single.fromCallable {
        checkNotNull(buildFrame()) { "No active session: call startSession() before polling" }
    }

    private fun replaceSubscription(newSubscription: Subscription) {
        synchronized(subscriptionLock) {
            pollingSubscription.getAndSet(newSubscription)?.cancel()
        }
    }

    private fun clearSubscription(): Subscription? =
        synchronized(subscriptionLock) { pollingSubscription.getAndSet(null) }

    private fun isCurrentSession(frameSessionId: UUID): Boolean =
        synchronized(stateLock) { activeSessionId == frameSessionId }

    private fun publish(frame: TelemetryFrame) {
        synchronized(stateLock) {
            if (activeSessionId == frame.sessionId) {
                latestFrame = frame
            }
        }
    }

    /** Age is rejected when negative too: clock skew must not pin a reading forever. */
    private fun isStale(reading: PidReading, now: Long): Boolean {
        val age = now - reading.timestampMs
        return age < 0 || age > maxReadingAgeMs(reading.pid)
    }

    private fun isGpsStale(reading: LocationReading?, now: Long): Boolean {
        if (reading == null) return true
        val age = now - reading.timestampUtcMs
        return age < 0 || age > maxGpsAgeMs || reading.accuracyM > gpsAccuracyThresholdM
    }

    private fun buildFrameMaybe(): Maybe<TelemetryFrame> {
        val frame = buildFrame() ?: return Maybe.empty()
        return Maybe.just(frame)
    }

    private fun buildFrame(): TelemetryFrame? = synchronized(stateLock) {
        val activeSession = activeSessionId ?: return null
        val now = clock.nowUtcMs()
        val gps = locationProvider.lastKnownLocation
        val gpsValid = !isGpsStale(gps, now)
        val readings = latestReadings.filterValues { reading -> !isStale(reading, now) }

        TelemetryFrame(
            frameId = UUID.randomUUID(),
            sessionId = activeSession,
            timestampUtcMs = now,
            rpm = readings[Pid.RPM]?.value,
            speedKph = readings[Pid.SPEED]?.value,
            coolantTempC = readings[Pid.COOLANT_TEMP]?.value,
            throttlePosPct = readings[Pid.THROTTLE_POS]?.value,
            latitude = if (gpsValid) gps?.latitude else null,
            longitude = if (gpsValid) gps?.longitude else null,
            gpsAccuracyM = if (gpsValid) gps?.accuracyM else null,
            gpsTimestampUtcMs = if (gpsValid) gps?.timestampUtcMs else null,
            valuesJson = readings.entries.associate { it.key.name to it.value.rawResponse }
        )
    }
}
