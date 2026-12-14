package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.core.FakeClock
import com.oneyc.obdbridge.trip.TripEventType
import com.oneyc.obdbridge.trip.TripManager
import com.oneyc.obdbridge.trip.TripPhase
import com.oneyc.obdbridge.trip.TripSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Restore/end behaviour used by the recording service when the process dies or the user
 * stops recording. Kept separate from the original state-machine tests.
 */
class TripPersistenceTest {

    private val start = 1_000_000_000_000L
    private val session = UUID.fromString("11111111-2222-3333-4444-555555555555")

    @Test
    fun `restoreActive adopts the saved session and reports it to the engine`() {
        val clock = FakeClock(start)
        val started = mutableListOf<UUID>()
        val trip = TripManager(clock = clock, onSessionStarted = { started += it })

        trip.restoreActive(sessionId = session, startedAtUtcMs = start - 31_000, minTripMet = false)

        assertTrue(trip.isActive)
        assertEquals(session, trip.sessionId)
        assertEquals(listOf(session), started)
        assertEquals(TripPhase.ACTIVE, trip.snapshot().phase)

        // The saved start time is preserved, so the min-trip threshold is not reset.
        assertEquals(TripEventType.MIN_TRIP_MET, trip.onTelemetryReceived().type)
    }

    @Test
    fun `restoreDebouncing keeps the original disconnect deadline`() {
        val clock = FakeClock(start)
        val trip = TripManager(clock = clock)

        trip.restoreDebouncing(
            sessionId = session,
            startedAtUtcMs = start - 10_000,
            disconnectAtUtcMs = start,
            minTripMet = true
        )

        assertTrue(trip.isDebouncing)
        assertEquals(session, trip.sessionId)
        assertEquals(TripPhase.DEBOUNCING, trip.snapshot().phase)

        clock.advance(59_000)
        assertNull(trip.checkDebounceExpired())

        clock.advance(2_000)
        val ended = requireNotNull(trip.checkDebounceExpired())
        assertEquals(TripEventType.TRIP_ENDED, ended.type)
        assertEquals(session, ended.sessionId)
        assertNull(trip.sessionId)
    }

    @Test
    fun `endTripNow closes the session immediately`() {
        val ended = mutableListOf<UUID>()
        val trip = TripManager(clock = FakeClock(start), onSessionEnded = { ended += it })
        trip.onConnected()
        val activeSession = requireNotNull(trip.sessionId)

        val event = requireNotNull(trip.endTripNow())

        assertEquals(TripEventType.TRIP_ENDED, event.type)
        assertEquals(activeSession, event.sessionId)
        assertEquals(listOf(activeSession), ended)
        assertNull(trip.sessionId)
        assertFalse(trip.isActive)
        assertEquals(TripPhase.IDLE, trip.snapshot().phase)
        assertNull(trip.endTripNow())
        assertEquals(1, ended.size)
    }

    @Test
    fun `endTripNow during debounce does not wait for the window`() {
        val ended = mutableListOf<UUID>()
        val trip = TripManager(clock = FakeClock(start), onSessionEnded = { ended += it })
        trip.onConnected()
        val activeSession = requireNotNull(trip.sessionId)
        trip.onDisconnected()

        val event = requireNotNull(trip.endTripNow())

        assertEquals(activeSession, event.sessionId)
        assertEquals(listOf(activeSession), ended)
        assertNull(trip.sessionId)
    }

    @Test
    fun `state callback fires only when the snapshot actually changes`() {
        val snapshots = mutableListOf<TripSnapshot>()
        val clock = FakeClock(start)
        val trip = TripManager(clock = clock, onStateChanged = { snapshots += it })

        trip.onTelemetryReceived()
        assertEquals(1, snapshots.size)
        assertEquals(TripPhase.ACTIVE, snapshots.last().phase)

        // Repeated samples must not cause repeated persistence writes.
        trip.onTelemetryReceived()
        trip.onTelemetryReceived()
        assertEquals(1, snapshots.size)

        trip.onDisconnected()
        assertEquals(2, snapshots.size)
        assertEquals(TripPhase.DEBOUNCING, snapshots.last().phase)

        // A second disconnect while already debouncing is a no-op.
        trip.onDisconnected()
        assertEquals(2, snapshots.size)

        trip.onTelemetryReceived()
        assertEquals(3, snapshots.size)
        assertEquals(TripPhase.ACTIVE, snapshots.last().phase)
    }

    @Test
    fun `restore notifies the persisted snapshot`() {
        val snapshots = mutableListOf<TripSnapshot>()
        val trip = TripManager(clock = FakeClock(start), onStateChanged = { snapshots += it })

        trip.restoreActive(session, start - 5_000, minTripMet = false)

        assertEquals(1, snapshots.size)
        assertEquals(TripPhase.ACTIVE, snapshots.single().phase)
        assertEquals(session, snapshots.single().sessionId)
        assertNotNull(trip.sessionId)
    }

    @Test
    fun `isDebounceExpired does not mutate the trip`() {
        val clock = FakeClock(start)
        val trip = TripManager(clock = clock)
        trip.onConnected()
        val session = requireNotNull(trip.sessionId)
        trip.onDisconnected()

        clock.advance(59_000)
        assertFalse(trip.isDebounceExpired())
        assertTrue(trip.isDebouncing)

        clock.advance(2_000)
        assertTrue(trip.isDebounceExpired())
        // Still debouncing: the service decides when to close it.
        assertTrue(trip.isDebouncing)
        assertEquals(session, trip.sessionId)
    }

    @Test
    fun `terminal end can skip the state callback and reject late samples`() {
        val snapshots = mutableListOf<TripSnapshot>()
        val trip = TripManager(clock = FakeClock(start), onStateChanged = { snapshots += it })
        trip.onConnected()
        snapshots.clear()

        trip.endTripNow(notifyStateChanged = false)

        assertTrue(snapshots.isEmpty())
        assertNull(trip.sessionId)

        // A frame that was already in flight during shutdown must not start a new trip.
        val late = trip.onTelemetryReceived()
        assertNull(late.sessionId)
        assertNull(trip.sessionId)
        assertEquals(TripPhase.IDLE, trip.snapshot().phase)
    }

    @Test
    fun `closed trip rejects every late lifecycle event`() {
        val trip = TripManager(clock = FakeClock(start))
        trip.onConnected()
        trip.endTripNow(notifyStateChanged = false)

        assertNull(trip.onConnected().sessionId)
        assertNull(trip.onReconnected().sessionId)
        assertNull(trip.onDisconnected().sessionId)
        assertNull(trip.onTelemetryReceived().sessionId)
        assertNull(trip.sessionId)
    }
}
