package com.oneyc.obdbridge

import android.app.Application
import android.util.Log
import com.oneyc.obdbridge.di.Injection
import com.oneyc.obdbridge.obd.FakeObdDataSource
import com.oneyc.obdbridge.settings.AppSettings
import com.oneyc.obdbridge.upload.FakeTelemetryUploader

/**
 * Composition root for the current (fake-backed) build.
 *
 * The real [com.oneyc.obdbridge.obd.ObdDataSource] and
 * [com.oneyc.obdbridge.upload.TelemetryUploader] land in step 3/4; until then the app is
 * wired to fakes so the mock-drive screen can run without hardware or a backend.
 */
class ObdBridgeApp : Application() {

    override fun onCreate() {
        super.onCreate()
        runCatching {
            val settings = AppSettings.init(this)
            applyOneTimePrefill(settings)
            Injection.init(
                settings = settings,
                obdDataSource = FakeObdDataSource(),
                uploader = FakeTelemetryUploader()
            )
        }.onFailure { error ->
            // EncryptedSharedPreferences can fail on keystore invalidation (known P0).
            Log.e(TAG, "Injection init failed; mock drive will fall back to defaults", error)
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
