package com.oneyc.obdbridge.obd

import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Single

/**
 * Hardware abstraction — testable without physical dongle.
 */
interface ObdDataSource {
    fun connect(): Completable
    fun disconnect(): Completable
    fun isConnected(): Boolean
    fun pollPid(pid: Pid): Single<PidReading>
    fun startPolling(intervalMs: Long): Flowable<Frame>
    fun stopPolling(): Completable
}

enum class Pid(val mode: Int, val pid: Int) {
    RPM(0x01, 0x0C),
    SPEED(0x01, 0x0D),
    COOLANT_TEMP(0x01, 0x05),
    THROTTLE_POS(0x01, 0x11)
}

data class PidReading(
    val pid: Pid,
    val value: Double,
    val rawResponse: String,
    val timestampMs: Long
)

data class Frame(
    val frameId: String,
    val timestampMs: Long,
    val pid: Pid,
    val value: Double,
    val rawResponse: String
)
