package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import com.oneyc.obdbridge.upload.ArchiveResult
import com.oneyc.obdbridge.upload.FakeTelemetryUploader
import com.oneyc.obdbridge.upload.FrameArchiver
import com.oneyc.obdbridge.upload.FrameDao
import com.oneyc.obdbridge.upload.UploadManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class FrameArchiverTest {

    private class InMemoryFrameDao : FrameDao {
        val frames = LinkedHashMap<UUID, TelemetryFrame>()
        override suspend fun insertFrame(frame: TelemetryFrame): Long {
            if (frames.containsKey(frame.frameId)) return -1
            frames[frame.frameId] = frame
            return 0
        }
        override suspend fun getPendingFrames(limit: Int) = frames.values.take(limit)
        override suspend fun markUploaded(frameIds: List<UUID>): Int {
            var n = 0
            frameIds.forEach { if (frames.remove(it) != null) n++ }
            return n
        }
        override suspend fun deleteUploadedOlderThan(days: Int) = 0
        override suspend fun countPending() = frames.size
    }

    private fun frame() = TelemetryFrame(
        frameId = UUID.randomUUID(),
        sessionId = UUID.randomUUID(),
        timestampUtcMs = 1_000L,
        rpm = 900.0,
        speedKph = 40.0,
        coolantTempC = null,
        throttlePosPct = null,
        latitude = null,
        longitude = null,
        gpsAccuracyM = null,
        gpsTimestampUtcMs = null,
        valuesJson = emptyMap()
    )

    @Test
    fun `successful upload is not queued`() {
        val queue = InMemoryFrameDao()
        val uploader = FakeTelemetryUploader().apply { uploadDelayMs = 0 }
        val archiver = FrameArchiver(UploadManager(uploader, maxRetries = 0), queue)
        val frame = frame()

        val result = archiver.archive(frame).blockingGet()

        assertEquals(ArchiveResult.Uploaded, result)
        assertTrue(queue.frames.isEmpty())
        assertEquals(listOf(frame), uploader.uploadedFrames)
    }

    @Test
    fun `failed upload is queued`() {
        val queue = InMemoryFrameDao()
        val uploader = FakeTelemetryUploader().apply {
            uploadDelayMs = 0
            shouldFail = true
            failWithRetryable = true
        }
        val archiver = FrameArchiver(UploadManager(uploader, maxRetries = 0), queue)
        val frame = frame()

        val result = archiver.archive(frame).blockingGet()

        assertEquals(ArchiveResult.Queued, result)
        assertEquals(1, queue.frames.size)
        assertEquals(frame, queue.frames.values.single())
    }

    @Test
    fun `a thrown upload error is also queued`() {
        val queue = InMemoryFrameDao()
        val throwing = object : com.oneyc.obdbridge.upload.TelemetryUploader {
            override fun uploadFrame(frame: TelemetryFrame) =
                io.reactivex.rxjava3.core.Single.error<com.oneyc.obdbridge.upload.UploadResult>(
                    java.io.IOException("offline")
                )
            override fun uploadBatch(frames: List<TelemetryFrame>) =
                io.reactivex.rxjava3.core.Single.error<com.oneyc.obdbridge.upload.BatchUploadResult>(
                    java.io.IOException("offline")
                )
        }
        val archiver = FrameArchiver(UploadManager(throwing, maxRetries = 0), queue)
        val frame = frame()

        val result = archiver.archive(frame).blockingGet()

        assertEquals(ArchiveResult.Queued, result)
        assertEquals(1, queue.frames.size)
    }
}
