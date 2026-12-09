package com.oneyc.obdbridge.upload

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import io.reactivex.rxjava3.core.Single
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * UploadManager — HTTP uploads (GET MVP / POST batch v2), batching, retries, backoff.
 */
class UploadManager(
    private val uploader: TelemetryUploader,
    private val maxRetries: Int = 3,
    private val baseBackoffMs: Long = 1_000L
) {

    fun uploadFrame(frame: TelemetryFrame): Single<UploadResult> =
        uploadWithRetry { uploader.uploadFrame(frame) }

    fun uploadBatch(frames: List<TelemetryFrame>): Single<BatchUploadResult> =
        uploader.uploadBatch(frames)

    private fun uploadWithRetry(call: () -> Single<UploadResult>): Single<UploadResult> {
        return call()
            .retryWhen { errors ->
                errors.zipWithIndex { throwable, attempt ->
                    if (attempt < maxRetries && isRetryable(throwable)) {
                        val delay = baseBackoffMs * (2L.pow(attempt.toInt()))
                        throwable to delay
                    } else {
                        throwable to -1L
                    }
                }
                .flatMap { (throwable, delay) ->
                    if (delay < 0) {
                        Single.error(throwable)
                    } else {
                        Single.timer(delay, TimeUnit.MILLISECONDS).toSingle()
                    }
                }
            }
            .onErrorReturn { throwable ->
                UploadResult.Failure(throwable, isRetryable(throwable))
            }
    }

    private fun isRetryable(throwable: Throwable): Boolean {
        // 5xx, network timeouts -> retryable; 401, 4xx client errors -> not retryable
        return throwable.message?.contains("500") == true ||
            throwable.message?.contains("timeout") == true ||
            throwable.message?.contains("network") == true
    }
}
