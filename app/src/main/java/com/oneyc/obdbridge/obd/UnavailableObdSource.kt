package com.oneyc.obdbridge.obd

import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.core.Single

/**
 * Real mode with no configured adapter. It fails loudly instead of silently returning
 * simulated data; Start validation normally prevents this path entirely.
 */
class UnavailableObdSource(private val reason: String) : ObdDataSource {

    private fun error(): IllegalStateException = IllegalStateException(reason)

    override fun connect(): Completable = Completable.error(error())

    override fun disconnect(): Completable = Completable.complete()

    override fun isConnected(): Boolean = false

    override fun pollPid(pid: Pid): Single<PidReading> = Single.error(error())

    override fun startPolling(intervalMs: Long): Flowable<Frame> = Flowable.error(error())

    override fun stopPolling(): Completable = Completable.complete()
}
