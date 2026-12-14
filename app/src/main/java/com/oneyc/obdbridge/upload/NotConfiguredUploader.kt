package com.oneyc.obdbridge.upload

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import io.reactivex.rxjava3.core.Single

/**
 * Real mode with missing backend configuration. Returns a *failure* (never a fake
 * success), so the [FrameArchiver] persists frames into the offline queue instead of
 * discarding them.
 */
class NotConfiguredUploader(
    private val reason: String = "Backend is not configured"
) : TelemetryUploader {

    override fun uploadFrame(frame: TelemetryFrame): Single<UploadResult> =
        Single.just(UploadResult.Failure(IllegalStateException(reason), retryable = false))

    override fun uploadBatch(frames: List<TelemetryFrame>): Single<BatchUploadResult> =
        Single.just(BatchUploadResult(uploaded = 0, failed = frames.size, failedFrames = frames))
}
