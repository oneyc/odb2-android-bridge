package com.oneyc.obdbridge.trip

import java.util.UUID

/**
 * TripManager — Start/end sessions, 60s debounce, 30s min trip, state transitions.
 */
class TripManager {
    // Configuration (tunable via Settings later)
    private val debounceMs = 60_000L
    private val minTripMs = 30_000L

    private var state: TripState = TripState.Idle
    private var lastTelemetryAtUtcMs: Long = 0

    fun onConnected(): TripEvent {
        val now = System.currentTimeMillis()
        state = when (state) {
            is TripState.Idle -> {
                TripState.Active(UUID.randomUUID(), now)
            }
            is TripState.Debouncing -> {
                // Reconnect within debounce window — resume same session
                state
            }
            is TripState.Active -> state
        }
        return TripEvent(TripEventType.CONNECTED, now, sessionId)
    }

    fun onDisconnected(): TripEvent {
        val now = System.currentTimeMillis()
        state = when (state) {
            is TripState.Active -> TripState.Debouncing(state.sessionId, now)
            is TripState.Debouncing -> state
            TripState.Idle -> TripState.Idle
        }
        return TripEvent(TripEventType.DISCONNECTED, now, sessionId)
    }

    fun onTelemetryReceived(): TripEvent {
        val now = System.currentTimeMillis()
        lastTelemetryAtUtcMs = now

        val eventType = when (state) {
            is TripState.Active -> {
                if (now - state.startedAtUtcMs >= minTripMs) {
                    TripEventType.MIN_TRIP_MET
                } else {
                    TripEventType.TELEMETRY_RECEIVED
                }
            }
            else -> TripEventType.TELEMETRY_RECEIVED
        }
        return TripEvent(eventType, now, sessionId)
    }

    fun onReconnected(): TripEvent {
        val now = System.currentTimeMillis()
        state = when (state) {
            is TripState.Debouncing -> TripState.Active(state.sessionId, state.startedAtUtcMs)
            else -> state
        }
        return TripEvent(TripEventType.RECONNECTED, now, sessionId)
    }

    fun checkDebounceExpired(): TripEvent? {
        val now = System.currentTimeMillis()
        if (state is TripState.Debouncing && now - state.disconnectAtUtcMs >= debounceMs) {
            val endedSession = state.sessionId
            state = TripState.Idle
            return TripEvent(TripEventType.DISCONNECTED, now, endedSession)
        }
        return null
    }

    val sessionId: UUID?
        get() = when (state) {
            is TripState.Active -> state.sessionId
            is TripState.Debouncing -> state.sessionId
            TripState.Idle -> null
        }

    val isActive: Boolean
        get() = state is TripState.Active
}
