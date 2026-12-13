package com.oneyc.obdbridge.obd

/**
 * Byte-level link to an ELM327-compatible adapter.
 *
 * Abstracted so the command/parsing logic is testable without Bluetooth hardware; the
 * production implementation is [BluetoothSppTransport].
 */
interface Elm327Transport {
    fun connect()
    fun disconnect()
    val isConnected: Boolean

    /** Send [command] (without CR) and return the raw reply up to the `>` prompt. */
    fun request(command: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): String

    companion object {
        const val DEFAULT_TIMEOUT_MS = 2_000L
    }
}
