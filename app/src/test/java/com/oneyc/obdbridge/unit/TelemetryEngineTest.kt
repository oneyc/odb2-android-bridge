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
import io.mockk.verify
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.schedulers.TestScheduler
import io.reactivex.rxjava3.processors.PublishProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID
import java.util.concurrent.TimeUnit

class TelemetryEngineTest {

    private lateinit var obdDataSource: ObdDataSource
    private lateinit var locationProvider: LocationProvider
    private lateinit var clock: FakeClock
    private lateinit var engine: TelemetryEngine

    private val now = 1_000_000_000_000L
    private val sessionId = UUID.randomUUID()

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
        engine.startSession(sessionId)
        // Seed one RPM reading (as the polling loop would).
        engine.ingest(Frame("f1", now, Pid.RPM, 980.0, "410C 0d74"))
    }

    private fun newEngineWithoutSession() = TelemetryEngine(
        obdDataSource = obdDataSource,
        locationProvider = locationProvider,
        clock = clock
    )

    @Test
    fun `frame carries the active session and unique frame ids`() {
        val first = engine.pollSingleFrame().blockingGet()
        val second = engine.pollSingleFrame().blockingGet()

        assertEquals(engine.sessionId, first.sessionId)
        assertEquals(sessionId, first.sessionId)
        assertNotEquals(first.frameId, second.frameId)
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
    fun `GPS is fresh at the 30 s boundary and stale just past it`() {
        every { locationProvider.lastKnownLocation } returns
            LocationReading(1.0, 2.0, 5.0f, now - 30_000)
        assertNotNull(engine.pollSingleFrame().blockingGet().latitude)

        every { locationProvider.lastKnownLocation } returns
            LocationReading(1.0, 2.0, 5.0f, now - 30_001)
        assertNull(engine.pollSingleFrame().blockingGet().latitude)
    }

    @Test
    fun `future GPS timestamps are rejected`() {
        every { locationProvider.lastKnownLocation } returns
            LocationReading(1.0, 2.0, 5.0f, now + 1)

        assertNull(engine.pollSingleFrame().blockingGet().latitude)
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
    fun `dropping stale PID readings prevents a timed-out value repeating forever`() {
        clock.advance(3_001)

        val frame = engine.pollSingleFrame().blockingGet()

        assertNull(frame.rpm)
        assertTrue(frame.valuesJson.isEmpty())
    }

    @Test
    fun `fast PID is fresh at the boundary and stale just past it`() {
        clock.advance(3_000)
        assertEquals(980.0, engine.pollSingleFrame().blockingGet().rpm!!, 0.001)

        clock.advance(1)
        assertNull(engine.pollSingleFrame().blockingGet().rpm)
    }

    @Test
    fun `slow PIDs use a longer freshness window than fast PIDs`() {
        engine.ingest(Frame("c", now, Pid.COOLANT_TEMP, 90.0, "4105 5a"))
        engine.ingest(Frame("t", now, Pid.THROTTLE_POS, 25.0, "4111 40"))
        // 6 s: RPM/speed (3 s budget) would be stale, but coolant/throttle (12 s) is still valid.
        clock.advance(6_000)

        val frame = engine.pollSingleFrame().blockingGet()

        assertNull(frame.rpm)
        assertEquals(90.0, frame.coolantTempC!!, 0.001)
        assertEquals(25.0, frame.throttlePosPct!!, 0.001)
    }

    @Test
    fun `fresh PIDs survive while stale PIDs are dropped`() {
        clock.advance(1_000)
        engine.ingest(Frame("f2", clock.nowUtcMs(), Pid.SPEED, 42.0, "410D 2a"))
        clock.advance(2_500) // RPM age 3500 ms → stale, speed age 2500 ms → fresh

        val frame = engine.pollSingleFrame().blockingGet()

        assertNull(frame.rpm)
        assertEquals(42.0, frame.speedKph!!, 0.001)
        assertFalse(frame.valuesJson.containsKey("RPM"))
        assertEquals("410D 2a", frame.valuesJson["SPEED"])
    }

    @Test
    fun `readings timestamped in the future are treated as stale`() {
        engine.ingest(Frame("future", now + 1, Pid.RPM, 1000.0, "410C 0fa0"))

        val frame = engine.pollSingleFrame().blockingGet()

        assertNull(frame.rpm)
    }

    @Test
    fun `startSession clears cached readings and the latest frame`() {
        every { obdDataSource.startPolling(any()) } returns Flowable.just(
            Frame("poll", now, Pid.RPM, 900.0, "410C 0384")
        ).concatWith(Flowable.never())
        engine.startPolling(10)
            .timeout(5, TimeUnit.SECONDS)
            .blockingFirst()
        assertNotNull(engine.latestFrame)

        val newSessionId = UUID.randomUUID()
        engine.startSession(newSessionId)

        assertNull(engine.latestFrame)
        val frame = engine.pollSingleFrame().blockingGet()
        assertNull(frame.rpm)
        assertTrue(frame.valuesJson.isEmpty())
        assertEquals(newSessionId, frame.sessionId)
    }

    @Test
    fun `endSession clears the matching session`() {
        engine.endSession(sessionId)

        assertNull(engine.sessionId)
        assertThrows(IllegalStateException::class.java) {
            engine.pollSingleFrame().blockingGet()
        }
    }

    @Test
    fun `endSession ignores a different session`() {
        engine.endSession(UUID.randomUUID())

        assertEquals(sessionId, engine.sessionId)
        assertEquals(sessionId, engine.pollSingleFrame().blockingGet().sessionId)
    }

    @Test
    fun `polling without an active session fails loudly`() {
        val noSession = newEngineWithoutSession()

        assertThrows(IllegalStateException::class.java) {
            noSession.pollSingleFrame().blockingGet()
        }
    }

    @Test
    fun `valuesJson contains raw OBD responses keyed by PID name`() {
        val frame = engine.pollSingleFrame().blockingGet()
        assertEquals("410C 0d74", frame.valuesJson["RPM"])
    }

    @Test
    fun `polling emits one fused frame per cycle`() {
        val raw = Flowable.just(
            Frame("a", now, Pid.RPM, 900.0, "x"),
            Frame("b", now, Pid.SPEED, 40.0, "y")
        ).concatWith(Flowable.never())
        every { obdDataSource.startPolling(any()) } returns raw

        val frame = engine.startPolling(10)
            .timeout(5, TimeUnit.SECONDS)
            .blockingFirst()
        assertNotNull(frame.rpm)
        assertTrue(frame.valuesJson.containsKey("RPM"))
    }

    @Test
    fun `stopPolling cancels the active polling subscription`() {
        val subject = PublishProcessor.create<Frame>()
        every { obdDataSource.startPolling(any()) } returns subject
        every { obdDataSource.stopPolling() } returns Completable.complete()
        val scheduler = TestScheduler()
        val syncEngine = TelemetryEngine(
            obdDataSource = obdDataSource,
            locationProvider = locationProvider,
            clock = clock,
            scheduler = scheduler
        )
        syncEngine.startSession(sessionId)

        syncEngine.startPolling(10).test()
        scheduler.triggerActions() // establish the subscription deterministically
        assertTrue(subject.hasSubscribers())

        syncEngine.stopPolling().blockingAwait()

        assertFalse(subject.hasSubscribers())
        verify(exactly = 1) { obdDataSource.stopPolling() }
    }

    @Test
    fun `stopPolling before any start is safe`() {
        every { obdDataSource.stopPolling() } returns Completable.complete()

        engine.stopPolling().blockingAwait()

        verify(exactly = 1) { obdDataSource.stopPolling() }
    }

    @Test
    fun `stopPolling twice is idempotent`() {
        val subject = PublishProcessor.create<Frame>()
        every { obdDataSource.startPolling(any()) } returns subject
        every { obdDataSource.stopPolling() } returns Completable.complete()
        val scheduler = TestScheduler()
        val syncEngine = TelemetryEngine(
            obdDataSource = obdDataSource,
            locationProvider = locationProvider,
            clock = clock,
            scheduler = scheduler
        )
        syncEngine.startSession(sessionId)
        syncEngine.startPolling(10).test()
        scheduler.triggerActions()

        syncEngine.stopPolling().blockingAwait()
        syncEngine.stopPolling().blockingAwait()

        assertFalse(subject.hasSubscribers())
    }

    @Test
    fun `onSample sees raw frames even before a session exists`() {
        val seen = mutableListOf<Frame>()
        every { obdDataSource.startPolling(any()) } returns Flowable.just(
            Frame("raw", now, Pid.RPM, 850.0, "410C 0d4a")
        )
        // TestScheduler only runs due tasks when advanced, so throttleLast cannot spin here.
        val scheduler = TestScheduler()
        val syncEngine = TelemetryEngine(
            obdDataSource = obdDataSource,
            locationProvider = locationProvider,
            clock = clock,
            scheduler = scheduler
        )

        val observer = syncEngine.startPolling(10) { seen += it }.test()
        scheduler.triggerActions()

        assertEquals(listOf("raw"), seen.map { it.frameId })
        assertFalse(syncEngine.hasSession)
        assertTrue(observer.values().isEmpty()) // no fused frame without a session
    }
}
