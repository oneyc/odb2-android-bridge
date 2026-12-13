package com.oneyc.obdbridge.obd

import java.util.Locale

/**
 * Minimal ELM327 response parser for the OBD-II mode 01 PIDs the app polls.
 *
 * The adapter answers in a text protocol, e.g. `41 0C 1A F8` for RPM, often wrapped in
 * an echo of the request, a `SEARCHING...` line, a `>` prompt, CR/LF noise, or CAN
 * headers. This extracts the first complete answer for the requested PID.
 *
 * Deliberately tolerant rather than strict: the goal is to turn a real-world reply into
 * a number, or say clearly why it could not.
 */
object Elm327Parser {

    sealed interface Result {
        data class Value(val value: Double, val rawResponse: String) : Result
        data class NoData(val rawResponse: String) : Result
        data class Error(val reason: String, val rawResponse: String) : Result
    }

    /** Adapter chatter that contains hex letters and must be removed before decoding. */
    private val NON_DATA_WORDS = listOf(
        "SEARCHING...",
        "SEARCHING",
        "UNABLE TO CONNECT",
        "BUS INIT: ...OK",
        "BUS INIT: OK",
        "BUS INIT",
        "CAN ERROR",
        "BUS ERROR",
        "STOPPED",
        "ELM327"
    )

    private val NON_HEX = Regex("[^0-9A-F]")

    fun parse(pid: Pid, rawResponse: String): Result {
        val upper = rawResponse.uppercase(Locale.US)

        // Check explicit failure markers before stripping words.
        if (upper.contains("NO DATA")) return Result.NoData(rawResponse)
        if (upper.contains("UNABLE TO CONNECT")) {
            return Result.Error("adapter could not connect", rawResponse)
        }
        if (upper.contains("CAN ERROR") || upper.contains("BUS ERROR")) {
            return Result.Error("bus error", rawResponse)
        }
        if (upper.lineSequence().any { it.trim() == "?" }) {
            return Result.Error("adapter rejected the request", rawResponse)
        }

        var cleaned = upper
        NON_DATA_WORDS.forEach { cleaned = cleaned.replace(it, " ") }
        val hex = NON_HEX.replace(cleaned, "")

        val marker = hexByte(0x40 + pid.mode) + hexByte(pid.pid)
        val neededBytes = valueByteCount(pid)
            ?: return Result.Error("unsupported PID $pid", rawResponse)

        // Return the first answer that carries enough bytes (multi-ECU replies repeat it).
        var sawMarker = false
        var from = 0
        while (true) {
            val index = hex.indexOf(marker, from)
            if (index < 0) break
            sawMarker = true

            val payload = hex.substring(index + marker.length)
            if (payload.length >= neededBytes * 2) {
                val bytes = IntArray(neededBytes) { i ->
                    payload.substring(i * 2, i * 2 + 2).toInt(16)
                }
                return Result.Value(decode(pid, bytes), rawResponse)
            }
            from = index + marker.length
        }

        return when {
            sawMarker -> Result.Error("short response for $pid", rawResponse)
            hex.isEmpty() -> Result.Error("empty response", rawResponse)
            else -> Result.NoData(rawResponse)
        }
    }

    private fun hexByte(value: Int): String =
        value.toString(16).uppercase(Locale.US).padStart(2, '0')

    private fun valueByteCount(pid: Pid): Int? = when (pid) {
        Pid.RPM -> 2
        Pid.SPEED, Pid.COOLANT_TEMP, Pid.THROTTLE_POS -> 1
    }

    private fun decode(pid: Pid, bytes: IntArray): Double = when (pid) {
        // ((A * 256) + B) / 4
        Pid.RPM -> ((bytes[0] * 256) + bytes[1]) / 4.0
        // A km/h
        Pid.SPEED -> bytes[0].toDouble()
        // A - 40 °C
        Pid.COOLANT_TEMP -> bytes[0] - 40.0
        // A * 100 / 255 %
        Pid.THROTTLE_POS -> bytes[0] * 100.0 / 255.0
    }
}
