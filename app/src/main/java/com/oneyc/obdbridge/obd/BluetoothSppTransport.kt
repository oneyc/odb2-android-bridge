package com.oneyc.obdbridge.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.Manifest
import android.os.Build
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bluetooth Classic (SPP/RFCOMM) transport for an ELM327 adapter such as the vLinker MC+.
 *
 * The caller is responsible for requesting `BLUETOOTH_CONNECT` on API 31+; this class
 * re-checks and throws [SecurityException] rather than silently failing.
 */
class BluetoothSppTransport(
    private val context: Context,
    private val adapter: BluetoothAdapter,
    private val deviceAddress: String,
    private val sppUuid: UUID = SPP_UUID
) : Elm327Transport {

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var input: InputStream? = null

    @Volatile
    private var output: OutputStream? = null

    /**
     * Incremented by [disconnect]. A blocking [connect] captures this before it starts and
     * aborts if it changed, so a disconnect that happened before the socket was published
     * still wins the race.
     */
    private val generation = AtomicInteger(0)

    override val isConnected: Boolean
        get() = socket?.isConnected == true

    @SuppressLint("MissingPermission")
    override fun connect() {
        requireConnectPermission()
        val device = adapter.getRemoteDevice(deviceAddress)
        runCatching { adapter.cancelDiscovery() }

        val generationAtStart = generation.get()
        val newSocket = device.createRfcommSocketToServiceRecord(sppUuid)

        // Publish the socket *before* the blocking connect() so a concurrent
        // disconnect()/shutdown can close it and unblock this call. Without this, a Stop
        // during a reconnect leaves an orphaned RFCOMM link that the next Start cannot use.
        socket = newSocket
        try {
            newSocket.connect()
            if (generation.get() != generationAtStart || socket !== newSocket) {
                throw IOException("Bluetooth connect was cancelled")
            }
            input = newSocket.inputStream
            output = newSocket.outputStream
        } catch (error: Throwable) {
            runCatching { newSocket.close() }
            if (socket === newSocket) {
                socket = null
                input = null
                output = null
            }
            throw error
        }
    }

    override fun disconnect() {
        generation.incrementAndGet()
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }

    @Synchronized
    override fun request(command: String, timeoutMs: Long): String {
        val out = output ?: throw IOException("SPP transport is not connected")
        out.write("$command\r".toByteArray(Charsets.US_ASCII))
        out.flush()
        return readUntilPrompt(command, timeoutMs)
    }

    private fun readUntilPrompt(command: String, timeoutMs: Long): String {
        val input = input ?: throw IOException("SPP transport is not connected")
        val reply = StringBuilder()
        val buffer = ByteArray(256)
        val deadline = System.currentTimeMillis() + timeoutMs

        while (System.currentTimeMillis() < deadline) {
            val available = input.available()
            if (available > 0) {
                val read = input.read(buffer, 0, minOf(available, buffer.size))
                if (read <= 0) break
                reply.append(String(buffer, 0, read, Charsets.US_ASCII))
                if (reply.indexOf(">") >= 0) break
            } else {
                Thread.sleep(POLL_SLEEP_MS)
            }
        }

        if (reply.isEmpty()) {
            throw IOException("Timed out waiting for a reply to $command")
        }
        return reply.toString()
    }

    private fun requireConnectPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("BLUETOOTH_CONNECT permission is required")
        }
    }

    companion object {
        /** Standard Bluetooth Serial Port Profile service id. */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val POLL_SLEEP_MS = 5L
    }
}
