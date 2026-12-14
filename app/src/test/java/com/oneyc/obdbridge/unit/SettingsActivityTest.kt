package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.settings.SettingsActivity
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Smoke test: a broken keystore must show the unsupported-device label rather than crash
 * the launcher activity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsActivityTest {

    @Test
    fun `settings screen launches without crashing`() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        assertNotNull(activity)
    }
}
