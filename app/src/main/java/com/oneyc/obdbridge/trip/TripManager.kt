package com.oneyc.obdbridge.trip

import com.oneyc.obdbridge.core.Clock
import com.oneyc.obdbridge.core.SystemClock
import java.util.UUID

/**
 * TripManager — Start/end sessions, 60s debounce, 30s min trip, state transitions.
 *
 * The session id is owned here: every telemetry frame for a trip must carry this id.
 * [onSessionStarted]/[onSessionEnded] are the wiring points for `TelemetryEngine`
 * (start/end its session), so the engine never invents an id of its own.
 *
 * [onStateChanged] fires only when the state actually changes, so the recording service
 * can persist a snapshot without writing on every telemetry sample. All public methods
 * are synchronized: telemetry arrives on the polling thread while the debounce watchdog
 * runs on the tick thread.
 */
class TripManager(
    private val clock: Clock = SystemClock,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val minTripMs: Long = DEFAULT_MIN_TRIP_MS,
    private val onSessionStarted: (UUID) -> Unit = {},
    private val onSessionEnded: (UUID) -> Unit = {},
    private val onStateChanged: (TripSnapshot) -> Unit = {}
) {
    private var state: TripState = TripState.Idle
    private var minTripMet: Boolean = false
    private var lastNotified: TripSnapshot = snapshotLocked()

    /**
     * Set while the service is shutting down (or after an explicit [endTripNow]).
     * A late sample must never start a phantom trip during teardown.
     */
    private var closed: Boolean = false

    /**
     * Bluetooth/adapter connected. From Idle this starts a new session; from Debouncing
     * this resumes the same session; from Active it is a no-op.
     */
    @Synchronized
    fun onConnected(): TripEvent {
        val now = clock.nowUtcMs()
        if (closed) return TripEvent(TripEventType.CONNECTED, now, null)
        when (val current = state) {
            is TripState.Idle -> {
                val newSessionId = UUID.randomUUID()
                state = TripState.Active(newSessionId, now)
                onSessionStarted(newSessionId)
            }
            is TripState.Debouncing ->
                state = TripState.Active(current.sessionId, current.startedAtUtcMs)
            is TripState.Active -> Unit
        }
        notifyStateChanged()
        return TripEvent(TripEventType.CONNECTED, now, sessionIdLocked())
    }

    /**
     * Link lost. An active trip moves to Debouncing (waiting for reconnect or expiry).
     * Note: this is a link-loss event, not trip end; use [checkDebounceExpired] for the end.
     */
    @Synchronized
    fun onDisconnected(): TripEvent {
        val now = clock.nowUtcMs()
        if (closed) return TripEvent(TripEventType.DISCONNECTED, now, null)
        state = when (val current = state) {
            is TripState.Active ->
                TripState.Debouncing(current.sessionId, current.startedAtUtcMs, now)
            is TripState.Debouncing -> current
            TripState.Idle -> TripState.Idle
        }
        notifyStateChanged()
        return TripEvent(TripEventType.DISCONNECTED, now, sessionIdLocked())
    }

    /**
     * A telemetry sample arrived. Starts a trip if none is active (plan: telemetry begins
     * a trip), resumes a debouncing trip (plan §9 scenario 6: live data means the link is
     * back), then emits [TripEventType.MIN_TRIP_MET] exactly once when an active trip first
     * crosses the minimum-trip duration.
     */
    @Synchronized
    fun onTelemetryReceived(): TripEvent {
        val now = clock.nowUtcMs()
        if (closed) return TripEvent(TripEventType.TELEMETRY_RECEIVED, now, null)
        when (val current = state) {
            TripState.Idle -> {
                val newSessionId = UUID.randomUUID()
                state = TripState.Active(newSessionId, now)
                onSessionStarted(newSessionId)
                notifyStateChanged()
                return TripEvent(TripEventType.TELEMETRY_RECEIVED, now, newSessionId)
            }
            is TripState.Debouncing ->
                state = TripState.Active(current.sessionId, current.startedAtUtcMs)
            is TripState.Active -> Unit
        }

        val type = when (val current = state) {
            is TripState.Active ->
                if (!minTripMet && now - current.startedAtUtcMs >= minTripMs) {
                    minTripMet = true
                    TripEventType.MIN_TRIP_MET
                } else {
                    TripEventType.TELEMETRY_RECEIVED
                }
            else -> TripEventType.TELEMETRY_RECEIVED
        }
        notifyStateChanged()
        return TripEvent(type, now, sessionIdLocked())
    }

    /**
     * Adapter reconnected. From Idle this starts a session (the link is usable again);
     * while debouncing it resumes the same trip/session.
     */
    @Synchronized
    fun onReconnected(): TripEvent {
        val now = clock.nowUtcMs()
        if (closed) return TripEvent(TripEventType.RECONNECTED, now, null)
        when (val current = state) {
            TripState.Idle -> {
                val newSessionId = UUID.randomUUID()
                state = TripState.Active(newSessionId, now)
                onSessionStarted(newSessionId)
            }
            is TripState.Debouncing ->
                state = TripState.Active(current.sessionId, current.startedAtUtcMs)
            is TripState.Active -> Unit
        }
        notifyStateChanged()
        return TripEvent(TripEventType.RECONNECTED, now, sessionIdLocked())
    }

    /**
     * Called periodically by the recording loop. Ends the trip once the debounce window
     * after a disconnect has elapsed. Returns null while still waiting.
     */
    @Synchronized
    fun checkDebounceExpired(): TripEvent? {
        val now = clock.nowUtcMs()
        val current = state
        if (current is TripState.Debouncing && now - current.disconnectAtUtcMs >= debounceMs) {
            state = TripState.Idle
            minTripMet = false
            onSessionEnded(current.sessionId)
            notifyStateChanged()
            return TripEvent(TripEventType.TRIP_ENDED, now, current.sessionId)
        }
        return null
    }

    /**
     * Non-mutating expiry check, so the service can set its own shutdown flag before
     * ending the trip. This removes the window where a frame could start a new trip
     * between "expired" and "service is stopping".
     */
    @Synchronized
    fun isDebounceExpired(): Boolean {
        val current = state
        return current is TripState.Debouncing &&
            clock.nowUtcMs() - current.disconnectAtUtcMs >= debounceMs
    }

    /**
     * End the trip immediately (user pressed Stop or the service is shutting down).
     * Unlike [onDisconnected] this closes the session now instead of waiting for the
     * debounce window, and [closed] prevents late samples from starting a new trip.
     *
     * @param notifyStateChanged set false when the caller persists a terminal snapshot
     *   synchronously itself, so an async snapshot write cannot race with that commit.
     */
    @Synchronized
    fun endTripNow(notifyStateChanged: Boolean = true): TripEvent? {
        closed = true
        val session = when (val current = state) {
            is TripState.Active -> current.sessionId
            is TripState.Debouncing -> current.sessionId
            TripState.Idle -> return null
        }
        state = TripState.Idle
        minTripMet = false
        onSessionEnded(session)
        if (notifyStateChanged) notifyStateChanged()
        return TripEvent(TripEventType.TRIP_ENDED, clock.nowUtcMs(), session)
    }

    /** Stop accepting late telemetry while the service persists its terminal state. */
    @Synchronized
    fun stopAcceptingTelemetry() {
        closed = true
    }

    /** Re-adopt a trip that was active when the process died. */
    @Synchronized
    fun restoreActive(sessionId: UUID, startedAtUtcMs: Long, minTripMet: Boolean) {
        closed = false
        state = TripState.Active(sessionId, startedAtUtcMs)
        this.minTripMet = minTripMet
        onSessionStarted(sessionId)
        notifyStateChanged()
    }

    /** Re-adopt a trip that was waiting for a reconnect when the process died. */
    @Synchronized
    fun restoreDebouncing(
        sessionId: UUID,
        startedAtUtcMs: Long,
        disconnectAtUtcMs: Long,
        minTripMet: Boolean
    ) {
        closed = false
        state = TripState.Debouncing(sessionId, startedAtUtcMs, disconnectAtUtcMs)
        this.minTripMet = minTripMet
        onSessionStarted(sessionId)
        notifyStateChanged()
    }

    /** Current state, for persistence and diagnostics. */
    @Synchronized
    fun snapshot(): TripSnapshot = snapshotLocked()

    @get:Synchronized
    val sessionId: UUID?
        get() = sessionIdLocked()

    @get:Synchronized
    val isActive: Boolean
        get() = state is TripState.Active

    @get:Synchronized
    val isDebouncing: Boolean
        get() = state is TripState.Debouncing

    private fun sessionIdLocked(): UUID? = when (val current = state) {
        is TripState.Active -> current.sessionId
        is TripState.Debouncing -> current.sessionId
        TripState.Idle -> null
    }

    private fun snapshotLocked(): TripSnapshot = when (val current = state) {
        TripState.Idle -> TripSnapshot(
            phase = TripPhase.IDLE,
            sessionId = null,
            startedAtUtcMs = 0L,
            disconnectAtUtcMs = 0L,
            minTripMet = false
        )
        is TripState.Active -> TripSnapshot(
            phase = TripPhase.ACTIVE,
            sessionId = current.sessionId,
            startedAtUtcMs = current.startedAtUtcMs,
            disconnectAtUtcMs = 0L,
            minTripMet = minTripMet
        )
        is TripState.Debouncing -> TripSnapshot(
            phase = TripPhase.DEBOUNCING,
            sessionId = current.sessionId,
            startedAtUtcMs = current.startedAtUtcMs,
            disconnectAtUtcMs = current.disconnectAtUtcMs,
            minTripMet = minTripMet
        )
    }

    private fun notifyStateChanged() {
        val snapshot = snapshotLocked()
        if (snapshot == lastNotified) return
        lastNotified = snapshot
        onStateChanged(snapshot)
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 60_000L
        const val DEFAULT_MIN_TRIP_MS: Long = 30_000L
    }
}
