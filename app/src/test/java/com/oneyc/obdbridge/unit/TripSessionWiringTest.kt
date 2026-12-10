package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.core.FakeClock
import com.oneyc.obdbridge.gps.LocationProvider
import com.oneyc.obdbridge.obd.Frame
import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.obd.Pid
import com.oneyc.obdbridge.telemetry.TelemetryEngine
import com.oneyc.obdbridge.trip.TripManager
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Proves the single-owner contract: `TripManager` owns the session id and drives
 * `TelemetryEngine.startSession`/`endSession`, so every frame belongs to the trip.
 */
class TripSessionWiringTest {

    private val start = 1_000_000_000_000L

    @Test
    fun `trip session drives the engine session for the whole trip`() {
        val clock = FakeClock(start)
        val obd = mockk<ObdDataSource>(relaxed = true)
        val gps = mockk<LocationProvider>()
        every { gps.lastKnownLocation } returns null

        lateinit var engine: TelemetryEngine
        val trip = TripManager(
            clock = clock,
            onSessionStarted = { engine.startSession(it) },
            onSessionEnded = { engine.endSession(it) }
        )
        engine = TelemetryEngine(obd, gps, clock)

        val session = requireNotNull(trip.onConnected().sessionId)
        assertEquals(session, engine.sessionId)

        engine.ingest(Frame("f", clock.nowUtcMs(), Pid.RPM, 800.0, "410C 0c80"))
        assertEquals(session, engine.pollSingleFrame().blockingGet().sessionId)

        // Link loss then reconnect within the debounce window keeps the same session.
        trip.onDisconnected()
        clock.advance(10_000)
        trip.onReconnected()
        assertEquals(session, engine.sessionId)

        // Final disconnect, debounce expires, both sides drop the session.
        trip.onDisconnected()
        clock.advance(60_000)
        requireNotNull(trip.checkDebounceExpired())
        assertNull(trip.sessionId)
        assertFalse(engine.hasSession)
    }

    @Test
    fun `telemetry before connect starts the trip and the engine session`() {
        val clock = FakeClock(start)
        val obd = mockk<ObdDataSource>(relaxed = true)
        val gps = mockk<LocationProvider>()
        every { gps.lastKnownLocation } returns null

        lateinit var engine: TelemetryEngine
        val trip = TripManager(
            clock = clock,
            onSessionStarted = { engine.startSession(it) },
            onSessionEnded = { engine.endSession(it) }
        )
        engine = TelemetryEngine(obd, gps, clock)

        val event = trip.onTelemetryReceived()

        assertEquals(trip.sessionId, engine.sessionId)
        assertEquals(event.sessionId, engine.sessionId)
    }
}
