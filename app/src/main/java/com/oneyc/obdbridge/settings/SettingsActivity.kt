package com.oneyc.obdbridge.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.oneyc.obdbridge.AppBootstrap
import com.oneyc.obdbridge.BuildConfig
import com.oneyc.obdbridge.R
import com.oneyc.obdbridge.config.InvalidSetting
import com.oneyc.obdbridge.config.MissingSetting
import com.oneyc.obdbridge.config.RecordingMode
import com.oneyc.obdbridge.databinding.ActivitySettingsBinding
import com.oneyc.obdbridge.di.Injection
import com.oneyc.obdbridge.mockdrive.MockDriveActivity
import com.oneyc.obdbridge.recording.RecordingService

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private var settings: AppSettings? = null

    private var storageAvailable = true
    private var engineAvailable = true
    private var pendingChanges = false
    private var formValid = true

    private val statusHandler = Handler(Looper.getMainLooper())
    private val statusTick = object : Runnable {
        override fun run() {
            updateRecordingStatus()
            renderConfigStatus()
            statusHandler.postDelayed(this, STATUS_REFRESH_MS)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasRecordingPermissions()) {
                startRecordingService()
            } else {
                binding.recordingStatus.text = getString(R.string.settings_permissions_denied)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // The mock harness is a debug aid; release builds use the explicit demo mode.
        binding.openMockDriveButton.visibility =
            if (BuildConfig.DEBUG) android.view.View.VISIBLE else android.view.View.GONE

        binding.saveButton.setOnClickListener { saveSettings() }
        binding.openMockDriveButton.setOnClickListener {
            startActivity(Intent(this, MockDriveActivity::class.java))
        }
        binding.startRecordingButton.setOnClickListener { requestRecording() }
        binding.stopRecordingButton.setOnClickListener { stopRecordingService() }
        binding.resetSecureStorageButton.setOnClickListener { resetSecureStorage() }
        binding.demoModeSwitch.setOnCheckedChangeListener { _, _ ->
            updateFieldState()
            renderConfigStatus()
        }

        when (val result = AppSettings.tryInit(this)) {
            is SettingsInitResult.Ready -> {
                settings = result.settings
                if (!Injection.isInitialized) {
                    // Recover from a transient bootstrap failure (e.g. after reset).
                    AppBootstrap.initialize(this)
                }
                loadSettings()
                if (!Injection.isInitialized) {
                    showEngineUnavailable(AppBootstrap.lastFailure ?: "initialization failed")
                }
            }

            is SettingsInitResult.Unavailable -> showStorageUnavailable(result.message)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!storageAvailable) return
        updateRecordingStatus()
        renderConfigStatus()
        statusHandler.removeCallbacks(statusTick)
        statusHandler.post(statusTick)
    }

    override fun onPause() {
        statusHandler.removeCallbacks(statusTick)
        super.onPause()
    }

    override fun onDestroy() {
        statusHandler.removeCallbacks(statusTick)
        super.onDestroy()
    }

    private fun loadSettings() {
        val s = settings ?: return
        binding.backendUrl.setText(s.backendUrl)
        binding.eml.setText(s.eml)
        binding.uploadToken.setText(s.uploadToken)
        binding.pollingIntervalMs.setText(s.pollingIntervalMs.toString())
        binding.gpsAccuracyThresholdM.setText(s.gpsAccuracyThresholdM.toString())
        binding.obdDeviceAddress.setText(s.obdDeviceAddress)
        binding.demoModeSwitch.isChecked = s.recordingMode == RecordingMode.DEMO
        updateFieldState()
        updateRecordingStatus()
        renderConfigStatus()
    }

    private fun saveSettings(finishAfter: Boolean = true) {
        val s = settings ?: return
        if (!storageAvailable) return

        s.setRecordingMode(
            if (binding.demoModeSwitch.isChecked) RecordingMode.DEMO else RecordingMode.REAL
        )
        s.setBackendUrl(binding.backendUrl.text.toString().trim())
        s.setEml(binding.eml.text.toString().trim())
        s.setUploadToken(binding.uploadToken.text.toString().trim())
        s.setObdDeviceAddress(binding.obdDeviceAddress.text.toString().trim())

        val pollingText = binding.pollingIntervalMs.text?.toString().orEmpty()
        val polling = pollingText.toLongOrNull()
        val pollingValid = pollingText.isBlank() || (polling != null && polling > 0)
        binding.pollingIntervalMs.error =
            if (pollingValid) null else getString(R.string.settings_invalid_number)
        if (pollingValid && polling != null) s.setPollingIntervalMs(polling)

        val gpsText = binding.gpsAccuracyThresholdM.text?.toString().orEmpty()
        val gpsAccuracy = gpsText.toFloatOrNull()
        val gpsValid = gpsText.isBlank() || (gpsAccuracy != null && gpsAccuracy > 0f)
        binding.gpsAccuracyThresholdM.error =
            if (gpsValid) null else getString(R.string.settings_invalid_number)
        if (gpsValid && gpsAccuracy != null) s.setGpsAccuracyThresholdM(gpsAccuracy)
        formValid = pollingValid && gpsValid

        updateFieldState()
        updateRecordingStatus()
        renderConfigStatus()
        if (finishAfter && !pendingChanges && formValid) finish()
    }

    private fun requestRecording() {
        if (!storageAvailable || !engineAvailable) return
        saveSettings(finishAfter = false)
        if (!formValid) return
        val s = settings ?: return
        val config = s.recordingConfig()
        if (config.mode == RecordingMode.REAL && config.missingSettings.isNotEmpty()) {
            showMissingConfig(config.missingSettings)
            return
        }
        if (config.mode == RecordingMode.REAL && config.invalidSettings.isNotEmpty()) {
            showInvalidConfig(config.invalidSettings)
            return
        }
        launchOrStart()
    }

    private fun launchOrStart() {
        if (hasRecordingPermissions()) {
            startRecordingService()
        } else {
            permissionLauncher.launch(
                (requiredPermissions() + optionalPermissions()).toTypedArray()
            )
        }
    }

    private fun startRecordingService() {
        if (!storageAvailable || !engineAvailable) return
        if (!Injection.isInitialized) {
            showEngineUnavailable(AppBootstrap.lastFailure ?: "initialization failed")
            return
        }
        saveSettings(finishAfter = false)
        if (!formValid) return
        runCatching {
            ContextCompat.startForegroundService(
                this,
                Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_START)
            )
        }.onFailure { error ->
            binding.recordingStatus.text =
                getString(R.string.recording_error, error.message.orEmpty())
        }
        updateRecordingStatus()
    }

    private fun stopRecordingService() {
        // Do not start a stopped service just to tell it to stop: that would create an
        // instance whose only job is to clear a possibly resumable trip.
        if (!RecordingService.isRunning.get()) {
            updateRecordingStatus()
            return
        }
        // Ask the service to close the trip cleanly before it stops. Calling stopService()
        // directly would skip the trip-end persistence and leave a resumable trip behind.
        startService(
            Intent(this, RecordingService::class.java).setAction(RecordingService.ACTION_STOP)
        )
        updateRecordingStatus()
    }

    private fun showMissingConfig(missing: List<MissingSetting>) {
        val message = missing.joinToString("\n") { getString(labelFor(it)) }
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_missing_config_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.settings_start_demo) { _, _ -> startDemo() }
            .show()
    }

    private fun showInvalidConfig(invalid: List<InvalidSetting>) {
        val message = invalid.joinToString("\n") { getString(invalidLabelFor(it)) }
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_invalid_config_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.settings_start_demo) { _, _ -> startDemo() }
            .show()
    }

    private fun startDemo() {
        binding.demoModeSwitch.isChecked = true
        saveSettings(finishAfter = false)
        updateFieldState()
        launchOrStart()
    }

    private fun labelFor(setting: MissingSetting): Int = when (setting) {
        MissingSetting.OBD_ADDRESS -> R.string.settings_missing_obd
        MissingSetting.BACKEND_URL -> R.string.settings_missing_backend_url
        MissingSetting.UPLOAD_TOKEN -> R.string.settings_missing_token
        MissingSetting.EML -> R.string.settings_missing_eml
    }

    private fun invalidLabelFor(setting: InvalidSetting): Int = when (setting) {
        InvalidSetting.OBD_ADDRESS -> R.string.settings_invalid_obd
        InvalidSetting.BACKEND_URL -> R.string.settings_invalid_backend_url
    }

    private fun updateRecordingStatus() {
        if (!storageAvailable) {
            binding.startRecordingButton.isEnabled = false
            binding.stopRecordingButton.isEnabled = false
            return
        }
        if (!engineAvailable) {
            binding.recordingStatus.text = getString(R.string.settings_recording_unavailable)
            binding.startRecordingButton.isEnabled = false
            binding.stopRecordingButton.isEnabled = RecordingService.isRunning.get()
            return
        }
        val running = RecordingService.isRunning.get()
        val runningFingerprint = RecordingService.runningConfigFingerprint
        val savedFingerprint = settings?.runtimeFingerprint()
        pendingChanges = running && runningFingerprint != null &&
            savedFingerprint != null && runningFingerprint != savedFingerprint

        val runningDemo = running && runningFingerprint?.startsWith(
            "${RecordingMode.DEMO.name}|"
        ) == true
        binding.recordingStatus.text = when {
            running && runningDemo -> getString(R.string.settings_recording_running_demo)
            running -> getString(R.string.settings_recording_running)
            else -> getString(R.string.settings_recording_idle)
        }
        binding.startRecordingButton.isEnabled = !running && engineAvailable
        binding.stopRecordingButton.isEnabled = running
    }

    private fun renderConfigStatus() {
        if (!storageAvailable || !engineAvailable) return
        val s = settings ?: return

        val obd = when {
            isEffectiveDemo() -> getString(R.string.settings_status_obd_demo)
            s.obdDeviceAddress.isNotBlank() ->
                getString(R.string.settings_status_obd_configured, s.obdDeviceAddress)
            else -> getString(R.string.settings_status_obd_missing)
        }

        val missingBackend = buildList {
            if (s.backendUrl.isBlank()) add(getString(R.string.settings_missing_backend_url))
            if (s.uploadToken.isBlank()) add(getString(R.string.settings_missing_token))
            if (s.eml.isBlank()) add(getString(R.string.settings_missing_eml))
        }
        val backend = if (missingBackend.isEmpty()) {
            getString(R.string.settings_status_backend_configured)
        } else {
            getString(R.string.settings_status_backend_missing, missingBackend.joinToString(", "))
        }

        val gps = if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            getString(R.string.settings_status_gps_on)
        } else {
            getString(R.string.settings_status_gps_off)
        }

        val base = listOf(obd, backend, gps).joinToString("\n")
        binding.configStatus.text = if (pendingChanges) {
            getString(R.string.settings_restart_to_apply) + "\n" + base
        } else {
            base
        }
    }

    private fun updateFieldState() {
        if (!storageAvailable) return
        val demo = isDemoSelected()
        binding.obdDeviceAddress.isEnabled = !demo
        binding.obdDeviceAddress.alpha = if (demo) 0.5f else 1.0f
    }

    private fun showStorageUnavailable(reason: String) {
        storageAvailable = false
        engineAvailable = false
        binding.storageError.text = getString(R.string.settings_storage_unavailable, reason)
        binding.storageError.visibility = android.view.View.VISIBLE
        binding.resetSecureStorageButton.visibility = android.view.View.VISIBLE
        binding.recordingStatus.text = getString(R.string.settings_recording_unavailable)
        binding.configStatus.visibility = android.view.View.GONE
        binding.startRecordingButton.isEnabled = false
        binding.stopRecordingButton.isEnabled = false
        binding.saveButton.isEnabled = false
        binding.demoModeSwitch.isEnabled = false
        binding.openMockDriveButton.isEnabled = false
    }

    private fun showEngineUnavailable(reason: String) {
        engineAvailable = false
        binding.recordingStatus.text = getString(R.string.settings_recording_unavailable)
        binding.configStatus.text = getString(R.string.settings_engine_unavailable, reason)
        binding.startRecordingButton.isEnabled = false
    }

    private fun resetSecureStorage() {
        if (!AppSettings.resetSecureStorage(this)) {
            binding.storageError.text = getString(R.string.settings_storage_reset_failed)
            return
        }
        // Re-run the composition root so Injection points at the fresh settings store.
        AppBootstrap.initialize(this)
        recreate()
    }

    private fun isDemoSelected(): Boolean = binding.demoModeSwitch.isChecked

    /** While running, report the mode the service actually started with. */
    private fun isEffectiveDemo(): Boolean {
        val running = RecordingService.isRunning.get()
        val fingerprint = RecordingService.runningConfigFingerprint
        return if (running && fingerprint != null) {
            fingerprint.startsWith("${RecordingMode.DEMO.name}|")
        } else {
            isDemoSelected()
        }
    }

    private fun hasRecordingPermissions(): Boolean = requiredPermissions().all {
        hasPermission(it)
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun requiredPermissions(): List<String> {
        // Demo uses fake OBD data and no GPS: it needs no runtime permissions.
        if (isDemoSelected()) return emptyList()
        return buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    /**
     * Notification permission is nice-to-have on API 33+: a foreground service runs
     * without it, so denying it must not block recording.
     */
    private fun optionalPermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private companion object {
        const val STATUS_REFRESH_MS = 1_000L
    }
}
