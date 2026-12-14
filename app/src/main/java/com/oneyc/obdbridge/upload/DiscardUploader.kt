package com.oneyc.obdbridge.upload

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import io.reactivex.rxjava3.core.Single

/**
 * Demo mode with no backend configured: frames are intentionally discarded (and never
 * queued, which would pollute the real offline queue). The service labels this clearly.
 */
class DiscardUploader : TelemetryUploader {

    override fun uploadFrame(frame: TelemetryFrame): Single<UploadResult> =
        Single.just(UploadResult.Success)

    override fun uploadBatch(frames: List<TelemetryFrame>): Single<BatchUploadResult> =
        Single.just(BatchUploadResult(uploaded = frames.size, failed = 0, failedFrames = emptyList()))
}
