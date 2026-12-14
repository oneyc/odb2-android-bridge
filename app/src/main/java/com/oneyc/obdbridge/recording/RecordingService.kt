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
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.oneyc.obdbridge.R
import com.oneyc.obdbridge.config.RecordingMode
import com.oneyc.obdbridge.di.Injection
import com.oneyc.obdbridge.gps.AndroidLocationProvider
import com.oneyc.obdbridge.gps.LocationProvider
import com.oneyc.obdbridge.gps.NoLocationProvider
import com.oneyc.obdbridge.obd.ObdDataSource
import com.oneyc.obdbridge.settings.SettingsActivity
import com.oneyc.obdbridge.telemetry.TelemetryEngine
import com.oneyc.obdbridge.telemetry.TelemetryFrame
import com.oneyc.obdbridge.trip.RestoreDecision
import com.oneyc.obdbridge.trip.TripManager
import com.oneyc.obdbridge.trip.TripRestorePolicy
import com.oneyc.obdbridge.trip.TripStateStore
import com.oneyc.obdbridge.upload.FrameArchiver
import com.oneyc.obdbridge.upload.QueueFlusher
import com.oneyc.obdbridge.upload.TelemetryUploader
import com.oneyc.obdbridge.upload.UploadManager
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.schedulers.Schedulers
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground recording service: connects the OBD source, fuses GPS, archives frames
 * (upload now or queue offline), and drains the queue periodically.
 *
 * Trip lifecycle:
 * - a trip starts on the first OBD sample;
 * - a link loss puts the trip in a 60s debounce window while reconnect attempts run;
 * - data before the window expires resumes the same session;
 * - expiry closes the session, persists "stopped", and stops the service.
 *
 * Trip state is persisted so a process kill can resume a recent trip, but never a trip
 * that was intentionally stopped or one older than the debounce window.
 */
class RecordingService : Service() {

    private val disposables = CompositeDisposable()
    private lateinit var notificationManager: NotificationManager
    private lateinit var tripStore: TripStateStore

    private var engine: TelemetryEngine? = null
    private var trip: TripManager? = null
    private var obd: ObdDataSource? = null
    private var uploader: TelemetryUploader? = null
    private var archiver: FrameArchiver? = null
    private var pollingDisposable: Disposable? = null
    private var connectDisposable: Disposable? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var lastSampleAtUtcMs: Long = 0L

    @Volatile
    private var linkReady: Boolean = false

    @Volatile
    private var recordingRequested: Boolean = false

    @Volatile
    private var demoMode: Boolean = false

    @Volatile
    private var lastHeartbeatAtUtcMs: Long = 0L

    @Volatile
    private var recordingStartedAtUtcMs: Long = 0L

    @Volatile
    private var nextReconnectAtUtcMs: Long = 0L

    @Volatile
    private var pollingIntervalMs: Long = DEFAULT_POLLING_INTERVAL_MS

    @Volatile
    private var watchdogMs: Long = DEFAULT_WATCHDOG_MS

    private val connectInFlight = AtomicBoolean(false)
    private val ending = AtomicBoolean(false)
    private val wakeLockMonitor = Any()
    private var frameCounter = 0

