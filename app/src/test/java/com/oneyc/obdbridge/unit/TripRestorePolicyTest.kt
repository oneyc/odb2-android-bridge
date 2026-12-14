package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.trip.PersistedTripState
import com.oneyc.obdbridge.trip.RestoreDecision
import com.oneyc.obdbridge.trip.TripPhase
import com.oneyc.obdbridge.trip.TripRestorePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class TripRestorePolicyTest {

    private val now = 1_000_000_000_000L
    private val debounceMs = 60_000L
    private val resumeGapMs = 60_000L
    private val session = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")

    private fun saved(
        phase: TripPhase,
        lastSampleAtUtcMs: Long = now - 10_000,
        disconnectAtUtcMs: Long = 0L,
        sessionId: String? = session.toString()
    ) = PersistedTripState(
        phase = phase,
        sessionId = sessionId,
        startedAtUtcMs = now - 120_000,
        disconnectAtUtcMs = disconnectAtUtcMs,
        minTripMet = true,
        lastSampleAtUtcMs = lastSampleAtUtcMs
    )

    @Test
    fun `no saved state starts fresh`() {
        assertEquals(RestoreDecision.Ignore, TripRestorePolicy.decide(null, now, resumeGapMs, debounceMs))
    }

    @Test
    fun `idle saved state starts fresh`() {
        assertEquals(
            RestoreDecision.Ignore,
            TripRestorePolicy.decide(saved(TripPhase.IDLE), now, resumeGapMs, debounceMs)
        )
    }

    @Test
    fun `recent active trip resumes with the same session and start time`() {
        val decision = TripRestorePolicy.decide(
            saved(TripPhase.ACTIVE, lastSampleAtUtcMs = now - 10_000),
            now, resumeGapMs, debounceMs
        )
        assertTrue(decision is RestoreDecision.ResumeActive)
        decision as RestoreDecision.ResumeActive
        assertEquals(session, decision.sessionId)
        assertEquals(now - 120_000, decision.startedAtUtcMs)
        assertTrue(decision.minTripMet)
    }

    @Test
    fun `active trip exactly at the resume gap is still resumed`() {
        val decision = TripRestorePolicy.decide(
            saved(TripPhase.ACTIVE, lastSampleAtUtcMs = now - resumeGapMs),
            now, resumeGapMs, debounceMs
        )
        assertTrue(decision is RestoreDecision.ResumeActive)
    }

    @Test
    fun `active trip older than the resume gap is abandoned`() {
        val decision = TripRestorePolicy.decide(
            saved(TripPhase.ACTIVE, lastSampleAtUtcMs = now - resumeGapMs - 1),
            now, resumeGapMs, debounceMs
        )
        assertEquals(RestoreDecision.Abandon, decision)
    }

    @Test
    fun `active trip without a heartbeat is abandoned`() {
        val decision = TripRestorePolicy.decide(
            saved(TripPhase.ACTIVE, lastSampleAtUtcMs = 0L),
            now, resumeGapMs, debounceMs
        )
        assertEquals(RestoreDecision.Abandon, decision)
    }

    @Test
    fun `debouncing trip inside its window resumes with the remaining time`() {
        val decision = TripRestorePolicy.decide(
            saved(TripPhase.DEBOUNCING, disconnectAtUtcMs = now - 59_000),
            now, resumeGapMs, debounceMs
        )
        assertTrue(decision is RestoreDecision.ResumeDebouncing)
        decision as RestoreDecision.ResumeDebouncing
        assertEquals(session, decision.sessionId)
        assertEquals(now - 59_000, decision.disconnectAtUtcMs)
    }

    @Test
    fun `debouncing trip whose window expired is abandoned`() {
        val decision = TripRestorePolicy.decide(
            saved(TripPhase.DEBOUNCING, disconnectAtUtcMs = now - debounceMs),
            now, resumeGapMs, debounceMs
        )
        assertEquals(RestoreDecision.Abandon, decision)
    }

    @Test
    fun `debouncing trip with a future disconnect time is abandoned`() {
        val decision = TripRestorePolicy.decide(
            saved(TripPhase.DEBOUNCING, disconnectAtUtcMs = now + 30_000),
            now, resumeGapMs, debounceMs
        )
        assertEquals(RestoreDecision.Abandon, decision)
    }

    @Test
    fun `malformed session id is abandoned`() {
        val decision = TripRestorePolicy.decide(
            saved(TripPhase.ACTIVE, sessionId = "not-a-uuid"),
            now, resumeGapMs, debounceMs
        )
        assertEquals(RestoreDecision.Abandon, decision)
    }

    @Test
    fun `empty session id is abandoned`() {
        val decision = TripRestorePolicy.decide(
            saved(TripPhase.ACTIVE, sessionId = null),
            now, resumeGapMs, debounceMs
        )
        assertEquals(RestoreDecision.Abandon, decision)
    }
}
