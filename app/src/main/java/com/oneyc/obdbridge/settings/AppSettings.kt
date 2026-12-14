package com.oneyc.obdbridge.settings

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.oneyc.obdbridge.config.RecordingConfig
import com.oneyc.obdbridge.config.RecordingMode
import java.security.KeyStore

sealed interface SettingsInitResult {
    data class Ready(val settings: AppSettings) : SettingsInitResult
    data class Unavailable(val message: String, val cause: Throwable? = null) : SettingsInitResult
}

/**
 * Settings — backend URL, token, polling config. Stored in EncryptedSharedPreferences.
 *
 * Initialization is fallible: keystore invalidation (OS update, restore, some OEMs) can
 * make the encrypted store unreadable. Callers must use [tryInit] and label the device
 * as unsupported instead of crashing or silently falling back to plain text.
 */
class AppSettings private constructor(private val prefs: SharedPreferences) {

    companion object {
        private const val TAG = "AppSettings"
        private const val PREFS_NAME = "obdbridge_settings"
        private const val MASTER_KEY_ALIAS = "_androidx_security_master_key_"

        @Volatile
        private var instance: AppSettings? = null

        fun tryInit(context: Context): SettingsInitResult {
            instance?.let { return SettingsInitResult.Ready(it) }
            synchronized(this) {
                instance?.let { return SettingsInitResult.Ready(it) }
                return runCatching { create(context) }
                    .map { settings ->
                        instance = settings
                        SettingsInitResult.Ready(settings)
                    }
                    .getOrElse { error ->
                        Log.e(TAG, "Secure settings storage unavailable", error)
                        SettingsInitResult.Unavailable(
                            message = error.message ?: error.javaClass.simpleName,
                            cause = error
                        )
                    }
            }
        }

        private fun create(context: Context): AppSettings {
            val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
            val prefs = EncryptedSharedPreferences.create(
                PREFS_NAME,
                masterKeyAlias,
                context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            return AppSettings(prefs)
        }

        /**
         * Best-effort recovery for a broken encrypted store: delete the prefs file and
         * the androidx master key, then let the next [tryInit] recreate both.
         */
        fun resetSecureStorage(context: Context): Boolean {
            val prefsFile = java.io.File(
                context.applicationInfo.dataDir,
                "shared_prefs/$PREFS_NAME.xml"
            )
            val prefsCleared = runCatching {
                context.deleteSharedPreferences(PREFS_NAME)
            }.getOrDefault(false)

            // Never delete the key while undecryptable prefs could remain: that leaves a
            // permanently unreadable store that still reports success.
            if (!prefsCleared && prefsFile.exists()) {
                Log.w(TAG, "Secure storage reset failed: could not remove prefs file")
                return false
            }

            val keyCleared = runCatching {
                val keyStore = KeyStore.getInstance("AndroidKeyStore")
                keyStore.load(null)
                if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                    keyStore.deleteEntry(MASTER_KEY_ALIAS)
                }
                true
            }.getOrDefault(false)

            synchronized(this) { instance = null }
            Log.i(TAG, "Secure storage reset: prefs=$prefsCleared key=$keyCleared")
            // The caller re-runs bootstrap, which is the real test of whether this worked.
            return true
        }
    }

    val backendUrl: String
        get() = prefs.getString("backend_url", "") ?: ""

    val uploadToken: String
        get() = prefs.getString("upload_token", "") ?: ""

    /** Account email sent as the `eml` query param on every upload (plan §5.1). */
    val eml: String
        get() = prefs.getString("eml", "") ?: ""

    val pollingIntervalMs: Long
        get() = prefs.getLong("polling_interval_ms", 500) // default 2 Hz

    val gpsAccuracyThresholdM: Float
        get() = prefs.getFloat("gps_accuracy_threshold_m", 50f)

    /** Paired adapter MAC. Required in REAL mode; ignored in DEMO mode. */
    val obdDeviceAddress: String
        get() = prefs.getString("obd_device_address", "") ?: ""

    val recordingMode: RecordingMode
        get() {
            val stored = prefs.getString("recording_mode", RecordingMode.REAL.name)
                ?: RecordingMode.REAL.name
            return runCatching { RecordingMode.valueOf(stored) }.getOrDefault(RecordingMode.REAL)
        }

    fun recordingConfig(): RecordingConfig = RecordingConfig(
        mode = recordingMode,
        obdAddress = obdDeviceAddress,
        backendUrl = backendUrl,
        uploadToken = uploadToken,
        eml = eml
    )

    /** Captures everything that is frozen for the lifetime of one recording Start. */
    fun runtimeFingerprint(): String = listOf(
        recordingMode.name,
        obdDeviceAddress,
        pollingIntervalMs.toString(),
        gpsAccuracyThresholdM.toString()
    ).joinToString("|")

    fun setBackendUrl(value: String) = prefs.edit().putString("backend_url", value).apply()
    fun setUploadToken(value: String) = prefs.edit().putString("upload_token", value).apply()
    fun setEml(value: String) = prefs.edit().putString("eml", value).apply()
    fun setPollingIntervalMs(value: Long) = prefs.edit().putLong("polling_interval_ms", value).apply()
    fun setGpsAccuracyThresholdM(value: Float) = prefs.edit().putFloat("gps_accuracy_threshold_m", value).apply()
    fun setObdDeviceAddress(value: String) = prefs.edit().putString("obd_device_address", value).apply()
    fun setRecordingMode(value: RecordingMode) =
        prefs.edit().putString("recording_mode", value.name).apply()
}
