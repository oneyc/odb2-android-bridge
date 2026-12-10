package com.oneyc.obdbridge.unit

import android.widget.Button
import com.oneyc.obdbridge.R
import com.oneyc.obdbridge.mockdrive.MockDriveActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Smoke test for the on-device mock harness: launches the real activity and toggles
 * Start/Stop. Falls back to a local FakeObdDataSource when Injection init is unavailable
 * (Robolectric has no Android keystore), which also exercises that fallback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MockDriveActivityTest {

    @Test
    fun `start and stop toggle the mock drive`() {
        val controller = Robolectric.buildActivity(MockDriveActivity::class.java).setup()
        val activity = controller.get()
        val start = activity.findViewById<Button>(R.id.startButton)
        val stop = activity.findViewById<Button>(R.id.stopButton)

        assertTrue(start.isEnabled)
        assertFalse(stop.isEnabled)

        start.performClick()
        assertFalse(start.isEnabled)
        assertTrue(stop.isEnabled)

        stop.performClick()
        assertTrue(start.isEnabled)
        assertFalse(stop.isEnabled)

        controller.pause().stop().destroy()
    }
}
