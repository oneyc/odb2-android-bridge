package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import com.oneyc.obdbridge.upload.BatchUploadResult
import com.oneyc.obdbridge.upload.HttpTelemetryUploader
import com.oneyc.obdbridge.upload.UploadConfig
import com.oneyc.obdbridge.upload.UploadHttpException
import com.oneyc.obdbridge.upload.UploadManager
import com.oneyc.obdbridge.upload.UploadResult
import io.reactivex.rxjava3.core.Single
import okhttp3.HttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Level 3 API contract tests (plan §8): real HTTP against MockWebServer.
 */
class HttpTelemetryUploaderTest {

    private lateinit var server: MockWebServer
    private lateinit var uploader: HttpTelemetryUploader

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        uploader = HttpTelemetryUploader { config() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun config(baseUrl: String = server.url("/").toString()) = UploadConfig(
        backendUrl = baseUrl,
        token = "test-token",
        eml = "driver@example.com"
    )

    private fun frame(
        rpm: Double? = 980.25,
        speedKph: Double? = 42.5,
        latitude: Double? = 51.5,
        longitude: Double? = -0.123456
    ) = TelemetryFrame(
        frameId = UUID.randomUUID(),
        sessionId = UUID.randomUUID(),
        timestampUtcMs = 1_700_000_000_000L,
        rpm = rpm,
        speedKph = speedKph,
        coolantTempC = null,
        throttlePosPct = null,
        latitude = latitude,
        longitude = longitude,
        gpsAccuracyM = null,
        gpsTimestampUtcMs = null,
        valuesJson = emptyMap()
    )

    /** Bounded wait so a broken upload fails the test instead of hanging CI. */
    private fun <T : Any> Single<T>.await(): T = timeout(5, TimeUnit.SECONDS).blockingGet()

    private fun nextRequest(): RecordedRequest =
        requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "expected an HTTP request" }

    private fun requestUrl(request: RecordedRequest): HttpUrl {
        val url = request.requestUrl
        assertNotNull(url)
        return url!!
    }

    private fun pathOf(request: RecordedRequest) = request.path?.substringBefore('?')

    @Test
    fun `sends documented GET parameters with bearer auth`() {
        server.enqueue(MockResponse().setResponseCode(200))
        val frame = frame()

        val result = uploader.uploadFrame(frame).await()

        assertTrue(result is UploadResult.Success)
        val request = nextRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/upload", pathOf(request))
        assertEquals("Bearer test-token", request.getHeader("Authorization"))

        val url = requestUrl(request)
        assertEquals("driver@example.com", url.queryParameter("eml"))
        assertEquals(frame.sessionId.toString(), url.queryParameter("session"))
        assertEquals(frame.frameId.toString(), url.queryParameter("frameId"))
        assertEquals("1700000000000", url.queryParameter("time"))
        assertEquals("980.25", url.queryParameter("kc"))
        assertEquals("42.5", url.queryParameter("kd"))
        assertEquals("51.5", url.queryParameter("kff1006"))
        assertEquals("-0.123456", url.queryParameter("kff1005"))
    }

    @Test
    fun `omits missing GPS parameters but still uploads`() {
        server.enqueue(MockResponse().setResponseCode(200))

        val result = uploader.uploadFrame(frame(latitude = null, longitude = null)).await()

        assertTrue(result is UploadResult.Success)
        val url = requestUrl(nextRequest())
        assertNull(url.queryParameter("kff1005"))
        assertNull(url.queryParameter("kff1006"))
        assertEquals("980.25", url.queryParameter("kc"))
    }

    @Test
    fun `omits non-finite or null readings without failing`() {
        server.enqueue(MockResponse().setResponseCode(200))

        val result = uploader.uploadFrame(
            frame(rpm = Double.NaN, speedKph = null)
        ).await()

        assertTrue(result is UploadResult.Success)
        val url = requestUrl(nextRequest())
        assertNull(url.queryParameter("kc"))
        assertNull(url.queryParameter("kd"))
    }

    @Test
    fun `sends zero readings instead of omitting them`() {
        server.enqueue(MockResponse().setResponseCode(200))

        uploader.uploadFrame(frame(rpm = 0.0, speedKph = 0.0)).await()

        val url = requestUrl(nextRequest())
        assertEquals("0", url.queryParameter("kc"))
        assertEquals("0", url.queryParameter("kd"))
    }

    @Test
    fun `percent-encodes special characters in eml`() {
        server.enqueue(MockResponse().setResponseCode(200))
        val uploader = HttpTelemetryUploader {
            config().copy(eml = "a+b c@example.com")
        }

        uploader.uploadFrame(frame()).await()

        val request = nextRequest()
        assertFalse(request.path.orEmpty().contains("a+b c"))
        assertEquals("a+b c@example.com", requestUrl(request).queryParameter("eml"))
    }

