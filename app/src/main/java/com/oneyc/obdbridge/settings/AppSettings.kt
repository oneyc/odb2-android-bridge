package com.oneyc.obdbridge.settings

import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import android.content.Context
import android.content.SharedPreferences

/**
 * Settings — backend URL, token, polling config. Stored in EncryptedSharedPreferences.
 */
class AppSettings private constructor(private val prefs: SharedPreferences) {

    companion object {
        @Volatile private var instance: AppSettings? = null

        fun init(context: Context): AppSettings {
            return instance ?: synchronized(this) {
                instance ?: create(context).also { instance = it }
            }
        }

        private fun create(context: Context): AppSettings {
            val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
            val prefs = EncryptedSharedPreferences.create(
                "obdbridge_settings",
                masterKeyAlias,
                context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            return AppSettings(prefs)
        }

        fun getInstance(): AppSettings = instance!!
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

    /** Paired adapter MAC; blank means "use the mock data source". */
    val obdDeviceAddress: String
        get() = prefs.getString("obd_device_address", "") ?: ""

    fun setBackendUrl(value: String) = prefs.edit().putString("backend_url", value).apply()
    fun setUploadToken(value: String) = prefs.edit().putString("upload_token", value).apply()
    fun setEml(value: String) = prefs.edit().putString("eml", value).apply()
    fun setPollingIntervalMs(value: Long) = prefs.edit().putLong("polling_interval_ms", value).apply()
    fun setGpsAccuracyThresholdM(value: Float) = prefs.edit().putFloat("gps_accuracy_threshold_m", value).apply()
    fun setObdDeviceAddress(value: String) = prefs.edit().putString("obd_device_address", value).apply()
}
