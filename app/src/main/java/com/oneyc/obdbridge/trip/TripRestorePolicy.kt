package com.oneyc.obdbridge.trip

import java.util.UUID

/**
 * Decides what to do with a saved trip after the process was killed (or the service
 * restarted). Kept pure so the rules can be tested without Android.
 */
sealed interface RestoreDecision {
    /** No saved trip (or it was already idle): start fresh on the next sample. */
    data object Ignore : RestoreDecision

    /** Saved trip is too old to resume; close it and start fresh. */
    data object Abandon : RestoreDecision

    data class ResumeActive(
        val sessionId: UUID,
        val startedAtUtcMs: Long,
        val minTripMet: Boolean
    ) : RestoreDecision

    data class ResumeDebouncing(
        val sessionId: UUID,
        val startedAtUtcMs: Long,
        val disconnectAtUtcMs: Long,
        val minTripMet: Boolean
    ) : RestoreDecision
}

object TripRestorePolicy {

    /**
     * @param resumeGapMs how recent the last sample must be to keep the same trip
     *   (matches the debounce window so a long phone-off gap never becomes one trip).
     * @param debounceMs the trip's reconnect grace period.
     */
    fun decide(
        saved: PersistedTripState?,
        nowUtcMs: Long,
        resumeGapMs: Long,
        debounceMs: Long
    ): RestoreDecision {
        if (saved == null || saved.phase == TripPhase.IDLE) return RestoreDecision.Ignore
        val sessionId = saved.sessionUuid() ?: return RestoreDecision.Abandon

        return when (saved.phase) {
            TripPhase.IDLE -> RestoreDecision.Ignore
            TripPhase.ACTIVE -> {
                val age = nowUtcMs - saved.lastSampleAtUtcMs
                if (saved.lastSampleAtUtcMs > 0L && age in 0..resumeGapMs) {
                    RestoreDecision.ResumeActive(
                        sessionId = sessionId,
                        startedAtUtcMs = saved.startedAtUtcMs,
                        minTripMet = saved.minTripMet
                    )
                } else {
                    RestoreDecision.Abandon
                }
            }
            TripPhase.DEBOUNCING -> {
                val elapsed = nowUtcMs - saved.disconnectAtUtcMs
                // A future timestamp (clock moved back) must not create an unbounded debounce.
                if (saved.disconnectAtUtcMs > 0L && elapsed in 0 until debounceMs) {
                    RestoreDecision.ResumeDebouncing(
                        sessionId = sessionId,
                        startedAtUtcMs = saved.startedAtUtcMs,
                        disconnectAtUtcMs = saved.disconnectAtUtcMs,
                        minTripMet = saved.minTripMet
                    )
                } else {
                    RestoreDecision.Abandon
                }
            }
        }
    }
}
