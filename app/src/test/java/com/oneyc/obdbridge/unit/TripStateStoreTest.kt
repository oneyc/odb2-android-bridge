package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.trip.TripPhase
import com.oneyc.obdbridge.trip.TripSnapshot
import com.oneyc.obdbridge.trip.TripStateStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TripStateStoreTest {

    private lateinit var store: TripStateStore
    private val session = UUID.fromString("11111111-2222-3333-4444-555555555555")

    @Before
    fun setUp() {
        store = TripStateStore(RuntimeEnvironment.getApplication())
        store.clearAll()
    }

    @After
    fun tearDown() {
        store.clearAll()
    }

    @Test
    fun `fresh store has no trip and recording is not requested`() {
        assertNull(store.load())
        assertFalse(store.recordingRequested)
    }

    @Test
    fun `snapshot round-trips through disk`() {
        store.recordingRequested = true
        store.saveSnapshot(
            TripSnapshot(
                phase = TripPhase.DEBOUNCING,
                sessionId = session,
                startedAtUtcMs = 100L,
                disconnectAtUtcMs = 200L,
                minTripMet = true
            ),
            lastSampleAtUtcMs = 150L
        )

        val loaded = requireNotNull(store.load())
        assertEquals(TripPhase.DEBOUNCING, loaded.phase)
        assertEquals(session.toString(), loaded.sessionId)
        assertEquals(session, loaded.sessionUuid())
        assertEquals(100L, loaded.startedAtUtcMs)
        assertEquals(200L, loaded.disconnectAtUtcMs)
        assertTrue(loaded.minTripMet)
        assertEquals(150L, loaded.lastSampleAtUtcMs)
        assertTrue(store.recordingRequested)
    }

    @Test
    fun `heartbeat refreshes only the last sample time`() {
        store.saveSnapshot(
            TripSnapshot(
                phase = TripPhase.ACTIVE,
                sessionId = session,
                startedAtUtcMs = 100L,
                disconnectAtUtcMs = 0L,
                minTripMet = false
            ),
            lastSampleAtUtcMs = 150L
        )

        store.saveHeartbeat(999L)

        val loaded = requireNotNull(store.load())
        assertEquals(TripPhase.ACTIVE, loaded.phase)
        assertEquals(999L, loaded.lastSampleAtUtcMs)
    }

    @Test
    fun `heartbeat never moves the last sample time backwards`() {
        store.saveSnapshot(
            TripSnapshot(
                phase = TripPhase.ACTIVE,
                sessionId = session,
                startedAtUtcMs = 100L,
                disconnectAtUtcMs = 0L,
                minTripMet = false
            ),
            lastSampleAtUtcMs = 500L
        )

        store.saveHeartbeat(100L)

        assertEquals(500L, requireNotNull(store.load()).lastSampleAtUtcMs)
    }

    @Test
    fun `clearTrip keeps the user's recording intent`() {
        store.recordingRequested = true
        store.saveSnapshot(
            TripSnapshot(
                phase = TripPhase.ACTIVE,
                sessionId = session,
                startedAtUtcMs = 100L,
                disconnectAtUtcMs = 0L,
                minTripMet = false
            ),
            lastSampleAtUtcMs = 150L
        )

        store.clearTrip()

        assertNull(store.load())
        assertTrue(store.recordingRequested)
    }

    @Test
    fun `clearAll also clears the recording intent`() {
        store.recordingRequested = true
        store.clearAll()

        assertFalse(store.recordingRequested)
        assertNull(store.load())
    }

    @Test
    fun `terminal markStopped clears the trip and the recording intent`() {
        store.recordingRequested = true
        store.saveSnapshot(
            TripSnapshot(
                phase = TripPhase.DEBOUNCING,
                sessionId = session,
                startedAtUtcMs = 100L,
                disconnectAtUtcMs = 200L,
                minTripMet = true
            ),
            lastSampleAtUtcMs = 150L
        )
        store.sourceFingerprint = "REAL|AA:BB"

        store.markStoppedAndClearTrip()

        assertFalse(store.recordingRequested)
        assertNull(store.load())
        assertNull(store.sourceFingerprint)
    }

    @Test
    fun `clearTrip removes the source fingerprint too`() {
        store.sourceFingerprint = "REAL|AA:BB"
        store.clearTrip()

        assertNull(store.sourceFingerprint)
    }
}
