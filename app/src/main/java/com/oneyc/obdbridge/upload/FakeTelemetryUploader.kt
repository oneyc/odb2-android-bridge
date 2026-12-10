package com.oneyc.obdbridge.upload

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers

/**
 * FakeTelemetryUploader — Simulates backend responses (success/error/retry).
 */
class FakeTelemetryUploader : TelemetryUploader {

    var shouldFail: Boolean = false
    var failWithRetryable: Boolean = true
    var uploadDelayMs: Long = 100
    var uploadAttempts: Int = 0
        private set
    val uploadedFrames: MutableList<TelemetryFrame> = mutableListOf()

    override fun uploadFrame(frame: TelemetryFrame): Single<UploadResult> = Single.fromCallable {
        uploadAttempts++
        Thread.sleep(uploadDelayMs)
        if (shouldFail) {
            val throwable = if (failWithRetryable) {
                java.io.IOException("Simulated 500 server error")
            } else {
                java.io.IOException("Simulated 401 unauthorized")
            }
            UploadResult.Failure(throwable, failWithRetryable)
        } else {
            uploadedFrames.add(frame)
            UploadResult.Success
        }
    }.subscribeOn(Schedulers.io())

    override fun uploadBatch(frames: List<TelemetryFrame>): Single<BatchUploadResult> = Single.fromCallable {
        Thread.sleep(uploadDelayMs)
        if (shouldFail) {
            BatchUploadResult(0, frames.size, frames)
        } else {
            uploadedFrames.addAll(frames)
            BatchUploadResult(frames.size, 0, emptyList())
        }
    }.subscribeOn(Schedulers.io())
}
