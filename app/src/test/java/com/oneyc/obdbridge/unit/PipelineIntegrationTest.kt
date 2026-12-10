package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.core.FakeClock
import com.oneyc.obdbridge.gps.FakeLocationProvider
import com.oneyc.obdbridge.obd.FakeObdDataSource
import com.oneyc.obdbridge.obd.Frame
import com.oneyc.obdbridge.obd.Pid
import com.oneyc.obdbridge.telemetry.TelemetryEngine
import com.oneyc.obdbridge.trip.TripManager
import com.oneyc.obdbridge.upload.HttpTelemetryUploader
import com.oneyc.obdbridge.upload.UploadConfig
import com.oneyc.obdbridge.upload.UploadManager
import com.oneyc.obdbridge.upload.UploadResult
import okhttp3.HttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Level 2 pipeline test (plan §8): fake OBD + GPS → [TelemetryEngine] → trip session →
 * [HttpTelemetryUploader] → real HTTP (MockWebServer). No device, no backend, no Bluetooth.
 */
class PipelineIntegrationTest {

    private lateinit var server: MockWebServer
    private val now = 1_000_000_000_000L
    private val clock = FakeClock(now)
    private val obd = FakeObdDataSource(clock)
    private val gps = FakeLocationProvider(clock)

    private lateinit var engine: TelemetryEngine
    private lateinit var trip: TripManager

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()

        engine = TelemetryEngine(obd, gps, clock)
        trip = TripManager(
            clock = clock,
            onSessionStarted = { engine.startSession(it) },
            onSessionEnded = { engine.endSession(it) }
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun uploader() = HttpTelemetryUploader {
        UploadConfig(
            backendUrl = server.url("/").toString(),
            token = "pipeline-token",
            eml = "driver@example.com"
        )
    }

    private fun nextRequest(): RecordedRequest =
        requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "expected an upload request" }

    private fun requestUrl(request: RecordedRequest): HttpUrl =
        requireNotNull(request.requestUrl)

    private fun ingestSample() {
        val rpm = obd.pollPid(Pid.RPM).blockingGet()
        val speed = obd.pollPid(Pid.SPEED).blockingGet()
        engine.ingest(Frame(UUID.randomUUID().toString(), rpm.timestampMs, Pid.RPM, rpm.value, rpm.rawResponse))
        engine.ingest(Frame(UUID.randomUUID().toString(), speed.timestampMs, Pid.SPEED, speed.value, speed.rawResponse))
    }

    @Test
    fun `fake telemetry frame uploads with the trip session and GPS`() {
        gps.setLocation(51.5, -0.123456, accuracy = 5.0f)
        val session = requireNotNull(trip.onConnected().sessionId)
        ingestSample()
        val frame = engine.pollSingleFrame().blockingGet()

        server.enqueue(MockResponse().setResponseCode(200))
        val result = UploadManager(uploader(), maxRetries = 0)
            .uploadFrame(frame)
            .blockingGet()

        assertTrue(result is UploadResult.Success)
        val request = nextRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/upload", request.path?.substringBefore('?'))
        assertEquals("Bearer pipeline-token", request.getHeader("Authorization"))

        val url = requestUrl(request)
        assertEquals("driver@example.com", url.queryParameter("eml"))
        assertEquals(session.toString(), url.queryParameter("session"))
        assertEquals(frame.sessionId.toString(), url.queryParameter("session"))
        assertEquals(frame.frameId.toString(), url.queryParameter("frameId"))
        assertEquals(now.toString(), url.queryParameter("time"))
        assertEquals(frame.rpm!!, url.queryParameter("kc")!!.toDouble(), 1e-9)
        assertEquals(frame.speedKph!!, url.queryParameter("kd")!!.toDouble(), 1e-9)
        assertEquals(51.5, url.queryParameter("kff1006")!!.toDouble(), 1e-9)
        assertEquals(-0.123456, url.queryParameter("kff1005")!!.toDouble(), 1e-9)
    }

    @Test
    fun `frame without a GPS fix still uploads`() {
        requireNotNull(trip.onConnected().sessionId)
        ingestSample()
        val frame = engine.pollSingleFrame().blockingGet()
        assertNull(frame.latitude)

        server.enqueue(MockResponse().setResponseCode(200))
        val result = UploadManager(uploader(), maxRetries = 0)
            .uploadFrame(frame)
            .blockingGet()

        assertTrue(result is UploadResult.Success)
        val url = requestUrl(nextRequest())
        assertNotNull(url.queryParameter("kc"))
        assertNull(url.queryParameter("kff1005"))
        assertNull(url.queryParameter("kff1006"))
    }

    @Test
    fun `server error surfaces as a non-success after the retry budget`() {
        requireNotNull(trip.onConnected().sessionId)
        ingestSample()
        val frame = engine.pollSingleFrame().blockingGet()
        server.enqueue(MockResponse().setResponseCode(500))

        val result = UploadManager(uploader(), maxRetries = 0)
            .uploadFrame(frame)
            .blockingGet()

        val failure = result as UploadResult.Failure
        assertTrue(failure.retryable)
        assertEquals(1, server.requestCount)
    }
}
