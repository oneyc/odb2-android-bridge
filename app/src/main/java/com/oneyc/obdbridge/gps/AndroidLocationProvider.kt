package com.oneyc.obdbridge.gps

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.oneyc.obdbridge.core.Clock
import com.oneyc.obdbridge.core.SystemClock
import io.reactivex.rxjava3.core.BackpressureStrategy
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Flowable

/**
 * Android [LocationProvider] backed by [LocationManager] (GPS + network).
 *
 * `lastKnownLocation` is what [com.oneyc.obdbridge.telemetry.TelemetryEngine] reads; the
 * recording service also subscribes to [startUpdates] so that value stays fresh.
 * Without location permission it reports null / errors instead of crashing.
 */
class AndroidLocationProvider(
    private val context: Context,
    private val clock: Clock = SystemClock,
    private val minIntervalMs: Long = 1_000L
) : LocationProvider {

    private val manager =
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    @Volatile
    private var last: LocationReading? = null

    private var listener: LocationListener? = null

    override val lastKnownLocation: LocationReading?
        get() = last ?: readLastKnown()

    @SuppressLint("MissingPermission")
    private fun readLastKnown(): LocationReading? {
        if (!hasPermission()) return null
        val location = runCatching { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) }
            .getOrNull()
            ?: runCatching { manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
        return location?.toReading()?.also { last = it }
    }

    @SuppressLint("MissingPermission")
    override fun startUpdates(): Flowable<LocationReading> =
        Flowable.create({ emitter ->
            if (!hasPermission()) {
                emitter.onError(SecurityException("ACCESS_FINE_LOCATION permission is required"))
                return@create
            }

            val locationListener = LocationListener { location ->
                val reading = location.toReading()
                last = reading
                if (!emitter.isCancelled) emitter.onNext(reading)
            }
            listener = locationListener

            runCatching {
                manager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, minIntervalMs, 0f, locationListener, Looper.getMainLooper()
                )
                manager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, minIntervalMs, 0f, locationListener, Looper.getMainLooper()
                )
            }.onFailure { emitter.onError(it) }

            emitter.setCancellable {
                runCatching { manager.removeUpdates(locationListener) }
                if (listener === locationListener) listener = null
            }
        }, BackpressureStrategy.LATEST)

    override fun stopUpdates(): Completable = Completable.fromAction {
        listener?.let { runCatching { manager.removeUpdates(it) } }
        listener = null
    }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun Location.toReading(): LocationReading {
        val accuracy = if (hasAccuracy()) accuracy else Float.MAX_VALUE
        return LocationReading(latitude, longitude, accuracy, clock.nowUtcMs())
    }
}
