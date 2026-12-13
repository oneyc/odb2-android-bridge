package com.oneyc.obdbridge.recording

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.oneyc.obdbridge.R
import com.oneyc.obdbridge.di.Injection
import com.oneyc.obdbridge.gps.AndroidLocationProvider
import com.oneyc.obdbridge.gps.FakeLocationProvider
import com.oneyc.obdbridge.gps.LocationProvider
import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.settings.AppSettings
import com.oneyc.obdbridge.settings.SettingsActivity
import com.oneyc.obdbridge.telemetry.TelemetryEngine
import com.oneyc.obdbridge.telemetry.TelemetryFrame
import com.oneyc.obdbridge.trip.TripManager
import com.oneyc.obdbridge.upload.FrameArchiver
import com.oneyc.obdbridge.upload.QueueFlusher
import com.oneyc.obdbridge.upload.UploadManager
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.schedulers.Schedulers
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground recording service: connects the OBD source, fuses GPS, archives frames
 * (upload now or queue offline), and drains the queue periodically.
 *
 * Runs with fakes when no adapter is configured, so it can be exercised on the emulator.
 */
class RecordingService : Service() {

    private val disposables = CompositeDisposable()
    private lateinit var notificationManager: NotificationManager

    private var engine: TelemetryEngine? = null
    private var trip: TripManager? = null
    private var obd: ObdDataSource? = null
    private var frameCounter = 0

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Injection.isInitialized) {
            Log.e(TAG, "Injection not initialized; stopping")
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            startAsForeground(buildNotification(getString(R.string.recording_starting)))
        } catch (error: SecurityException) {
            Log.e(TAG, "Cannot start foreground service (missing permission)", error)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!isRunning.compareAndSet(false, true)) {
            return START_STICKY
        }
        startRecording()
        return START_STICKY
    }

    private fun startRecording() {
        val settings = Injection.settings
        val obd = Injection.obdDataSource
        val gps = chooseLocationProvider()
        val engine = TelemetryEngine(
            obdDataSource = obd,
            locationProvider = gps,
            gpsAccuracyThresholdM = settings.gpsAccuracyThresholdM
        )
        val trip = TripManager(
            onSessionStarted = { engine.startSession(it) },
            onSessionEnded = { engine.endSession(it) }
        )
        val archiver = FrameArchiver(
            uploader = UploadManager(Injection.uploader, maxRetries = 2, baseBackoffMs = 500),
            queue = Injection.frameDao
        )

        this.engine = engine
        this.trip = trip
        this.obd = obd

        // Keep lastKnownLocation fresh for the engine's GPS fusion.
        disposables.add(gps.startUpdates().subscribe({}, { /* no fix / no permission */ }))

        disposables.add(
            obd.connect()
                .andThen(Completable.fromAction { trip.onConnected() })
                .subscribe(
                    { startPolling(engine, trip, archiver, settings.pollingIntervalMs) },
                    { fail(it) }
                )
        )

        disposables.add(
            io.reactivex.rxjava3.core.Observable
                .interval(FLUSH_INTERVAL_SECONDS, TimeUnit.SECONDS)
                .subscribe(
                    { QueueFlusher(Injection.frameDao, Injection.uploader).flush().subscribe({}, {}) },
                    { /* ignore */ }
                )
        )
    }

    private fun startPolling(
        engine: TelemetryEngine,
        trip: TripManager,
        archiver: FrameArchiver,
        pollingIntervalMs: Long
    ) {
        disposables.add(
            engine.startPolling(pollingIntervalMs) { trip.onTelemetryReceived() }
                .subscribe(
                    { frame -> onFrame(frame, archiver) },
                    { fail(it) }
                )
        )
        updateNotification(getString(R.string.recording_running))
    }

    private fun onFrame(frame: TelemetryFrame, archiver: FrameArchiver) {
        archiver.archive(frame).subscribe({}, { Log.w(TAG, "archive failed", it) })
        frameCounter++
        if (frameCounter % NOTIFICATION_UPDATE_EVERY == 0) {
            val rpm = frame.rpm?.let { "%.0f".format(it) } ?: "--"
            updateNotification(getString(R.string.recording_rpm, rpm))
        }
    }

    private fun chooseLocationProvider(): LocationProvider {
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return if (granted) AndroidLocationProvider(this) else FakeLocationProvider()
    }

    private fun fail(error: Throwable) {
        Log.e(TAG, "Recording stopped", error)
        updateNotification(getString(R.string.recording_error, error.message.orEmpty()))
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning.set(false)
        disposables.clear()
        engine?.stopPolling()?.subscribeOn(Schedulers.io())?.subscribe({}, {})
        obd?.disconnect()?.subscribeOn(Schedulers.io())?.subscribe({}, {})
        trip?.onDisconnected()
        engine = null
        trip = null
        obd = null
        super.onDestroy()
    }

    private fun startAsForeground(notification: Notification) {
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun updateNotification(text: String) {
        if (!isRunning.get()) return
        runCatching { notificationManager.notify(NOTIFICATION_ID, buildNotification(text)) }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.recording_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "obd_bridge_recording"
        private const val FLUSH_INTERVAL_SECONDS = 15L
        private const val NOTIFICATION_UPDATE_EVERY = 5
        private const val TAG = "RecordingService"

        val isRunning = AtomicBoolean(false)
    }
}
