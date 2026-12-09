package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.trip.TripEventType
import com.oneyc.obdbridge.trip.TripManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TripManagerTest {

    @Test
    fun `start connected creates active session`() {
        val tm = TripManager()
        val event = tm.onConnected()
        assertEquals(TripEventType.CONNECTED, event.type)
        assertNotNull(event.sessionId)
        assertTrue(tm.isActive)
    }

    @Test
    fun `telemetry before min trip returns telemetry received`() {
        val tm = TripManager()
        tm.onConnected()
        val event = tm.onTelemetryReceived()
        assertEquals(TripEventType.TELEMETRY_RECEIVED, event.type)
    }

    @Test
    fun `disconnect sets debouncing state`() {
        val tm = TripManager()
        tm.onConnected()
        val event = tm.onDisconnected()
        assertEquals(TripEventType.DISCONNECTED, event.type)
        assertFalse(tm.isActive)
    }

    @Test
    fun `reconnect within debounce resumes same session`() {
        val tm = TripManager()
        tm.onConnected()
        val sessionId = tm.sessionId
        tm.onDisconnected()
        val event = tm.onReconnected()
        assertEquals(TripEventType.RECONNECTED, event.type)
        assertEquals(sessionId, tm.sessionId)
    }

    private fun assertTrue(condition: Boolean) = org.junit.Assert.assertTrue(condition)
    private fun assertFalse(condition: Boolean) = org.junit.Assert.assertFalse(condition)
}
