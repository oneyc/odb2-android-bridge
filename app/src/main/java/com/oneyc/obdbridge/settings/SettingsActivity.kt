package com.oneyc.obdbridge.settings

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.oneyc.obdbridge.databinding.ActivitySettingsBinding
import com.oneyc.obdbridge.mockdrive.MockDriveActivity

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settings: AppSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settings = AppSettings.init(this)
        loadSettings()

        binding.saveButton.setOnClickListener { saveSettings() }
        binding.openMockDriveButton.setOnClickListener {
            startActivity(android.content.Intent(this, MockDriveActivity::class.java))
        }
    }

    private fun loadSettings() {
        binding.backendUrl.setText(settings.backendUrl)
        binding.eml.setText(settings.eml)
        binding.uploadToken.setText(settings.uploadToken)
        binding.pollingIntervalMs.setText(settings.pollingIntervalMs.toString())
        binding.gpsAccuracyThresholdM.setText(settings.gpsAccuracyThresholdM.toString())
    }

    private fun saveSettings() {
        settings.setBackendUrl(binding.backendUrl.text.toString().trim())
        settings.setEml(binding.eml.text.toString().trim())
        settings.setUploadToken(binding.uploadToken.text.toString().trim())

        binding.pollingIntervalMs.text?.toString()?.toLongOrNull()?.let {
            if (it > 0) settings.setPollingIntervalMs(it)
        }
        binding.gpsAccuracyThresholdM.text?.toString()?.toFloatOrNull()?.let {
            if (it > 0f) settings.setGpsAccuracyThresholdM(it)
        }

        finish()
    }
}
