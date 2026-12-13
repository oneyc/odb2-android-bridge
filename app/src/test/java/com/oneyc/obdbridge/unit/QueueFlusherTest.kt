package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import com.oneyc.obdbridge.upload.FakeTelemetryUploader
import com.oneyc.obdbridge.upload.FlushResult
import com.oneyc.obdbridge.upload.FrameDao
import com.oneyc.obdbridge.upload.QueueFlusher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class QueueFlusherTest {

    private class InMemoryFrameDao : FrameDao {
        val frames = LinkedHashMap<UUID, TelemetryFrame>()

        override suspend fun insertFrame(frame: TelemetryFrame): Long {
            if (frames.containsKey(frame.frameId)) return -1
            frames[frame.frameId] = frame
            return 0
        }

        override suspend fun getPendingFrames(limit: Int): List<TelemetryFrame> =
            frames.values.take(limit)

        override suspend fun markUploaded(frameIds: List<UUID>): Int {
            var removed = 0
            frameIds.forEach { if (frames.remove(it) != null) removed++ }
            return removed
        }

        override suspend fun deleteUploadedOlderThan(days: Int): Int = 0

        override suspend fun countPending(): Int = frames.size
    }

    private fun frame(timestampUtcMs: Long) = TelemetryFrame(
        frameId = UUID.randomUUID(),
        sessionId = UUID.randomUUID(),
        timestampUtcMs = timestampUtcMs,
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
    fun `flush uploads pending frames and removes the accepted ones`() {
        val dao = InMemoryFrameDao()
        val first = frame(1_000)
        val second = frame(2_000)
        runBlocking { dao.insertFrame(first); dao.insertFrame(second) }
        val uploader = FakeTelemetryUploader().apply { uploadDelayMs = 0 }

        val result = QueueFlusher(dao, uploader).flush().blockingGet()

        assertEquals(FlushResult(uploaded = 2, failed = 0), result)
        assertTrue(dao.frames.isEmpty())
        assertEquals(listOf(first, second), uploader.uploadedFrames)
    }

    @Test
    fun `failed frames stay queued`() {
        val dao = InMemoryFrameDao()
        runBlocking { dao.insertFrame(frame(1_000)); dao.insertFrame(frame(2_000)) }
        val uploader = FakeTelemetryUploader().apply {
            uploadDelayMs = 0
            shouldFail = true
            failWithRetryable = false
        }

        val result = QueueFlusher(dao, uploader).flush().blockingGet()

        assertEquals(FlushResult(uploaded = 0, failed = 2), result)
        assertEquals(2, dao.frames.size)
    }

    @Test
    fun `a later flush drains frames left by a failure`() {
        val dao = InMemoryFrameDao()
        runBlocking { dao.insertFrame(frame(1_000)); dao.insertFrame(frame(2_000)) }
        val uploader = FakeTelemetryUploader().apply {
            uploadDelayMs = 0
            shouldFail = true
            failWithRetryable = false
        }
        val flusher = QueueFlusher(dao, uploader)
        assertEquals(FlushResult(0, 2), flusher.flush().blockingGet())

        uploader.shouldFail = false
        assertEquals(FlushResult(2, 0), flusher.flush().blockingGet())
        assertTrue(dao.frames.isEmpty())
    }

    @Test
    fun `respects the batch size`() {
        val dao = InMemoryFrameDao()
        runBlocking { repeat(5) { dao.insertFrame(frame(it.toLong())) } }
        val uploader = FakeTelemetryUploader().apply { uploadDelayMs = 0 }

        val result = QueueFlusher(dao, uploader, batchSize = 3).flush().blockingGet()

        assertEquals(FlushResult(3, 0), result)
        assertEquals(2, dao.frames.size)
    }
}
