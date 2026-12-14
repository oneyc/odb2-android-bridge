package com.oneyc.obdbridge

import android.app.Application
import android.util.Log

class ObdBridgeApp : Application() {

    override fun onCreate() {
        super.onCreate()
        when (val result = AppBootstrap.initialize(this)) {
            BootstrapResult.Ready -> Unit
            is BootstrapResult.SettingsUnavailable ->
                Log.e(TAG, "Secure settings unavailable; recording disabled: ${result.reason}")
            is BootstrapResult.Failed ->
                Log.e(TAG, "App setup failed; recording disabled: ${result.reason}")
        }
    }

    private companion object {
        const val TAG = "ObdBridgeApp"
    }
}
