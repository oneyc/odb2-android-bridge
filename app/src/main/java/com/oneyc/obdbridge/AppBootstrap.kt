package com.oneyc.obdbridge

import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import com.oneyc.obdbridge.config.RecordingMode
import com.oneyc.obdbridge.di.Injection
import com.oneyc.obdbridge.obd.BluetoothSppTransport
import com.oneyc.obdbridge.obd.Elm327ObdClient
import com.oneyc.obdbridge.obd.FakeObdDataSource
import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.obd.UnavailableObdSource
import com.oneyc.obdbridge.settings.AppSettings
import com.oneyc.obdbridge.settings.SettingsInitResult
import com.oneyc.obdbridge.upload.DiscardUploader
import com.oneyc.obdbridge.upload.HttpTelemetryUploader
import com.oneyc.obdbridge.upload.NotConfiguredUploader
import com.oneyc.obdbridge.upload.RoomFrameDao
import com.oneyc.obdbridge.upload.TelemetryUploader
import com.oneyc.obdbridge.upload.UploadConfig
import com.oneyc.obdbridge.upload.db.ObdBridgeDatabase

sealed interface BootstrapResult {
    data object Ready : BootstrapResult
    data class SettingsUnavailable(val reason: String) : BootstrapResult
    data class Failed(val reason: String) : BootstrapResult
}

/**
 * Callable composition root. The Application runs it at launch, and secure-storage recovery
 * runs it again after deleting a broken store so the process can recover without a restart.
 */
object AppBootstrap {

    private const val TAG = "AppBootstrap"

    @Volatile
    var lastFailure: String? = null
        private set

    fun initialize(context: Context): BootstrapResult {
        val appContext = context.applicationContext
        val result = when (val settingsResult = AppSettings.tryInit(appContext)) {
            is SettingsInitResult.Unavailable ->
                BootstrapResult.SettingsUnavailable(settingsResult.message)

            is SettingsInitResult.Ready -> runCatching {
                val settings = settingsResult.settings
                applyOneTimePrefill(settings)
                val database = ObdBridgeDatabase.build(appContext)
                val container = Injection.Container(
                    settings = settings,
                    frameDao = RoomFrameDao(database.pendingFrameDao()),
                    obdSourceFactory = { createObdSource(appContext, settings) },
                    uploaderFactory = { createUploader(settings) }
                )
                Injection.install(container)
                BootstrapResult.Ready
            }.getOrElse { error ->
                Log.e(TAG, "Composition root failed", error)
                BootstrapResult.Failed(error.message ?: error.javaClass.simpleName)
            }
        }

        if (result !is BootstrapResult.Ready) {
            Injection.reset()
        }
        lastFailure = when (result) {
            BootstrapResult.Ready -> null
            is BootstrapResult.SettingsUnavailable -> result.reason
            is BootstrapResult.Failed -> result.reason
        }
        return result
    }

    private fun createObdSource(context: Context, settings: AppSettings): ObdDataSource {
        if (settings.recordingMode == RecordingMode.DEMO) {
            return FakeObdDataSource()
        }
        val address = settings.obdDeviceAddress.trim()
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (address.isBlank() || adapter == null) {
            return UnavailableObdSource("OBD adapter is not configured")
        }
        return Elm327ObdClient(BluetoothSppTransport(context, adapter, address))
    }

    private fun createUploader(settings: AppSettings): TelemetryUploader {
        // Demo never uploads to a real backend: fake frames must not pollute production data.
        if (settings.recordingMode == RecordingMode.DEMO) {
            return DiscardUploader()
        }
        val config = settings.recordingConfig()
        return if (config.backendConfigured) {
            HttpTelemetryUploader {
                UploadConfig(
                    backendUrl = settings.backendUrl,
                    token = settings.uploadToken,
                    eml = settings.eml
                )
            }
        } else {
            NotConfiguredUploader("Backend URL, token and eml are required")
        }
    }

    /**
     * Writes build-time credentials into encrypted prefs only when none are stored yet,
     * so a prefill build seeds the app once and later builds do not overwrite user edits.
     */
    private fun applyOneTimePrefill(settings: AppSettings) {
        if (BuildConfig.PREFILL_TOKEN.isBlank()) return
        if (settings.uploadToken.isNotBlank()) return
        settings.setBackendUrl(BuildConfig.PREFILL_BACKEND_URL)
        settings.setEml(BuildConfig.PREFILL_EML)
        settings.setUploadToken(BuildConfig.PREFILL_TOKEN)
        Log.i(TAG, "Applied one-time credential prefill")
    }
}
