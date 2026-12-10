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
            Injection.init(
                settings = AppSettings.init(this),
                obdDataSource = FakeObdDataSource(),
                uploader = FakeTelemetryUploader()
            )
        }.onFailure { error ->
            // EncryptedSharedPreferences can fail on keystore invalidation (known P0).
            Log.e(TAG, "Injection init failed; mock drive will fall back to defaults", error)
        }
    }

    private companion object {
        const val TAG = "ObdBridgeApp"
    }
}
