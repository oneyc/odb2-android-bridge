package com.oneyc.obdbridge.upload

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.TimeUnit

/**
 * Values injected from [com.oneyc.obdbridge.settings.AppSettings] at call time,
 * so a settings change is picked up without rebuilding the uploader.
 */
data class UploadConfig(
    val backendUrl: String,
    val token: String,
    val eml: String
) {
    /** Keep the token out of logs/crash reports if this is ever printed. */
    override fun toString(): String =
        "UploadConfig(backendUrl=$backendUrl, token=<redacted>, eml=$eml)"
}

/**
 * Non-2xx response from the backend. Never carries the token or URL.
 *
 * Always returned as a value inside [UploadResult.Failure] and never thrown,
 * so it must not be interpreted as a retry signal.
 */
class UploadHttpException(val statusCode: Int) :
    RuntimeException("Upload failed with HTTP $statusCode")

/**
 * MVP uploader for TorqueDash-Next (`GET /api/upload`, plan §5.1).
 *
 * Sends exactly one GET per frame with the documented query parameters:
 * `eml`, `session`, `frameId`, `time`, `kc` (RPM), `kd` (speed kph),
 * `kff1005` (longitude), `kff1006` (latitude). Parameters without a value
 * are omitted, so a frame with no GPS fix still uploads.
 *
 * Note: coolant/throttle (`k5`/`k11` in Torque naming) and the raw
 * [TelemetryFrame.valuesJson] bag are not part of the documented MVP GET
 * contract; they belong to the v2 `POST /api/upload/batch` payload.
 */
class HttpTelemetryUploader(
    private val client: OkHttpClient = defaultClient(),
    private val scheduler: Scheduler = Schedulers.io(),
    private val configProvider: () -> UploadConfig
) : TelemetryUploader {

    /**
     * Network/timeout errors are retryable; everything else is not.
     * HTTP status classification happens in [uploadBlocking] and is returned
     * as an [UploadResult.Failure] rather than thrown.
     */
    override fun uploadFrame(frame: TelemetryFrame): Single<UploadResult> =
        Single.fromCallable { uploadBlocking(frame) }
            .subscribeOn(scheduler)
            .onErrorReturn { throwable ->
                UploadResult.Failure(throwable, retryable = throwable is IOException)
            }

    /**
     * The MVP has no batch endpoint, so this falls back to one GET per frame,
     * preserving order and reporting partial failures. Each frame goes through
     * [uploadFrame]; caller-side retry stays in [UploadManager].
     */
    override fun uploadBatch(frames: List<TelemetryFrame>): Single<BatchUploadResult> =
        Single.defer {
            Observable.fromIterable(frames)
                .concatMapSingle { frame -> uploadFrame(frame) }
                .toList()
                .map { results ->
                    val failedFrames = frames.filterIndexed { index, _ ->
                        results[index] is UploadResult.Failure
                    }
                    BatchUploadResult(
                        uploaded = frames.size - failedFrames.size,
                        failed = failedFrames.size,
                        failedFrames = failedFrames
                    )
                }
        }

    private fun uploadBlocking(frame: TelemetryFrame): UploadResult {
        val config = configProvider()
        if (config.token.isBlank()) {
            return configurationError("Upload token is not configured")
        }
        if (config.eml.isBlank()) {
            return configurationError("eml is not configured")
        }
        val url = buildUrl(config, frame)
            ?: return configurationError("Backend URL is not configured or invalid")

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.token}")
            .get()
            .build()

        return client.newCall(request).execute().use { response ->
            if (response.isSuccessful) {
                UploadResult.Success
            } else {
                UploadResult.Failure(
                    UploadHttpException(response.code),
                    retryable = isRetryableStatus(response.code)
                )
            }
        }
    }

    private fun buildUrl(config: UploadConfig, frame: TelemetryFrame): HttpUrl? {
        val base = config.backendUrl.trim().toHttpUrlOrNull() ?: return null
        val builder = base.newBuilder()
            .encodedPath(endpointBasePath(base.encodedPath))
            .addPathSegments(ENDPOINT_PATH)

        fun addParam(name: String, value: String?) {
            if (!value.isNullOrBlank()) {
                builder.addQueryParameter(name, value)
            }
        }

        addParam("eml", config.eml)
        addParam("session", frame.sessionId.toString())
        addParam("frameId", frame.frameId.toString())
        addParam("time", frame.timestampUtcMs.toString())
        addParam("kc", frame.rpm?.toQueryValue())
        addParam("kd", frame.speedKph?.toQueryValue())
        addParam("kff1005", frame.longitude?.toQueryValue())
        addParam("kff1006", frame.latitude?.toQueryValue())
        return builder.build()
    }

    private fun configurationError(message: String): UploadResult =
        UploadResult.Failure(IllegalStateException(message), retryable = false)

    companion object {
        private const val ENDPOINT_PATH = "api/upload"

        /**
         * Accepts an origin (`http://host:3000`), a path prefix
         * (`http://host/base`), or the full endpoint URL with or without a
         * trailing slash, without doubling `/api/upload` when it is already
         * present.
         */
        private fun endpointBasePath(encodedPath: String): String {
            val normalized = encodedPath.trimEnd('/')
            val suffix = "/$ENDPOINT_PATH"
            return if (normalized.endsWith(suffix)) {
                normalized.removeSuffix(suffix).ifEmpty { "/" }
            } else {
                normalized.ifEmpty { "/" }
            }
        }

        private fun isRetryableStatus(code: Int): Boolean = when {
            code == 408 || code == 429 -> true
            code in 500..599 -> true
            else -> false // 4xx (auth, bad frame) will not succeed on retry
        }

        /**
         * Mongo-style scientific notation / locale-dependent separators would
         * break the backend parser, so format explicitly.
         */
        private fun Double.toQueryValue(): String? =
            if (isFinite()) {
                BigDecimal.valueOf(this).stripTrailingZeros().toPlainString()
            } else {
                null
            }

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
