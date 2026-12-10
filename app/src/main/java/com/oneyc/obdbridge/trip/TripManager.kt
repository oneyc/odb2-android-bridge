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
 */
class TripManager(
    private val clock: Clock = SystemClock,
    private val debounceMs: Long = 60_000L,
    private val minTripMs: Long = 30_000L,
    private val onSessionStarted: (UUID) -> Unit = {},
    private val onSessionEnded: (UUID) -> Unit = {}
) {
    private var state: TripState = TripState.Idle
    private var minTripMet: Boolean = false

    /**
     * Bluetooth/adapter connected. From Idle this starts a new session; from Debouncing
     * this resumes the same session; from Active it is a no-op.
     */
    fun onConnected(): TripEvent {
        val now = clock.nowUtcMs()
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
        return TripEvent(TripEventType.CONNECTED, now, sessionId)
    }

    /**
     * Link lost. An active trip moves to Debouncing (waiting for reconnect or expiry).
     * Note: this is a link-loss event, not trip end; use [checkDebounceExpired] for the end.
     */
    fun onDisconnected(): TripEvent {
        val now = clock.nowUtcMs()
        state = when (val current = state) {
            is TripState.Active ->
                TripState.Debouncing(current.sessionId, current.startedAtUtcMs, now)
            is TripState.Debouncing -> current
            TripState.Idle -> TripState.Idle
        }
        return TripEvent(TripEventType.DISCONNECTED, now, sessionId)
    }

    /**
     * A telemetry sample arrived. Starts a trip if none is active (plan: telemetry begins
     * a trip), resumes a debouncing trip (plan §9 scenario 6: live data means the link is
     * back), then emits [TripEventType.MIN_TRIP_MET] exactly once when an active trip first
     * crosses the minimum-trip duration.
     */
    fun onTelemetryReceived(): TripEvent {
        val now = clock.nowUtcMs()
        when (val current = state) {
            TripState.Idle -> {
                val newSessionId = UUID.randomUUID()
                state = TripState.Active(newSessionId, now)
                onSessionStarted(newSessionId)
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
        return TripEvent(type, now, sessionId)
    }

    /**
     * Adapter reconnected. From Idle this starts a session (the link is usable again);
     * while debouncing it resumes the same trip/session.
     */
    fun onReconnected(): TripEvent {
        val now = clock.nowUtcMs()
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
        return TripEvent(TripEventType.RECONNECTED, now, sessionId)
    }

    /**
     * Called periodically by the recording loop. Ends the trip once the debounce window
     * after a disconnect has elapsed. Returns null while still waiting.
     */
    fun checkDebounceExpired(): TripEvent? {
        val now = clock.nowUtcMs()
        val current = state
        if (current is TripState.Debouncing && now - current.disconnectAtUtcMs >= debounceMs) {
            val endedSession = current.sessionId
            state = TripState.Idle
            minTripMet = false
            onSessionEnded(endedSession)
            return TripEvent(TripEventType.TRIP_ENDED, now, endedSession)
        }
        return null
    }

    val sessionId: UUID?
        get() = when (val current = state) {
            is TripState.Active -> current.sessionId
            is TripState.Debouncing -> current.sessionId
            TripState.Idle -> null
        }

    val isActive: Boolean
        get() = state is TripState.Active
}
