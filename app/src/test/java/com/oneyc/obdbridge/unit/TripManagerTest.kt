package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.core.FakeClock
import com.oneyc.obdbridge.trip.TripEventType
import com.oneyc.obdbridge.trip.TripManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class TripManagerTest {

    private val start = 1_000_000_000_000L

    private fun newManager() = TripManager(clock = FakeClock(start))

    @Test
    fun `start connected creates active session`() {
        val tm = newManager()
        val event = tm.onConnected()
        assertEquals(TripEventType.CONNECTED, event.type)
        assertEquals(tm.sessionId, event.sessionId)
        assertTrue(tm.isActive)
    }

    @Test
    fun `telemetry before min trip returns telemetry received`() {
        val tm = newManager()
        tm.onConnected()
        val event = tm.onTelemetryReceived()
        assertEquals(TripEventType.TELEMETRY_RECEIVED, event.type)
    }

    @Test
    fun `min trip is reported exactly once after threshold`() {
        val clock = FakeClock(start)
        val tm = TripManager(clock = clock)
        tm.onConnected()

        clock.advance(30_000)
        assertEquals(TripEventType.MIN_TRIP_MET, tm.onTelemetryReceived().type)
        // second sample after threshold must not repeat MIN_TRIP_MET
        assertEquals(TripEventType.TELEMETRY_RECEIVED, tm.onTelemetryReceived().type)
    }

    @Test
    fun `disconnect sets debouncing state`() {
        val tm = newManager()
        tm.onConnected()
        val event = tm.onDisconnected()
        assertEquals(TripEventType.DISCONNECTED, event.type)
        assertFalse(tm.isActive)
    }

    @Test
    fun `reconnect within debounce resumes same session`() {
        val tm = newManager()
        tm.onConnected()
        val sessionId = tm.sessionId
        tm.onDisconnected()
        val event = tm.onReconnected()
        assertEquals(TripEventType.RECONNECTED, event.type)
        assertEquals(sessionId, tm.sessionId)
    }

    @Test
    fun `trip ends after debounce window expires`() {
        val clock = FakeClock(start)
        val tm = TripManager(clock = clock)
        tm.onConnected()
        val sessionId = tm.sessionId
        tm.onDisconnected()

        clock.advance(59_000)
        assertNull(tm.checkDebounceExpired())

        clock.advance(2_000)
        val ended = requireNotNull(tm.checkDebounceExpired())
        assertEquals(TripEventType.TRIP_ENDED, ended.type)
        assertEquals(sessionId, ended.sessionId)
        assertNull(tm.sessionId)
    }

    @Test
    fun `connected reports the new session to the session owner`() {
        val started = mutableListOf<UUID>()
        val tm = TripManager(clock = FakeClock(start), onSessionStarted = { started += it })

        val event = tm.onConnected()

        assertEquals(listOf(event.sessionId), started)
        assertEquals(1, started.size)
    }

    @Test
    fun `telemetry while idle starts a trip and reports the session`() {
        val started = mutableListOf<UUID>()
        val tm = TripManager(clock = FakeClock(start), onSessionStarted = { started += it })

        val event = tm.onTelemetryReceived()

        assertTrue(tm.isActive)
        assertEquals(event.sessionId, tm.sessionId)
        assertEquals(listOf(event.sessionId), started)
    }

    @Test
    fun `reconnect does not report a second session start`() {
        val started = mutableListOf<UUID>()
        val tm = TripManager(clock = FakeClock(start), onSessionStarted = { started += it })

        tm.onConnected()
        tm.onDisconnected()
        tm.onReconnected()

        assertEquals(1, started.size)
    }

    @Test
    fun `trip end reports the ended session exactly once`() {
        val ended = mutableListOf<UUID>()
        val clock = FakeClock(start)
        val tm = TripManager(clock = clock, onSessionEnded = { ended += it })
        tm.onConnected()
        val session = tm.sessionId
        tm.onDisconnected()

        clock.advance(60_000)
        tm.checkDebounceExpired()
        tm.checkDebounceExpired() // second call after Idle must be a no-op

        assertEquals(listOf(session), ended)
    }

    @Test
    fun `no session end before the debounce window expires`() {
        val ended = mutableListOf<UUID>()
        val clock = FakeClock(start)
        val tm = TripManager(clock = clock, onSessionEnded = { ended += it })
        tm.onConnected()
        tm.onDisconnected()

        clock.advance(59_000)
        assertNull(tm.checkDebounceExpired())
        assertTrue(ended.isEmpty())
    }

    @Test
    fun `telemetry during debounce resumes the same session`() {
        val clock = FakeClock(start)
        val tm = TripManager(clock = clock)
        tm.onConnected()
        val session = tm.sessionId
        tm.onDisconnected()

        clock.advance(10_000)
        val event = tm.onTelemetryReceived()

        assertEquals(TripEventType.TELEMETRY_RECEIVED, event.type)
        assertTrue(tm.isActive)
        assertEquals(session, tm.sessionId)

        // Live data cleared the debounce, so the trip must not end afterwards.
        clock.advance(60_000)
        assertNull(tm.checkDebounceExpired())
        assertEquals(session, tm.sessionId)
    }

    @Test
    fun `reconnect while idle starts a session`() {
        val started = mutableListOf<UUID>()
        val tm = TripManager(clock = FakeClock(start), onSessionStarted = { started += it })

        val event = tm.onReconnected()

        assertEquals(TripEventType.RECONNECTED, event.type)
        assertTrue(tm.isActive)
        assertEquals(tm.sessionId, event.sessionId)
        assertEquals(1, started.size)
    }

    @Test
    fun `active reconnect is a no-op and keeps the session`() {
        val started = mutableListOf<UUID>()
        val tm = TripManager(clock = FakeClock(start), onSessionStarted = { started += it })
        tm.onConnected()
        val session = tm.sessionId

        tm.onReconnected()

        assertEquals(session, tm.sessionId)
        assertEquals(1, started.size)
    }
}
