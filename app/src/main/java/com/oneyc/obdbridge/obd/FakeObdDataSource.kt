package com.oneyc.obdbridge.obd

import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.schedulers.Schedulers
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * FakeObdDataSource — Simulates vehicle readings without hardware.
 * Used for unit/integration tests and UI development.
 */
class FakeObdDataSource(
    private val clock: com.oneyc.obdbridge.core.Clock = com.oneyc.obdbridge.core.SystemClock
) : ObdDataSource {

    private var connected = false
    private var baseRpm = 800.0
    private var baseSpeed = 0.0
    private val cycles = AtomicInteger(0)

    override fun connect(): Completable = Completable.fromAction { connected = true }

    override fun disconnect(): Completable = Completable.fromAction { connected = false }

    override fun isConnected(): Boolean = connected

    override fun pollPid(pid: Pid): Single<PidReading> = Single.fromCallable {
        val value = when (pid) {
            Pid.RPM -> baseRpm + (Math.random() * 100 - 50)
            Pid.SPEED -> baseSpeed + (Math.random() * 20 - 10)
            Pid.COOLANT_TEMP -> 85.0 + (Math.random() * 10 - 5)
            Pid.THROTTLE_POS -> 20.0 + (Math.random() * 60 - 30)
        }
        PidReading(pid, value.coerceAtLeast(0.0), "41${pid.pid.toString(16).uppercase()} ${value.toInt()}", clock.nowUtcMs())
    }.subscribeOn(Schedulers.io())

    override fun startPolling(intervalMs: Long): Flowable<Frame> = Flowable.interval(intervalMs, TimeUnit.MILLISECONDS)
        .flatMap {
            val now = clock.nowUtcMs()
            val rpmReading = baseRpm + (Math.random() * 300 - 150)
            val speedReading = baseSpeed + (Math.random() * 40 - 20)
            val frames = mutableListOf(
                Frame(java.util.UUID.randomUUID().toString(), now, Pid.RPM, rpmReading.coerceAtLeast(0.0), "410C ${rpmReading.toInt()}"),
                Frame(java.util.UUID.randomUUID().toString(), now, Pid.SPEED, speedReading.coerceAtLeast(0.0), "410D ${speedReading.toInt()}")
            )
            // Coolant/throttle are slow PIDs in the plan (every 5–10 cycles).
            if (cycles.incrementAndGet() % SLOW_PID_EVERY == 0) {
                val coolant = 85.0 + (Math.random() * 10 - 5)
                val throttle = 20.0 + (Math.random() * 60 - 30)
                frames += Frame(java.util.UUID.randomUUID().toString(), now, Pid.COOLANT_TEMP, coolant, "4105 ${coolant.toInt()}")
                frames += Frame(java.util.UUID.randomUUID().toString(), now, Pid.THROTTLE_POS, throttle.coerceAtLeast(0.0), "4111 ${throttle.toInt()}")
            }
            Flowable.fromIterable(frames)
        }

    override fun stopPolling(): Completable = Completable.complete()

    fun setRpm(value: Double) {
        baseRpm = value
    }

    fun setSpeed(value: Double) {
        baseSpeed = value
    }

    private companion object {
        const val SLOW_PID_EVERY = 5
    }
}
