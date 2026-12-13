package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.obd.Elm327Parser
import com.oneyc.obdbridge.obd.Pid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PidParsingTest {

    private fun value(pid: Pid, raw: String): Double {
        val result = Elm327Parser.parse(pid, raw)
        assertTrue("expected a value, got $result for $raw", result is Elm327Parser.Result.Value)
        return (result as Elm327Parser.Result.Value).value
    }

    @Test
    fun `parses rpm`() {
        // ((0x1A * 256) + 0xF8) / 4 = 1726
        assertEquals(1726.0, value(Pid.RPM, "41 0C 1A F8"), 1e-9)
    }

    @Test
    fun `parses rpm with command echo crlf and prompt`() {
        assertEquals(1726.0, value(Pid.RPM, "010C\r410C1AF8\r\r>"), 1e-9)
    }

    @Test
    fun `parses rpm with can header and length byte`() {
        assertEquals(1726.0, value(Pid.RPM, "7E8 04 41 0C 1A F8"), 1e-9)
    }

    @Test
    fun `is case insensitive`() {
        assertEquals(1726.0, value(Pid.RPM, "41 0c 1a f8"), 1e-9)
    }

    @Test
    fun `parses zero rpm`() {
        assertEquals(0.0, value(Pid.RPM, "41 0C 00 00"), 1e-9)
    }

    @Test
    fun `parses maximum rpm`() {
        assertEquals(16383.75, value(Pid.RPM, "41 0C FF FF"), 1e-9)
    }

    @Test
    fun `parses speed`() {
        assertEquals(42.0, value(Pid.SPEED, "41 0D 2A"), 1e-9)
    }

    @Test
    fun `parses coolant with -40 offset`() {
        assertEquals(50.0, value(Pid.COOLANT_TEMP, "41 05 5A"), 1e-9)
    }

    @Test
    fun `parses coolant below zero`() {
        assertEquals(-40.0, value(Pid.COOLANT_TEMP, "41 05 00"), 1e-9)
    }

    @Test
    fun `parses throttle as percent`() {
        assertEquals(128 * 100.0 / 255.0, value(Pid.THROTTLE_POS, "41 11 80"), 1e-9)
    }

    @Test
    fun `takes the first complete reply when multiple ecus answer`() {
        assertEquals(1726.0, value(Pid.RPM, "41 0C 1A F8\r41 0C 00 00"), 1e-9)
    }

    @Test
    fun `no data is reported as no data`() {
        val result = Elm327Parser.parse(Pid.RPM, "SEARCHING...\rNO DATA\r\r>")
        assertTrue(result is Elm327Parser.Result.NoData)
    }

    @Test
    fun `unable to connect is an error`() {
        val result = Elm327Parser.parse(Pid.RPM, "UNABLE TO CONNECT")
        assertTrue(result is Elm327Parser.Result.Error)
    }

    @Test
    fun `question mark is an error`() {
        val result = Elm327Parser.parse(Pid.RPM, "?")
        assertTrue(result is Elm327Parser.Result.Error)
    }

    @Test
    fun `short response is an error`() {
        val result = Elm327Parser.parse(Pid.RPM, "41 0C 1A")
        assertTrue(result is Elm327Parser.Result.Error)
    }

    @Test
    fun `response for a different pid is no data`() {
        val result = Elm327Parser.parse(Pid.RPM, "41 0D 2A")
        assertTrue(result is Elm327Parser.Result.NoData)
    }

    @Test
    fun `empty response is an error`() {
        val result = Elm327Parser.parse(Pid.RPM, "   \r\n>")
        assertTrue(result is Elm327Parser.Result.Error)
    }
}
