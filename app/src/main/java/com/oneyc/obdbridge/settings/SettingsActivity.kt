package com.oneyc.obdbridge.settings

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.oneyc.obdbridge.R
import com.oneyc.obdbridge.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settings: AppSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settings = AppSettings.init(this)

        // TODO: Wire up EditText fields for backendUrl, uploadToken, pollingIntervalMs, gpsAccuracyThreshold
        // TODO: Save on text change / button click
    }
}
