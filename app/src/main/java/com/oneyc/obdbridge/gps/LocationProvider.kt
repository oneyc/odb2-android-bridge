package com.oneyc.obdbridge.gps

import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable

/**
 * GPS abstraction — independent of OBD polling.
 */
interface LocationProvider {
    fun startUpdates(): Flowable<LocationReading>
    fun stopUpdates(): Completable
    val lastKnownLocation: LocationReading?
}

data class LocationReading(
    val latitude: Double,
    val longitude: Double,
    val accuracyM: Float,
    val timestampUtcMs: Long
)
