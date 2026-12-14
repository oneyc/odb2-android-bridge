package com.oneyc.obdbridge.unit

import com.oneyc.obdbridge.core.FakeClock
import com.oneyc.obdbridge.gps.FakeLocationProvider
import com.oneyc.obdbridge.obd.Elm327ObdClient
import com.oneyc.obdbridge.obd.Elm327Transport
import com.oneyc.obdbridge.obd.Pid
import com.oneyc.obdbridge.telemetry.TelemetryEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

class Elm327ObdClientTest {

    private class FakeTransport : Elm327Transport {
        val requests = mutableListOf<String>()
        private var connected = false
        var responder: (String) -> String = { "OK\r>" }

        override fun connect() {
            connected = true
        }

        override fun disconnect() {
            connected = false
        }

        override val isConnected: Boolean
            get() = connected

        override fun request(command: String, timeoutMs: Long): String {
            requests += command
            return responder(command)
        }
    }

    private val clock = FakeClock(1_000L)
    private val transport = FakeTransport()
    private val client = Elm327ObdClient(transport, clock)

    private fun respondWithPids() {
        transport.responder = { command ->
            when (command) {
                "010C" -> "41 0C 1A F8\r>"
                "010D" -> "41 0D 2A\r>"
                "0105" -> "41 05 5A\r>"
                "0111" -> "41 11 80\r>"
                else -> "OK\r>"
            }
        }
    }

    @Test
    fun `connect runs the elm327 init sequence`() {
        client.connect().blockingAwait()

        assertEquals(listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATSP0"), transport.requests)
        assertTrue(client.isConnected())
    }

    @Test
    fun `poll pid parses the reply and stamps the clock`() {
        respondWithPids()
        client.connect().blockingAwait()

        val reading = client.pollPid(Pid.RPM).blockingGet()

        assertEquals(1726.0, reading.value, 1e-9)
        assertEquals(Pid.RPM, reading.pid)
        assertEquals(clock.nowUtcMs(), reading.timestampMs)
    }

    @Test
    fun `no data becomes an error`() {
        transport.responder = { if (it == "010C") "NO DATA\r>" else "OK\r>" }
        client.connect().blockingAwait()

        val observer = client.pollPid(Pid.RPM).test()
        observer.awaitDone(5, TimeUnit.SECONDS)

        observer.assertError { error ->
            error is IOException && error.message.orEmpty().contains("NO DATA")
        }
    }

    @Test
    fun `polling before connect fails`() {
        val observer = client.pollPid(Pid.RPM).test()
        observer.awaitDone(5, TimeUnit.SECONDS)

        observer.assertError(IOException::class.java)
    }

    @Test
    fun `polling emits fast pids then slow pids in the first cycle`() {
        respondWithPids()
        client.connect().blockingAwait()

        val frames = client.startPolling(intervalMs = 1)
            .timeout(5, TimeUnit.SECONDS)
            .take(4)
            .toList()
            .blockingGet()

        assertEquals(
            listOf(Pid.RPM, Pid.SPEED, Pid.COOLANT_TEMP, Pid.THROTTLE_POS),
            frames.map { it.pid }
        )
        assertEquals(1726.0, frames.first().value, 1e-9)
        assertTrue(frames.all { it.rawResponse.isNotBlank() })
    }

    @Test
    fun `a failing pid is skipped instead of ending the stream`() {
        transport.responder = { command ->
            when (command) {
                "010C" -> "NO DATA\r>"
                "010D" -> "41 0D 2A\r>"
                else -> "OK\r>"
            }
        }
        client.connect().blockingAwait()

        val frames = client.startPolling(intervalMs = 1)
            .timeout(5, TimeUnit.SECONDS)
            .take(1)
            .toList()
            .blockingGet()

        assertEquals(Pid.SPEED, frames.single().pid)
    }

    @Test
    fun `disconnect clears the connection`() {
        client.connect().blockingAwait()

        client.disconnect().blockingAwait()

        assertFalse(client.isConnected())
    }

    @Test
    fun `client drives the telemetry engine end to end`() {
        respondWithPids()
        client.connect().blockingAwait()
        val engine = TelemetryEngine(client, FakeLocationProvider(clock), clock)
        engine.startSession(UUID.randomUUID())

        val frame = engine.startPolling(pollingIntervalMs = 50)
            .filter { frame -> frame.rpm != null && frame.speedKph != null }
            .timeout(5, TimeUnit.SECONDS)
            .blockingFirst()

        assertEquals(1726.0, frame.rpm!!, 1e-9)
        assertEquals(42.0, frame.speedKph!!, 1e-9)
    }
}