    @Test
    fun `base url with a path prefix is preserved`() {
        server.enqueue(MockResponse().setResponseCode(200))
        val prefixed = HttpTelemetryUploader {
            config(baseUrl = server.url("/base").toString())
        }

        prefixed.uploadFrame(frame()).await()

        assertEquals("/base/api/upload", pathOf(nextRequest()))
    }

    @Test
    fun `full endpoint url is not appended twice`() {
        server.enqueue(MockResponse().setResponseCode(200))
        val full = HttpTelemetryUploader {
            config(baseUrl = server.url("/api/upload/").toString())
        }

        full.uploadFrame(frame()).await()

        assertEquals("/api/upload", pathOf(nextRequest()))
    }

    @Test
    fun `401 is a non-retryable failure`() {
        server.enqueue(MockResponse().setResponseCode(401))

        val result = uploader.uploadFrame(frame()).await()

        val failure = result as UploadResult.Failure
        assertFalse(failure.retryable)
        assertEquals(401, (failure.throwable as UploadHttpException).statusCode)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `429 is a retryable failure`() {
        server.enqueue(MockResponse().setResponseCode(429))

        val failure = uploader.uploadFrame(frame()).await() as UploadResult.Failure

        assertTrue(failure.retryable)
        assertEquals(429, (failure.throwable as UploadHttpException).statusCode)
    }

    @Test
    fun `500 is a retryable failure`() {
        server.enqueue(MockResponse().setResponseCode(500))

        val failure = uploader.uploadFrame(frame()).await() as UploadResult.Failure

        assertTrue(failure.retryable)
        assertEquals(500, (failure.throwable as UploadHttpException).statusCode)
    }

    @Test
    fun `connection failure is retryable`() {
        // Nothing listens on port 1, so the call fails with an IOException.
        val offlineUploader = HttpTelemetryUploader {
            UploadConfig("http://127.0.0.1:1", "test-token", "driver@example.com")
        }

        val failure = offlineUploader.uploadFrame(frame()).await() as UploadResult.Failure

        assertTrue(failure.retryable)
        assertTrue(failure.throwable is java.io.IOException)
    }

    @Test
    fun `blank token fails fast without a request`() {
        val unconfigured = HttpTelemetryUploader { config().copy(token = "") }

        val failure = unconfigured.uploadFrame(frame()).await() as UploadResult.Failure

        assertFalse(failure.retryable)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `blank eml fails fast without a request`() {
        val unconfigured = HttpTelemetryUploader { config().copy(eml = "") }

        val failure = unconfigured.uploadFrame(frame()).await() as UploadResult.Failure

        assertFalse(failure.retryable)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `invalid backend url fails fast without a request`() {
        val unconfigured = HttpTelemetryUploader { config(baseUrl = "not a url") }

        val failure = unconfigured.uploadFrame(frame()).await() as UploadResult.Failure

        assertFalse(failure.retryable)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `upload config toString redacts the token`() {
        val text = config().copy(token = "super-secret").toString()

        assertFalse(text.contains("super-secret"))
        assertTrue(text.contains("<redacted>"))
    }

    @Test
    fun `batch falls back to one GET per frame and reports partial failure`() {
        server.enqueue(MockResponse().setResponseCode(200))
        server.enqueue(MockResponse().setResponseCode(500))
        val first = frame()
        val second = frame(rpm = 1200.0)

        val result = uploader.uploadBatch(listOf(first, second)).await()

        assertEquals(BatchUploadResult(1, 1, listOf(second)), result)
        assertEquals(2, server.requestCount)
        assertEquals(
            first.frameId.toString(),
            requestUrl(nextRequest()).queryParameter("frameId")
        )
        assertEquals(
            second.frameId.toString(),
            requestUrl(nextRequest()).queryParameter("frameId")
        )
    }

    @Test
    fun `upload manager does not retry an HTTP 401`() {
        server.enqueue(MockResponse().setResponseCode(401))
        val manager = UploadManager(uploader, maxRetries = 3, baseBackoffMs = 1)

        val result = manager.uploadFrame(frame()).await()

        assertTrue(result is UploadResult.Failure)
        assertFalse((result as UploadResult.Failure).retryable)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `upload manager retries an HTTP 500 then succeeds`() {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(200))
        val manager = UploadManager(uploader, maxRetries = 2, baseBackoffMs = 1)

        val result = manager.uploadFrame(frame()).await()

        assertTrue(result is UploadResult.Success)
        assertEquals(2, server.requestCount)
        assertEquals("Bearer test-token", nextRequest().getHeader("Authorization"))
        assertEquals("Bearer test-token", nextRequest().getHeader("Authorization"))
    }
}
