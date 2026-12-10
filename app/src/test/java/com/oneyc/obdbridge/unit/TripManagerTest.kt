package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.core.FakeClock
import com.oneyc.obdbridge.trip.TripEventType
import com.oneyc.obdbridge.trip.TripManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripManagerTest {

    private val start = 1_000_000_000_000L

    private fun newManager() = TripManager(clock = FakeClock(start))

    @Test
    fun `start connected creates active session`() {
        val tm = newManager()
        val event = tm.onConnected()
        assertEquals(TripEventType.CONNECTED, event.type)
        assertNotNull(event.sessionId)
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
}
