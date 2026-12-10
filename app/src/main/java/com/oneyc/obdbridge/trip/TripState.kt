package com.oneyc.obdbridge.trip

import java.util.UUID

/**
 * Trip state machine states.
 */
sealed class TripState {
    object Idle : TripState()
    data class Active(val sessionId: UUID, val startedAtUtcMs: Long) : TripState()
    data class Debouncing(
        val sessionId: UUID,
        val startedAtUtcMs: Long,
        val disconnectAtUtcMs: Long
    ) : TripState()
}

data class TripEvent(
    val type: TripEventType,
    val timestampUtcMs: Long,
    val sessionId: UUID?
)

enum class TripEventType {
    CONNECTED,
    TELEMETRY_RECEIVED,
    DISCONNECTED,
    RECONNECTED,
    MIN_TRIP_MET,
    TRIP_ENDED
}
