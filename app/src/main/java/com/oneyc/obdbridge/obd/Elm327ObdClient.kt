package com.oneyc.obdbridge.obd

import com.oneyc.obdbridge.core.Clock
import com.oneyc.obdbridge.core.SystemClock
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [ObdDataSource] over an [Elm327Transport] (real Bluetooth SPP, or a fake in tests).
 *
 * Connect runs the usual ELM327 setup (`ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATSP0`), then
 * polling reads PIDs by plan priority: RPM/speed every cycle, coolant/throttle every
 * [slowPidEveryNCycles] cycles. A failed PID is skipped rather than killing the stream.
 */
class Elm327ObdClient(
    private val transport: Elm327Transport,
    private val clock: Clock = SystemClock,
    private val scheduler: Scheduler = Schedulers.io(),
    private val slowPidEveryNCycles: Int = 5
) : ObdDataSource {

    private val connected = AtomicBoolean(false)

    override fun connect(): Completable = Completable.fromAction {
        transport.connect()
        try {
            INIT_COMMANDS.forEach { transport.request(it) }
            connected.set(true)
        } catch (error: Exception) {
            connected.set(false)
            runCatching { transport.disconnect() }
            throw error
        }
    }.subscribeOn(scheduler)

    override fun disconnect(): Completable = Completable.fromAction {
        connected.set(false)
        transport.disconnect()
    }.subscribeOn(scheduler)

    override fun isConnected(): Boolean = connected.get() && transport.isConnected

    override fun pollPid(pid: Pid): Single<PidReading> =
        Single.fromCallable { pollOnce(pid) }.subscribeOn(scheduler)

    private fun pollOnce(pid: Pid): PidReading {
        if (!isConnected()) throw IOException("OBD adapter is not connected")
        val raw = transport.request(pidCommand(pid))
        return when (val parsed = Elm327Parser.parse(pid, raw)) {
            is Elm327Parser.Result.Value ->
                PidReading(pid, parsed.value, raw.trim(), clock.nowUtcMs())
            is Elm327Parser.Result.NoData ->
                throw IOException("NO DATA for $pid")
            is Elm327Parser.Result.Error ->
                throw IOException("${parsed.reason} ($pid)")
        }
    }

    override fun startPolling(intervalMs: Long): Flowable<Frame> =
        Flowable.interval(0, intervalMs, TimeUnit.MILLISECONDS, scheduler)
            // One cycle at a time; if a cycle overruns its slot, drop the missed tick rather
            // than queueing cycles (a slow adapter must not build up a backlog).
            .onBackpressureDrop()
            .concatMap { cycle -> pollCycle(cycle) }

    private fun pollCycle(cycle: Long): Flowable<Frame> {
        val pids = buildList {
            add(Pid.RPM)
            add(Pid.SPEED)
            if (cycle % slowPidEveryNCycles == 0L) {
                add(Pid.COOLANT_TEMP)
                add(Pid.THROTTLE_POS)
            }
        }

        return Flowable.fromIterable(pids).concatMapMaybe { pid ->
            pollPid(pid)
                .map { reading ->
                    Frame(
                        frameId = UUID.randomUUID().toString(),
                        timestampMs = reading.timestampMs,
                        pid = reading.pid,
                        value = reading.value,
                        rawResponse = reading.rawResponse
                    )
                }
                .toMaybe()
                .onErrorComplete()
        }
    }

    /** The polling subscription is owned/cancelled by the caller (see TelemetryEngine). */
    override fun stopPolling(): Completable = Completable.complete()

    private fun pidCommand(pid: Pid): String =
        String.format(Locale.US, "%02X%02X", 0x01, pid.pid)

    private companion object {
        val INIT_COMMANDS = listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATSP0")
    }
}
