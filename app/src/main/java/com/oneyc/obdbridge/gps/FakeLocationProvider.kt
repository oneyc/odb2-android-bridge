package com.oneyc.obdbridge.gps

import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.schedulers.Schedulers

/**
 * FakeLocationProvider — Simulates GPS with controllable accuracy/timestamp.
 */
class FakeLocationProvider(
    private val clock: com.oneyc.obdbridge.core.Clock = com.oneyc.obdbridge.core.SystemClock
) : LocationProvider {

    var currentLocation: LocationReading? = null

    override val lastKnownLocation: LocationReading?
        get() = currentLocation

    override fun startUpdates(): Flowable<LocationReading> = Flowable.interval(1000, java.util.concurrent.TimeUnit.MILLISECONDS)
        .map { _ ->
            currentLocation ?: LocationReading(37.7749, -122.4194, 10.0f, clock.nowUtcMs())
        }

    override fun stopUpdates(): Completable = Completable.complete()

    fun setLocation(lat: Double, lon: Double, accuracy: Float = 10.0f) {
        currentLocation = LocationReading(lat, lon, accuracy, clock.nowUtcMs())
    }
}
