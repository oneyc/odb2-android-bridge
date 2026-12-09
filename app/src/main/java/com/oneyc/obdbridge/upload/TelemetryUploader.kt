package com.oneyc.obdbridge.upload

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import io.reactivex.rxjava3.core.Single

/**
 * Upload abstraction — testable with FakeTelemetryUploader.
 */
interface TelemetryUploader {
    fun uploadFrame(frame: TelemetryFrame): Single<UploadResult>
    fun uploadBatch(frames: List<TelemetryFrame>): Single<BatchUploadResult>
}

sealed class UploadResult {
    object Success : UploadResult()
    data class Failure(val throwable: Throwable, val retryable: Boolean) : UploadResult()
}

data class BatchUploadResult(
    val uploaded: Int,
    val failed: Int,
    val failedFrames: List<TelemetryFrame>
)
