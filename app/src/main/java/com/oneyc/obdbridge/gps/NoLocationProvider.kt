package com.oneyc.obdbridge.gps

import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable

/**
 * Used when location permission is denied: never invents coordinates.
 * The engine simply publishes frames without GPS fields.
 */
class NoLocationProvider : LocationProvider {
    override val lastKnownLocation: LocationReading? = null

    override fun startUpdates(): Flowable<LocationReading> = Flowable.empty()

    override fun stopUpdates(): Completable = Completable.complete()
}
