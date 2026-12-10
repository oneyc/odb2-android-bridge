package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.core.FakeClock
import com.oneyc.obdbridge.gps.LocationProvider
import com.oneyc.obdbridge.gps.LocationReading
import com.oneyc.obdbridge.obd.Frame
import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.obd.Pid
import com.oneyc.obdbridge.telemetry.TelemetryEngine
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TelemetryEngineTest {

    private lateinit var obdDataSource: ObdDataSource
    private lateinit var locationProvider: LocationProvider
    private lateinit var clock: FakeClock
    private lateinit var engine: TelemetryEngine

    private val now = 1_000_000_000_000L

    @Before
    fun setUp() {
        obdDataSource = mockk(relaxed = true)
        locationProvider = mockk()
        clock = FakeClock(now)

        every { locationProvider.lastKnownLocation } returns
            LocationReading(37.7749, -122.4194, 10.0f, now)

        engine = TelemetryEngine(
            obdDataSource = obdDataSource,
            locationProvider = locationProvider,
            clock = clock
        )
        // Seed one RPM reading (as the polling loop would).
        engine.ingest(Frame("f1", now, Pid.RPM, 980.0, "410C 0d74"))
    }

    @Test
    fun `buildFrame assigns UUID frameId and sessionId`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertNotNull(frame.frameId)
        assertNotNull(frame.sessionId)
    }

    @Test
    fun `buildFrame uses UTC timestamp from clock`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertEquals(now, frame.timestampUtcMs)
    }

    @Test
    fun `buildFrame fuses RPM from ingested reading`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertEquals(980.0, frame.rpm!!, 0.001)
    }

    @Test
    fun `buildFrame fuses GPS when fresh and accurate`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertEquals(37.7749, frame.latitude!!, 0.0001)
        assertEquals(-122.4194, frame.longitude!!, 0.0001)
        assertEquals(10.0f, frame.gpsAccuracyM!!, 0.001f)
        assertEquals(now, frame.gpsTimestampUtcMs)
    }

    @Test
    fun `buildFrame rejects stale GPS older than 30s`() {
        every { locationProvider.lastKnownLocation } returns
            LocationReading(51.5, -0.123, 5.0f, now - 31_000)

        val frame = engine.pollSingleFrame().blockingGet()
        assertNull(frame.latitude)
        assertNull(frame.longitude)
        assertNull(frame.gpsAccuracyM)
        assertNull(frame.gpsTimestampUtcMs)
    }

    @Test
    fun `buildFrame rejects GPS beyond accuracy threshold`() {
        // Default threshold (plan §14) is 50 m.
        every { locationProvider.lastKnownLocation } returns
            LocationReading(51.5, -0.123, 75.0f, now)

        val frame = engine.pollSingleFrame().blockingGet()
        assertNull(frame.latitude)
        assertNull(frame.longitude)
    }

    @Test
    fun `buildFrame accepts GPS at accuracy boundary`() {
        every { locationProvider.lastKnownLocation } returns
            LocationReading(51.5, -0.123, 50.0f, now)

        val frame = engine.pollSingleFrame().blockingGet()
        assertNotNull(frame.latitude)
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
        assertNotEquals(first, engine.sessionId)
    }

    @Test
    fun `startSession with explicit id is adopted`() {
        val id = java.util.UUID.randomUUID()
        engine.startSession(id)
        assertEquals(id, engine.sessionId)
        assertEquals(id, engine.pollSingleFrame().blockingGet().sessionId)
    }

    @Test
    fun `valuesJson contains raw OBD responses keyed by PID name`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertEquals("410C 0d74", frame.valuesJson["RPM"])
    }

    @Test
    fun `polling emits one fused frame per cycle`() {
        val raw = io.reactivex.rxjava3.core.Flowable.just(
            Frame("a", now, Pid.RPM, 900.0, "x"),
            Frame("b", now, Pid.SPEED, 40.0, "y")
        ).concatWith(io.reactivex.rxjava3.core.Flowable.never())
        every { obdDataSource.startPolling(any()) } returns raw

        val frame = engine.startPolling(10).blockingFirst()
        assertNotNull(frame.rpm)
        assertTrue(frame.valuesJson.containsKey("RPM"))
    }
}
