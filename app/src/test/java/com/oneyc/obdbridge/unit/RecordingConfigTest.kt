package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.config.MissingSetting
import com.oneyc.obdbridge.config.RecordingConfig
import com.oneyc.obdbridge.config.RecordingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingConfigTest {

    private fun real(
        obd: String = "AA:BB:CC:DD:EE:FF",
        url: String = "http://192.168.1.50:3000",
        token: String = "secret",
        eml: String = "driver@example.com"
    ) = RecordingConfig(RecordingMode.REAL, obd, url, token, eml)

    @Test
    fun `fully configured real mode is ready`() {
        val config = real()
        assertTrue(config.isConfigured)
        assertTrue(config.missingSettings.isEmpty())
        assertTrue(config.backendConfigured)
    }

    @Test
    fun `real mode lists every missing setting`() {
        val config = real(obd = "", url = "", token = "", eml = "")
        assertFalse(config.isConfigured)
        assertEquals(
            listOf(
                MissingSetting.OBD_ADDRESS,
                MissingSetting.BACKEND_URL,
                MissingSetting.UPLOAD_TOKEN,
                MissingSetting.EML
            ),
            config.missingSettings
        )
    }

    @Test
    fun `real mode with only an OBD address reports the backend pieces`() {
        val config = real(url = "", token = "", eml = "")
        assertEquals(
            listOf(
                MissingSetting.BACKEND_URL,
                MissingSetting.UPLOAD_TOKEN,
                MissingSetting.EML
            ),
            config.missingSettings
        )
    }

    @Test
    fun `demo mode is ready without hardware or backend`() {
        val config = RecordingConfig(RecordingMode.DEMO, "", "", "", "")
        assertTrue(config.isConfigured)
        assertTrue(config.missingSettings.isEmpty())
        assertFalse(config.backendConfigured)
    }

    @Test
    fun `malformed MAC and URL are rejected even when non-blank`() {
        val config = real(obd = "not-a-mac", url = "ftp://example.com")
        assertFalse(config.isConfigured)
        assertEquals(
            listOf(
                com.oneyc.obdbridge.config.InvalidSetting.OBD_ADDRESS,
                com.oneyc.obdbridge.config.InvalidSetting.BACKEND_URL
            ),
            config.invalidSettings
        )
    }

    @Test
    fun `demo ignores malformed real settings`() {
        val config = RecordingConfig(RecordingMode.DEMO, "bad", "bad", "", "")
        assertTrue(config.isConfigured)
        assertTrue(config.invalidSettings.isEmpty())
    }
}
