package com.oneyc.obdbridge.upload

import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.runBlocking

data class FlushResult(val uploaded: Int, val failed: Int)

/**
 * Drains the offline queue in timestamp order, deleting only frames the backend accepted.
 * Frames that fail stay queued for the next attempt.
 */
class QueueFlusher(
    private val queue: FrameDao,
    private val uploader: TelemetryUploader,
    private val batchSize: Int = 50
) {
    fun flush(): Single<FlushResult> = Single.fromCallable {
        val pending = runBlocking { queue.getPendingFrames(batchSize) }
        var uploaded = 0
        var failed = 0

        for (frame in pending) {
            when (uploader.uploadFrame(frame).blockingGet()) {
                UploadResult.Success -> {
                    runBlocking { queue.markUploaded(listOf(frame.frameId)) }
                    uploaded++
                }
                is UploadResult.Failure -> failed++
            }
        }

        FlushResult(uploaded = uploaded, failed = failed)
    }.subscribeOn(Schedulers.io())
}
