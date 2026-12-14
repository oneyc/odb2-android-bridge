package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import com.oneyc.obdbridge.upload.NotConfiguredUploader
import com.oneyc.obdbridge.upload.UploadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class NotConfiguredUploaderTest {

    private fun frame() = TelemetryFrame(
        frameId = UUID.randomUUID(),
        sessionId = UUID.randomUUID(),
        timestampUtcMs = 1_000L,
        rpm = 900.0,
        speedKph = null,
        coolantTempC = null,
        throttlePosPct = null,
        latitude = null,
        longitude = null,
        gpsAccuracyM = null,
        gpsTimestampUtcMs = null,
        valuesJson = emptyMap()
    )

    @Test
    fun `never reports a fake success`() {
        val result = NotConfiguredUploader().uploadFrame(frame()).blockingGet()
        assertTrue(result is UploadResult.Failure)
        result as UploadResult.Failure
        assertFalse(result.retryable)
    }

    @Test
    fun `batch reports every frame as failed`() {
        val frames = listOf(frame(), frame())
        val result = NotConfiguredUploader().uploadBatch(frames).blockingGet()

        assertEquals(0, result.uploaded)
        assertEquals(2, result.failed)
        assertEquals(frames, result.failedFrames)
    }
}
