package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.obd.Pid
import com.oneyc.obdbridge.obd.UnavailableObdSource
import org.junit.Assert.assertFalse
import org.junit.Test

class UnavailableObdSourceTest {

    @Test
    fun `never pretends to be connected`() {
        val source = UnavailableObdSource("OBD adapter is not configured")
        assertFalse(source.isConnected())
    }

    @Test(expected = IllegalStateException::class)
    fun `connect fails loudly`() {
        UnavailableObdSource("OBD adapter is not configured").connect().blockingAwait()
    }

    @Test(expected = IllegalStateException::class)
    fun `polling fails loudly`() {
        UnavailableObdSource("OBD adapter is not configured")
            .startPolling(500L)
            .blockingFirst()
    }

    @Test(expected = IllegalStateException::class)
    fun `single PID poll fails loudly`() {
        UnavailableObdSource("OBD adapter is not configured")
            .pollPid(Pid.RPM)
            .blockingGet()
    }
}
