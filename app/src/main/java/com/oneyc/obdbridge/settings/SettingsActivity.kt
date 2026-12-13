package com.oneyc.obdbridge.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.oneyc.obdbridge.R
import com.oneyc.obdbridge.databinding.ActivitySettingsBinding
import com.oneyc.obdbridge.mockdrive.MockDriveActivity
import com.oneyc.obdbridge.recording.RecordingService

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settings: AppSettings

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

        settings = AppSettings.init(this)
        loadSettings()

        binding.saveButton.setOnClickListener { saveSettings() }
        binding.openMockDriveButton.setOnClickListener {
            startActivity(Intent(this, MockDriveActivity::class.java))
        }
        binding.startRecordingButton.setOnClickListener { requestRecording() }
        binding.stopRecordingButton.setOnClickListener { stopRecordingService() }
    }

    override fun onResume() {
        super.onResume()
        updateRecordingStatus()
    }

    private fun loadSettings() {
        binding.backendUrl.setText(settings.backendUrl)
        binding.eml.setText(settings.eml)
        binding.uploadToken.setText(settings.uploadToken)
        binding.pollingIntervalMs.setText(settings.pollingIntervalMs.toString())
        binding.gpsAccuracyThresholdM.setText(settings.gpsAccuracyThresholdM.toString())
        binding.obdDeviceAddress.setText(settings.obdDeviceAddress)
        updateRecordingStatus()
    }

    private fun saveSettings(finishAfter: Boolean = true) {
        settings.setBackendUrl(binding.backendUrl.text.toString().trim())
        settings.setEml(binding.eml.text.toString().trim())
        settings.setUploadToken(binding.uploadToken.text.toString().trim())
        settings.setObdDeviceAddress(binding.obdDeviceAddress.text.toString().trim())

        binding.pollingIntervalMs.text?.toString()?.toLongOrNull()?.let {
            if (it > 0) settings.setPollingIntervalMs(it)
        }
        binding.gpsAccuracyThresholdM.text?.toString()?.toFloatOrNull()?.let {
            if (it > 0f) settings.setGpsAccuracyThresholdM(it)
        }

        if (finishAfter) finish()
    }

    private fun requestRecording() {
        saveSettings(finishAfter = false)
        if (hasRecordingPermissions()) {
            startRecordingService()
        } else {
            permissionLauncher.launch(requiredPermissions().toTypedArray())
        }
    }

    private fun startRecordingService() {
        saveSettings(finishAfter = false)
        ContextCompat.startForegroundService(
            this,
            Intent(this, RecordingService::class.java)
        )
        updateRecordingStatus()
        binding.root.postDelayed({ updateRecordingStatus() }, STATUS_REFRESH_MS)
    }

    private fun stopRecordingService() {
        stopService(Intent(this, RecordingService::class.java))
        updateRecordingStatus()
    }

    private fun updateRecordingStatus() {
        binding.recordingStatus.text = if (RecordingService.isRunning.get()) {
            getString(R.string.settings_recording_running)
        } else {
            getString(R.string.settings_recording_idle)
        }
        binding.startRecordingButton.isEnabled = !RecordingService.isRunning.get()
        binding.stopRecordingButton.isEnabled = RecordingService.isRunning.get()
    }

    private fun hasRecordingPermissions(): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requiredPermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private companion object {
        const val STATUS_REFRESH_MS = 500L
    }
}
