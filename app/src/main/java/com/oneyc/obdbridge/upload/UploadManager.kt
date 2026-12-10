package com.oneyc.obdbridge.upload

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import io.reactivex.rxjava3.core.Single
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * UploadManager — uploads frames with retry + exponential backoff.
 *
 * [TelemetryUploader] reports failures as [UploadResult.Failure] values (not Rx errors),
 * so retry is driven by inspecting the result rather than by `retryWhen`. Errors thrown by
 * the uploader are also converted to [UploadResult.Failure] and retried when retryable.
 */
class UploadManager(
    private val uploader: TelemetryUploader,
    private val maxRetries: Int = 3,
    private val baseBackoffMs: Long = 1_000L
) {

    fun uploadFrame(frame: TelemetryFrame): Single<UploadResult> =
        attempt { uploader.uploadFrame(frame) }

    fun uploadBatch(frames: List<TelemetryFrame>): Single<BatchUploadResult> =
        uploader.uploadBatch(frames)

    private fun attempt(call: () -> Single<UploadResult>): Single<UploadResult> =
        uploadOnce(call, attempt = 0)

    private fun uploadOnce(call: () -> Single<UploadResult>, attempt: Int): Single<UploadResult> =
        call()
            .onErrorReturn { throwable -> UploadResult.Failure(throwable, isRetryable(throwable)) }
            .flatMap { result ->
                val failure = result as? UploadResult.Failure
                if (failure != null && failure.retryable && attempt < maxRetries) {
                    val delay = backoffMs(attempt)
                    Single.timer(delay, TimeUnit.MILLISECONDS)
                        .flatMap { uploadOnce(call, attempt + 1) }
                } else {
                    Single.just(result)
                }
            }

    /** 2^attempt * base, e.g. 1s, 2s, 4s. */
    private fun backoffMs(attempt: Int): Long = baseBackoffMs * (1L shl attempt)

    private fun isRetryable(throwable: Throwable): Boolean {
        // Network/timeout-style failures are retryable. Explicit non-retryable statuses
        // (401, 4xx) are surfaced by the uploader with retryable=false and never reach here.
        if (throwable is IOException) return true
        val message = throwable.message.orEmpty()
        return message.contains("500") ||
            message.contains("502") ||
            message.contains("503") ||
            message.contains("504") ||
            message.contains("timeout", ignoreCase = true)
    }
}
