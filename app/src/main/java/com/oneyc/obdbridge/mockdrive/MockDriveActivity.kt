package com.oneyc.obdbridge.mockdrive

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.oneyc.obdbridge.R
import com.oneyc.obdbridge.BuildConfig
import com.oneyc.obdbridge.databinding.ActivityMockDriveBinding
import com.oneyc.obdbridge.di.Injection
import com.oneyc.obdbridge.gps.FakeLocationProvider
import com.oneyc.obdbridge.obd.FakeObdDataSource
import com.oneyc.obdbridge.telemetry.TelemetryEngine
import com.oneyc.obdbridge.telemetry.TelemetryFrame
import com.oneyc.obdbridge.trip.TripManager
import com.oneyc.obdbridge.upload.HttpTelemetryUploader
import com.oneyc.obdbridge.upload.UploadConfig
import com.oneyc.obdbridge.upload.UploadManager
import com.oneyc.obdbridge.upload.UploadResult
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.schedulers.Schedulers
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Debug harness: drives the real TelemetryEngine/TripManager from a simulated OBD dongle
 * and GPS, and shows the fused frames live. No Bluetooth, no vehicle, no backend.
 */
class MockDriveActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMockDriveBinding
    private lateinit var engine: TelemetryEngine
    private lateinit var trip: TripManager
    private val gps = FakeLocationProvider()

    private var polling: Disposable? = null
    private var frameCount = 0
    private var sessionId: String? = null

    private var uploadManager: UploadManager? = null
    private var uploadConfigured = false
    private val uploadInFlight = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMockDriveBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Always fake here: this screen is a hardware-free harness.
        val obd = FakeObdDataSource()
        engine = TelemetryEngine(obd, gps)
        trip = TripManager(
            onSessionStarted = { engine.startSession(it) },
            onSessionEnded = { engine.endSession(it) }
        )

        binding.startButton.setOnClickListener { startDrive() }
        binding.stopButton.setOnClickListener { stopDrive(endTrip = true) }
        renderIdle()
        configureUploader()
    }

    /** Uploads frames when the backend URL/token/eml are stored; otherwise shows a hint. */
    private fun configureUploader() {
        // Release builds must never send simulated frames to a real backend.
        if (!BuildConfig.DEBUG) {
            binding.uploadValue.text = getString(R.string.mock_upload_disabled)
            return
        }
        if (!Injection.isInitialized) {
            binding.uploadValue.text = getString(R.string.mock_upload_not_configured)
            return
        }
        val settings = runCatching { Injection.settings }.getOrNull()
        if (settings == null) {
            binding.uploadValue.text = getString(R.string.mock_upload_not_configured)
            return
        }
        uploadConfigured = settings.backendUrl.isNotBlank() &&
            settings.eml.isNotBlank() &&
            settings.uploadToken.isNotBlank()
        if (uploadConfigured) {
            val uploader = HttpTelemetryUploader {
                UploadConfig(
                    backendUrl = settings.backendUrl,
                    token = settings.uploadToken,
                    eml = settings.eml
                )
            }
            uploadManager = UploadManager(uploader, maxRetries = 2, baseBackoffMs = 500)
            binding.uploadValue.text = getString(R.string.mock_upload_ready)
        } else {
            binding.uploadValue.text = getString(R.string.mock_upload_not_configured)
        }
    }

    private fun startDrive() {
        if (polling != null) return
        val session = trip.onConnected().sessionId
        sessionId = session?.toString()
        gps.setLocation(LAT, LON, accuracy = 5.0f)
        frameCount = 0

        val intervalMs = if (Injection.isInitialized) {
            Injection.settings.pollingIntervalMs
        } else {
            DEFAULT_POLL_MS
        }

        polling = engine.startPolling(intervalMs) { trip.onTelemetryReceived() }
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { frame -> frameCount++; render(frame) },
                { error ->
                    binding.status.text = getString(
                        R.string.mock_status_error,
                        error.message.orEmpty()
                    )
                    setRunning(false)
                }
            )

        binding.status.text = getString(R.string.mock_status_running, sessionId.orEmpty())
        setRunning(true)
    }

    private fun stopDrive(endTrip: Boolean) {
        polling?.dispose()
        polling = null
        uploadInFlight.set(false)
        if (endTrip) trip.onDisconnected()
        engine.stopPolling().subscribeOn(Schedulers.io()).subscribe()
        binding.status.text = getString(R.string.mock_status_stopped)
        setRunning(false)
    }

    private fun renderIdle() {
        binding.sessionValue.text = getString(R.string.mock_none)
        binding.rpmValue.text = getString(R.string.mock_none)
        binding.speedValue.text = getString(R.string.mock_none)
        binding.coolantValue.text = getString(R.string.mock_none)
        binding.throttleValue.text = getString(R.string.mock_none)
        binding.gpsValue.text = getString(R.string.mock_none)
        binding.framesValue.text = "0"
        binding.status.text = getString(R.string.mock_status_idle)
        setRunning(false)
    }

    private fun render(frame: TelemetryFrame) {
        binding.sessionValue.text = frame.sessionId.toString().take(8)
        binding.rpmValue.text = format(frame.rpm, "%.0f")
        binding.speedValue.text = format(frame.speedKph, "%.1f")
        binding.coolantValue.text = format(frame.coolantTempC, "%.0f")
        binding.throttleValue.text = format(frame.throttlePosPct, "%.0f")
        binding.gpsValue.text = if (frame.latitude != null && frame.longitude != null) {
            String.format(Locale.US, "%.5f, %.5f", frame.latitude, frame.longitude)
        } else {
            getString(R.string.mock_no_fix)
        }
        binding.framesValue.text = frameCount.toString()
        uploadFrame(frame)
    }

    private fun uploadFrame(frame: TelemetryFrame) {
        val manager = uploadManager ?: return
        // Drop frames while an upload (with retries) is in flight so a slow/offline
        // backend does not queue up at the 2 Hz poll rate.
        if (!uploadInFlight.compareAndSet(false, true)) return
        manager.uploadFrame(frame)
            .subscribeOn(Schedulers.io())
            .subscribe(
                { result ->
                    uploadInFlight.set(false)
                    runOnUiThread { renderUpload(result) }
                },
                { error ->
                    uploadInFlight.set(false)
                    runOnUiThread { renderUpload(UploadResult.Failure(error, retryable = true)) }
                }
            )
    }

    private fun renderUpload(result: UploadResult) {
        binding.uploadValue.text = when (result) {
            UploadResult.Success -> getString(R.string.mock_upload_ok)
            is UploadResult.Failure ->
                if (result.retryable) {
                    getString(R.string.mock_upload_failed_retryable)
                } else {
                    getString(R.string.mock_upload_failed)
                }
        }
    }

    private fun format(value: Double?, pattern: String): String =
        if (value == null) getString(R.string.mock_none) else String.format(Locale.US, pattern, value)

    private fun setRunning(running: Boolean) {
        binding.startButton.isEnabled = !running
        binding.stopButton.isEnabled = running
    }

    override fun onDestroy() {
        stopDrive(endTrip = false)
        super.onDestroy()
    }

    private companion object {
        const val LAT = 51.5
        const val LON = -0.123456
        const val DEFAULT_POLL_MS = 500L
    }
}
