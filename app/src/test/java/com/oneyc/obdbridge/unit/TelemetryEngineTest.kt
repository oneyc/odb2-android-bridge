package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.obd.Frame
import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.obd.Pid
import com.oneyc.obdbridge.obd.PidReading
import com.oneyc.obdbridge.gps.LocationProvider
import com.oneyc.obdbridge.gps.LocationReading
import com.oneyc.obdbridge.di.FakeClock
import com.oneyc.obdbridge.telemetry.TelemetryEngine
import io.mockk.mockk
import io.reactivex.rxjava3.core.Flowable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

class TelemetryEngineTest {

    private lateinit var obdDataSource: ObdDataSource
    private lateinit var locationProvider: LocationProvider
    private lateinit var clock: FakeClock
    private lateinit var engine: TelemetryEngine

    @Before
    fun setUp() {
        // obd-java style mock: startPolling returns a Flowable of raw OBD frames
        obdDataSource = mockk {
            every { startPolling(any()) } returns Flowable.just(
                Frame("f1", 1000, Pid.RPM, 980.0, "410C 0d74")
            )
        }
        locationProvider = mockk {
            every { lastKnownLocation } returns LocationReading(37.7749, -122.4194, 10.0f, 1000)
        }
        clock = FakeClock().also { it.currentTimeMillis = 1_000_000_000_000L }
        engine = TelemetryEngine(obdDataSource, locationProvider, clock)
    }

    @Test
    fun `buildFrame assigns UUID frameId and sessionId`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertNotNull(frame.frameId)
        assertNotNull(frame.sessionId)
        assertTrue(frame.frameId is UUID)
        assertTrue(frame.sessionId is UUID)
    }

    @Test
    fun `buildFrame uses UTC timestamp from clock`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertEquals(1_000_000_000_000L, frame.timestampUtcMs)
    }

    @Test
    fun `buildFrame fuses RPM from latest OBD reading`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertEquals(980.0, frame.rpm, 0.001)
    }

    @Test
    fun `buildFrame fuses GPS when fresh and accurate`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertEquals(37.7749, frame.latitude, 0.0001)
        assertEquals(-122.4194, frame.longitude, 0.0001)
        assertEquals(10.0f, frame.gpsAccuracyM, 0.001)
        assertEquals(1000L, frame.gpsTimestampUtcMs)
    }

    @Test
    fun `buildFrame rejects stale GPS older than 30s`() {
        val now = clock.nowUtcMs()
        val staleGps = LocationReading(51.5, -0.123, 5.0f, now - 31_000)
        every { locationProvider.lastKnownLocation } returns staleGps

        val frame = engine.pollSingleFrame().blockingGet()
        assertNull(frame.latitude)
        assertNull(frame.longitude)
        assertNull(frame.gpsAccuracyM)
        assertNull(frame.gpsTimestampUtcMs)
    }

    @Test
    fun `buildFrame rejects GPS with accuracy over 100m`() {
        val now = clock.nowUtcMs()
        val inaccurateGps = LocationReading(51.5, -0.123, 150.0f, now)
        every { locationProvider.lastKnownLocation } returns inaccurateGps

        val frame = engine.pollSingleFrame().blockingGet()
        assertNull(frame.latitude)
        assertNull(frame.longitude)
    }

    @Test
    fun `buildFrame handles null GPS gracefully`() {
        every { locationProvider.lastKnownLocation } returns null

        val frame = engine.pollSingleFrame().blockingGet()
        assertNull(frame.latitude)
        assertNull(frame.longitude)
        assertNotNull(frame.rpm) // OBD still works without GPS
    }

    @Test
    fun `startSession generates new sessionId`() {
        val first = engine.sessionId
        engine.startSession()
        val second = engine.sessionId
        assertTrue(first != second)
    }

    @Test
    fun `valuesJson contains raw OBD responses keyed by PID`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertEquals("410C 0d74", frame.valuesJson[Pid.RPM.toString()])
    }
}
