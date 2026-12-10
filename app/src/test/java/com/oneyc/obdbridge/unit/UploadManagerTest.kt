package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import com.oneyc.obdbridge.upload.FakeTelemetryUploader
import com.oneyc.obdbridge.upload.UploadManager
import com.oneyc.obdbridge.upload.UploadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class UploadManagerTest {

    private fun frame() = TelemetryFrame(
        frameId = UUID.randomUUID(),
        sessionId = UUID.randomUUID(),
        timestampUtcMs = 1_000L,
        rpm = 980.0,
        speedKph = 42.0,
        coolantTempC = null,
        throttlePosPct = null,
        latitude = null,
        longitude = null,
        gpsAccuracyM = null,
        gpsTimestampUtcMs = null,
        valuesJson = emptyMap()
    )

    @Test
    fun `successful upload does not retry`() {
        val fake = FakeTelemetryUploader().apply { uploadDelayMs = 0 }
        val manager = UploadManager(fake, maxRetries = 3, baseBackoffMs = 1)

        val result = manager.uploadFrame(frame()).blockingGet()

        assertTrue(result is UploadResult.Success)
        assertEquals(1, fake.uploadAttempts)
    }

    @Test
    fun `retryable failure retries up to maxRetries`() {
        val fake = FakeTelemetryUploader().apply {
            shouldFail = true
            failWithRetryable = true
            uploadDelayMs = 0
        }
        val manager = UploadManager(fake, maxRetries = 2, baseBackoffMs = 1)

        val result = manager.uploadFrame(frame()).blockingGet()

        assertTrue(result is UploadResult.Failure)
        assertTrue((result as UploadResult.Failure).retryable)
        // initial attempt + maxRetries retries
        assertEquals(3, fake.uploadAttempts)
    }

    @Test
    fun `non-retryable failure is not retried`() {
        val fake = FakeTelemetryUploader().apply {
            shouldFail = true
            failWithRetryable = false
            uploadDelayMs = 0
        }
        val manager = UploadManager(fake, maxRetries = 3, baseBackoffMs = 1)

        val result = manager.uploadFrame(frame()).blockingGet()

        assertTrue(result is UploadResult.Failure)
        assertEquals(1, fake.uploadAttempts)
    }
}
