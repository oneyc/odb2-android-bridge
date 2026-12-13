package com.oneyc.obdbridge

import android.app.Application
import android.bluetooth.BluetoothManager
import android.util.Log
import com.oneyc.obdbridge.di.Injection
import com.oneyc.obdbridge.obd.BluetoothSppTransport
import com.oneyc.obdbridge.obd.Elm327ObdClient
import com.oneyc.obdbridge.obd.FakeObdDataSource
import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.settings.AppSettings
import com.oneyc.obdbridge.upload.FakeTelemetryUploader
import com.oneyc.obdbridge.upload.HttpTelemetryUploader
import com.oneyc.obdbridge.upload.RoomFrameDao
import com.oneyc.obdbridge.upload.TelemetryUploader
import com.oneyc.obdbridge.upload.UploadConfig
import com.oneyc.obdbridge.upload.db.ObdBridgeDatabase

/**
 * Composition root. Picks the real Bluetooth adapter when a device MAC is configured and
 * falls back to fakes otherwise, so the app runs on the emulator with no hardware.
 */
class ObdBridgeApp : Application() {

    override fun onCreate() {
        super.onCreate()
        runCatching {
            val settings = AppSettings.init(this)
            applyOneTimePrefill(settings)

            val database = ObdBridgeDatabase.build(this)
            Injection.init(
                settings = settings,
                obdDataSource = createObdSource(settings),
                uploader = createUploader(settings),
                frameDao = RoomFrameDao(database.pendingFrameDao())
            )
        }.onFailure { error ->
            // EncryptedSharedPreferences can fail on keystore invalidation (known P0).
            Log.e(TAG, "Injection init failed; recording will fall back to defaults", error)
        }
    }

    private fun createObdSource(settings: AppSettings): ObdDataSource {
        val address = settings.obdDeviceAddress.trim()
        val adapter = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (address.isBlank() || adapter == null) {
            return FakeObdDataSource()
        }
        return Elm327ObdClient(BluetoothSppTransport(this, adapter, address))
    }

    private fun createUploader(settings: AppSettings): TelemetryUploader {
        val configured = settings.backendUrl.isNotBlank() &&
            settings.uploadToken.isNotBlank() &&
            settings.eml.isNotBlank()
        return if (configured) {
            HttpTelemetryUploader {
                UploadConfig(
                    backendUrl = settings.backendUrl,
                    token = settings.uploadToken,
                    eml = settings.eml
                )
            }
        } else {
            FakeTelemetryUploader()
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

    private companion object {
        const val TAG = "ObdBridgeApp"
    }
}