    override fun onCreate() {
        super.onCreate()
        currentInstance.set(this)
        notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        tripStore = TripStateStore(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Injection.isInitialized) {
            Log.e(TAG, "Secure settings unavailable; stopping")
            postStoppedNotification(getString(R.string.recording_secure_storage_unavailable))
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_STOP) {
            shutdown(message = null)
            return START_NOT_STICKY
        }

        // A duplicate Start must not re-read settings mid-session or change FGS types.
        if (isRunning.get()) {
            recordingRequested = tripStore.recordingRequested
            return START_STICKY
        }

        // A null intent means Android restarted a START_STICKY service. Only resume if the
        // user still wants recording; an explicit Start (non-redelivered) turns it on.
        val redelivered = (flags and START_FLAG_REDELIVERY) != 0
        val explicitStart = intent != null && !redelivered &&
            (intent.action == null || intent.action == ACTION_START)
        if (explicitStart) {
            tripStore.recordingRequested = true
        } else if (!tripStore.recordingRequested) {
            Log.i(TAG, "Restarted without a recording request; stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        recordingRequested = tripStore.recordingRequested
        demoMode = Injection.settings.recordingMode == RecordingMode.DEMO

        try {
            startAsForeground(buildNotification(statusText(R.string.recording_starting)))
        } catch (error: RuntimeException) {
            // Includes ForegroundServiceStartNotAllowedException on API 31+.
            Log.e(TAG, "Cannot start foreground service", error)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!isRunning.compareAndSet(false, true)) {
            return START_STICKY
        }
        runCatching { startRecording() }.onFailure { error ->
            Log.e(TAG, "Failed to start recording", error)
            shutdown(statusText(R.string.recording_error, error.message.orEmpty()))
        }
        return START_STICKY
    }

    private fun startRecording() {
        val settings = Injection.settings
        demoMode = settings.recordingMode == RecordingMode.DEMO
        val config = settings.recordingConfig()
        if (!config.isConfigured) {
            shutdown(statusText(R.string.recording_config_incomplete))
            return
        }
        val obd = Injection.obdSourceFactory()
        val uploader = Injection.uploaderFactory()
        val gps = chooseLocationProvider()

        pollingIntervalMs = settings.pollingIntervalMs
        watchdogMs = maxOf(DEFAULT_WATCHDOG_MS, pollingIntervalMs * 2)
        lastSampleAtUtcMs = 0L
        lastHeartbeatAtUtcMs = 0L
        recordingStartedAtUtcMs = System.currentTimeMillis()
        nextReconnectAtUtcMs = 0L
        linkReady = false
        frameCounter = 0
        acquireWakeLock()

        val engine = TelemetryEngine(
            obdDataSource = obd,
            locationProvider = gps,
            gpsAccuracyThresholdM = settings.gpsAccuracyThresholdM
        )
        val trip = TripManager(
            onSessionStarted = { engine.startSession(it) },
            onSessionEnded = { engine.endSession(it) },
            onStateChanged = { snapshot ->
                tripStore.saveSnapshot(snapshot, lastSampleAtUtcMs)
            }
        )
        val archiver = FrameArchiver(
            uploader = UploadManager(uploader, maxRetries = 2, baseBackoffMs = 500),
            queue = Injection.frameDao
        )

        this.engine = engine
        this.trip = trip
        this.obd = obd
        this.uploader = uploader
        this.archiver = archiver
        runningConfigFingerprint = settings.runtimeFingerprint()

        val sourceFingerprint = "${settings.recordingMode.name}|${settings.obdDeviceAddress.trim()}"
        val savedSource = tripStore.sourceFingerprint
        if (savedSource != null && savedSource != sourceFingerprint) {
            Log.i(TAG, "Recording source changed; abandoning the previous saved trip")
            tripStore.clearTrip()
        }

        restoreSavedTrip(trip)
        // Write after restore: an abandoned trip clears this key, and the new trip still
        // needs a source marker for the next process restart.
        tripStore.sourceFingerprint = sourceFingerprint

        // Keep lastKnownLocation fresh for the engine's GPS fusion.
        disposables.add(
            gps.startUpdates().subscribe({}, { Log.d(TAG, "GPS updates unavailable", it) })
        )

        connectObd()

        disposables.add(
            Observable.interval(TICK_INTERVAL_MS, TICK_INTERVAL_MS, TimeUnit.MILLISECONDS, Schedulers.computation())
                .subscribe(
                    { onTick() },
                    { error ->
                        Log.e(TAG, "Trip tick failed; stopping", error)
                        shutdown(statusText(R.string.recording_error, error.message.orEmpty()))
                    }
                )
        )

        if (!demoMode && config.backendConfigured) {
            disposables.add(
                Observable.interval(FLUSH_INTERVAL_SECONDS, TimeUnit.SECONDS)
                    .subscribe(
                        { QueueFlusher(Injection.frameDao, uploader).flush().subscribe({}, {}) },
                        { /* ignore */ }
                    )
            )
        }
    }

    /**
     * Resume a trip that survived process death, or abandon one that is too old.
     * The saved `recordingRequested` flag was already checked by [onStartCommand].
     */
    private fun restoreSavedTrip(trip: TripManager) {
        val saved = tripStore.load() ?: return
        val now = System.currentTimeMillis()
        when (val decision = TripRestorePolicy.decide(
            saved = saved,
            nowUtcMs = now,
            resumeGapMs = RESUME_GAP_MS,
            debounceMs = TripManager.DEFAULT_DEBOUNCE_MS
        )) {
            RestoreDecision.Ignore -> Unit

            RestoreDecision.Abandon -> {
                Log.i(TAG, "Saved trip is too old to resume; starting a fresh one")
                tripStore.clearTrip()
            }

            is RestoreDecision.ResumeActive -> {
                Log.i(TAG, "Resuming active trip ${decision.sessionId}")
                // Do not let the watchdog fire before the adapter has reconnected.
                lastSampleAtUtcMs = now
                trip.restoreActive(
                    sessionId = decision.sessionId,
                    startedAtUtcMs = decision.startedAtUtcMs,
                    minTripMet = decision.minTripMet
                )
            }

            is RestoreDecision.ResumeDebouncing -> {
                Log.i(TAG, "Resuming debouncing trip ${decision.sessionId}")
                lastSampleAtUtcMs = saved.lastSampleAtUtcMs
                nextReconnectAtUtcMs = now
                trip.restoreDebouncing(
                    sessionId = decision.sessionId,
                    startedAtUtcMs = decision.startedAtUtcMs,
                    disconnectAtUtcMs = decision.disconnectAtUtcMs,
                    minTripMet = decision.minTripMet
                )
            }
        }
    }

    private fun connectObd() {
        val obd = obd ?: return
        if (!connectInFlight.compareAndSet(false, true)) return
        linkReady = false
        connectDisposable?.dispose()
        connectDisposable = obd.disconnect()
            .andThen(obd.connect())
            .timeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .subscribeOn(Schedulers.io())
            .subscribe(
                {
                    if (ending.get()) {
                        // A Stop may have raced the blocking connect. Close the socket that
                        // was published just before connect() returned.
                        connectInFlight.set(false)
                        disconnectIfOwner(obd)
                        return@subscribe
                    }
                    linkReady = true
                    connectInFlight.set(false)
                    lastSampleAtUtcMs = System.currentTimeMillis()
                    runCatching { startPollingLoop() }.onFailure {
                        shutdown(statusText(R.string.recording_error, it.message.orEmpty()))
                    }
                },
                { error ->
                    linkReady = false
                    connectInFlight.set(false)
                    onConnectFailed(error)
                }
            )
    }

    private fun onConnectFailed(error: Throwable) {
        if (ending.get()) return
        val trip = trip
        if (trip != null && trip.sessionId != null) {
            // There is still a trip to save: treat this as a link loss and keep retrying.
            Log.w(TAG, "OBD connect failed; retrying while the trip waits", error)
            trip.onDisconnected()
        } else {
            // A first connect can fail on a cold adapter (ATZ > 2s) or a wrong MAC.
            // Keep retrying until the startup no-data timeout ends the service.
            Log.w(TAG, "OBD connect failed; retrying before startup timeout", error)
        }
        val proposed = System.currentTimeMillis() + RECONNECT_INTERVAL_MS
        if (nextReconnectAtUtcMs == 0L || nextReconnectAtUtcMs > proposed) {
            nextReconnectAtUtcMs = proposed
        }
    }

    private fun attemptReconnect() {
        if (ending.get() || !recordingRequested) {
            connectInFlight.set(false)
            return
        }
        // A sample may have resumed the trip between the tick's check and this call.
        // Do not tear down a link that just became healthy again.
        if (trip?.isActive == true) {
            connectInFlight.set(false)
            return
        }
        val obd = obd ?: run {
            connectInFlight.set(false)
            return
        }
        linkReady = false
        stopPollingLoop()
        connectDisposable?.dispose()
        connectDisposable = obd.disconnect()
            .andThen(obd.connect())
            .timeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .subscribeOn(Schedulers.io())
            .subscribe(
                {
                    if (ending.get()) {
                        connectInFlight.set(false)
                        disconnectIfOwner(obd)
                        return@subscribe
                    }
                    Log.i(TAG, "OBD reconnected")
                    linkReady = true
                    connectInFlight.set(false)
                    // Give the fresh link a watchdog grace period before requiring data.
                    lastSampleAtUtcMs = System.currentTimeMillis()
                    runCatching { startPollingLoop() }.onFailure {
                        shutdown(statusText(R.string.recording_error, it.message.orEmpty()))
                    }
                },
                { error ->
                    linkReady = false
                    connectInFlight.set(false)
                    Log.w(TAG, "OBD reconnect failed; will retry", error)
                }
            )
    }

    private fun startPollingLoop() {
        if (ending.get()) return
        val engine = engine ?: return
        val trip = trip ?: return
        val archiver = archiver ?: return

        pollingDisposable?.dispose()
        pollingDisposable = runCatching {
            engine.startPolling(pollingIntervalMs) { frame ->
                if (ending.get()) return@startPolling
                lastSampleAtUtcMs = frame.timestampMs
                val wasActive = trip.isActive
                trip.onTelemetryReceived()
                if (!wasActive && trip.isActive) {
                    updateNotification(statusText(R.string.recording_running))
                }
            }.subscribe(
                { frame -> onFrame(frame, archiver) },
                { error -> shutdown(statusText(R.string.recording_error, error.message.orEmpty())) }
            )
        }.getOrElse { error ->
            shutdown(statusText(R.string.recording_error, error.message.orEmpty()))
            null
        }
        updateNotification(statusText(R.string.recording_running))
    }

    private fun stopPollingLoop() {
        pollingDisposable?.dispose()
        pollingDisposable = null
        // Subscribe on the current thread: the engine's clearSubscription() must run before
        // a reconnect can install a new polling subscription, or the late cancel would kill it.
        engine?.stopPolling()?.subscribe({}, {})
    }

    /**
     * One-second heartbeat:
     * - persist "last evidence of life" for process-death resume;
     * - detect a silent link loss (the ELM client swallows per-PID errors);
     * - retry the adapter while a trip is debouncing;
     * - close the trip when the debounce window expires.
     */
    private fun onTick() {
        if (ending.get()) return
        val trip = trip ?: return
        val now = System.currentTimeMillis()

        if (!ending.get() && wakeLock?.isHeld != true) acquireWakeLock()

        // Check expiry before any retry: an expiry tick must never start a new connect.
        if (trip.isDebounceExpired()) {
            shutdown(statusText(R.string.recording_trip_ended))
            return
        }

        // A start that never produces data should not leave a foreground service running
        // forever (e.g. ignition still off, or the adapter is not answering).
        if (trip.sessionId == null && now - recordingStartedAtUtcMs >= STARTUP_NO_DATA_TIMEOUT_MS) {
            shutdown(statusText(R.string.recording_no_data))
            return
        }

        if (trip.sessionId != null && now - lastHeartbeatAtUtcMs >= HEARTBEAT_INTERVAL_MS) {
            tripStore.saveHeartbeat(lastSampleAtUtcMs)
            lastHeartbeatAtUtcMs = now
        }

        if (trip.isActive) {
            val noData = lastSampleAtUtcMs > 0L && now - lastSampleAtUtcMs > watchdogMs
            if (noData && !connectInFlight.get()) {
                Log.w(TAG, "No OBD data for ${now - lastSampleAtUtcMs} ms; link lost")
                trip.onDisconnected()
                linkReady = false
                stopPollingLoop()
                nextReconnectAtUtcMs = now + RECONNECT_INTERVAL_MS
                updateNotification(statusText(R.string.recording_reconnecting))
            }
        }

        // Retry a failed first connect, and keep resetting a debouncing adapter. A
        // reconnect can "succeed" at the socket level but still return no PIDs, so also
        // retry when a debouncing trip has had no sample for a full retry interval.
        val silentDebounce = trip.isDebouncing &&
            lastSampleAtUtcMs > 0L &&
            now - lastSampleAtUtcMs >= RECONNECT_INTERVAL_MS
        val shouldRetry = !linkReady || silentDebounce
        if (!trip.isActive && shouldRetry && !connectInFlight.get() &&
            recordingRequested && now >= nextReconnectAtUtcMs
        ) {
            if (connectInFlight.compareAndSet(false, true)) {
                nextReconnectAtUtcMs = now + RECONNECT_INTERVAL_MS
                attemptReconnect()
            }
        }
    }

    private fun onFrame(frame: TelemetryFrame, archiver: FrameArchiver) {
        if (ending.get()) return
        archiver.archive(frame).subscribe({}, { Log.w(TAG, "archive failed", it) })
        frameCounter++
        if (frameCounter % NOTIFICATION_UPDATE_EVERY == 0) {
            val rpm = frame.rpm?.let { "%.0f".format(it) } ?: "--"
            updateNotification(statusText(R.string.recording_rpm, rpm))
        }
    }

    private fun chooseLocationProvider(): LocationProvider {
        // Demo never uses the phone's real location.
        if (demoMode) return NoLocationProvider()
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return if (granted) AndroidLocationProvider(this) else NoLocationProvider()
    }

    /**
     * Single shutdown path for user Stop, debounce expiry, and fatal errors. Persists the
     * stopped state *before* stopping so a restart cannot resurrect the trip.
     */
    private fun shutdown(message: String?) {
        if (!ending.compareAndSet(false, true)) {
            stopSelf()
            return
        }
        Log.i(TAG, "Stopping recording${message?.let { ": $it" } ?: ""}")
        recordingRequested = false
        val owner = currentInstance.get()
        if (owner == null || owner === this) {
            runningConfigFingerprint = null
        }

        // Stop accepting samples first, then persist the terminal state with a synchronous
        // commit, then close the engine session. A late frame cannot create a new trip, and
        // a process kill cannot leave a resumable "recording requested" trip on disk.
        pollingDisposable?.dispose()
        pollingDisposable = null
        trip?.stopAcceptingTelemetry()
        tripStore.markStoppedAndClearTrip()
        runCatching { trip?.endTripNow(notifyStateChanged = false) }
            .onFailure { Log.w(TAG, "Failed to close the trip cleanly", it) }

        if (message != null) {
            postStoppedNotification(message)
        }
        stopEverything()
        stopSelf()
    }

    private fun stopEverything() {
        pollingDisposable?.dispose()
        pollingDisposable = null
        // Do not dispose the connect chain. Its blocking socket connect is not
        // cancellation-aware, and disposing suppresses the completion callback that closes
        // a socket published after shutdown. The transport's generation guard closes it if
        // disconnect ran first; otherwise the callback's `ending` branch closes it.
        connectDisposable = null
        disposables.clear()
        engine?.stopPolling()?.subscribe({}, {})
        obd?.let { disconnectIfOwner(it) }
        releaseWakeLock()
    }

    /**
     * A old service instance can finish a blocking connect after a newer instance has
     * already reconnected. Disconnecting then would close the *new* socket, so only the
     * current instance (or no instance at all) is allowed to tear the adapter down.
     */
    private fun disconnectIfOwner(obd: ObdDataSource) {
        val owner = currentInstance.get()
        if (owner != null && owner !== this) {
            Log.d(TAG, "Skipping disconnect: a newer service instance owns the adapter")
            return
        }
        obd.disconnect().subscribeOn(Schedulers.io()).subscribe({}, {})
    }

    private fun acquireWakeLock() {
        synchronized(wakeLockMonitor) {
            if (ending.get() || wakeLock?.isHeld == true) return
            val powerManager = getSystemService(POWER_SERVICE) as? PowerManager ?: return
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }
    }

    private fun releaseWakeLock() {
        synchronized(wakeLockMonitor) {
            wakeLock?.let { lock ->
                if (lock.isHeld) runCatching { lock.release() }
            }
            wakeLock = null
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning.set(false)
        // The service is going away. Mark it so any in-flight connect closes its socket
        // instead of starting polling on a dead service.
        ending.set(true)
        // Never end or debounce the trip here: the state was already persisted by the
        // explicit shutdown path, or must survive a system kill for resume.
        stopEverything()
        engine = null
        trip = null
        obd = null
        uploader = null
        archiver = null
        if (currentInstance.get() === this) {
            runningConfigFingerprint = null
        }
        currentInstance.compareAndSet(this, null)
        super.onDestroy()
    }

    private fun startAsForeground(notification: Notification) {
        // Demo mode does not touch Bluetooth, so it only needs the location type.
        // This also lets demo start on API 34 without BLUETOOTH_CONNECT.
        val type = if (demoMode) {
            // Demo uses fake data and no GPS; no runtime dangerous permission is needed.
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun updateNotification(text: String) {
        if (!isRunning.get()) return
        runCatching { notificationManager.notify(NOTIFICATION_ID, buildNotification(text)) }
    }

    private fun statusText(resId: Int, vararg args: Any): String {
        val text = getString(resId, *args)
        return if (demoMode) getString(R.string.recording_demo_prefix, text) else text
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

    private fun postStoppedNotification(text: String) {
        runCatching {
            notificationManager.notify(
                INFO_NOTIFICATION_ID,
                buildNotification(text, ongoing = false)
            )
        }
    }

    private fun buildNotification(text: String, ongoing: Boolean = true): Notification {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(pendingIntent)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 1
        const val ACTION_START = "com.oneyc.obdbridge.action.START_RECORDING"
        const val ACTION_STOP = "com.oneyc.obdbridge.action.STOP_RECORDING"

        private const val INFO_NOTIFICATION_ID = 2
        private const val CHANNEL_ID = "obd_bridge_recording"
        private const val FLUSH_INTERVAL_SECONDS = 15L
        private const val NOTIFICATION_UPDATE_EVERY = 5
        private const val TICK_INTERVAL_MS = 1_000L
        private const val HEARTBEAT_INTERVAL_MS = 5_000L
        private const val DEFAULT_WATCHDOG_MS = 5_000L
        private const val STARTUP_NO_DATA_TIMEOUT_MS = 60_000L
        private const val RECONNECT_INTERVAL_MS = 10_000L
        private const val CONNECT_TIMEOUT_SECONDS = 20L
        private const val DEFAULT_POLLING_INTERVAL_MS = 500L
        private const val WAKE_LOCK_TIMEOUT_MS = 12L * 60L * 60L * 1_000L
        private const val WAKE_LOCK_TAG = "ObdBridge:recording"

        /** Matches the debounce window: a gap longer than this starts a new trip. */
        private const val RESUME_GAP_MS = TripManager.DEFAULT_DEBOUNCE_MS

        private const val TAG = "RecordingService"

        val isRunning = AtomicBoolean(false)

        /** Fingerprint of the config the live service started with; null when stopped. */
        @Volatile
        var runningConfigFingerprint: String? = null
            private set

        /** Newest live instance; older instances must not disconnect the adapter. */
        private val currentInstance = AtomicReference<RecordingService?>()
    }
}
