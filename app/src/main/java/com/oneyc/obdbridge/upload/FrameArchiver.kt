package com.oneyc.obdbridge.upload

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import kotlinx.coroutines.runBlocking

sealed interface ArchiveResult {
    data object Uploaded : ArchiveResult
    data object Queued : ArchiveResult
}

/**
 * Upload a frame immediately; if the backend is unavailable (or rejects it for a retryable
 * reason), persist it to the offline queue instead of losing it.
 */
class FrameArchiver(
    private val uploader: UploadManager,
    private val queue: FrameDao,
    private val scheduler: Scheduler = Schedulers.io()
) {
    fun archive(frame: TelemetryFrame): Single<ArchiveResult> =
        uploader.uploadFrame(frame)
            .flatMap { result ->
                when (result) {
                    UploadResult.Success -> Single.just<ArchiveResult>(ArchiveResult.Uploaded)
                    is UploadResult.Failure -> enqueue(frame)
                }
            }
            .onErrorResumeNext { _: Throwable -> enqueue(frame) }
            .subscribeOn(scheduler)

    private fun enqueue(frame: TelemetryFrame): Single<ArchiveResult> =
        Single.fromCallable<ArchiveResult> {
            runBlocking { queue.insertFrame(frame) }
            ArchiveResult.Queued
        }.subscribeOn(scheduler)
}
