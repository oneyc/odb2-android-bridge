package com.oneyc.obdbridge.trip

import android.content.Context
import android.annotation.SuppressLint
import java.util.UUID

/**
 * Trip state as stored on disk. [lastSampleAtUtcMs] is the last time a raw OBD sample
 * arrived, used to decide whether a dead process's trip is recent enough to resume.
 */
data class PersistedTripState(
    val phase: TripPhase,
    val sessionId: String?,
    val startedAtUtcMs: Long,
    val disconnectAtUtcMs: Long,
    val minTripMet: Boolean,
    val lastSampleAtUtcMs: Long
) {
    fun sessionUuid(): UUID? = sessionId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
}

/**
 * Small, non-sensitive persistence layer for the trip state machine.
 *
 * Deliberately **not** encrypted: it holds no credentials, and it must remain readable
 * even when the keystore-backed settings storage is unavailable. Writes are `apply()`
 * (asynchronous), so they never block the polling thread.
 */
class TripStateStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** True while the user wants recording to run; false after Stop or trip end. */
    var recordingRequested: Boolean
        get() = prefs.getBoolean(KEY_RECORDING_REQUESTED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_RECORDING_REQUESTED, value).apply()
        }

    /** Mode + adapter that produced the saved trip; used to refuse cross-source resume. */
    var sourceFingerprint: String?
        get() = prefs.getString(KEY_SOURCE_FINGERPRINT, null)
        set(value) {
            prefs.edit().putString(KEY_SOURCE_FINGERPRINT, value).apply()
        }

    fun load(): PersistedTripState? {
        val phase = prefs.getString(KEY_PHASE, null)
            ?.let { runCatching { TripPhase.valueOf(it) }.getOrNull() }
            ?: return null
        return PersistedTripState(
            phase = phase,
            sessionId = prefs.getString(KEY_SESSION_ID, null),
            startedAtUtcMs = prefs.getLong(KEY_STARTED_AT, 0L),
            disconnectAtUtcMs = prefs.getLong(KEY_DISCONNECT_AT, 0L),
            minTripMet = prefs.getBoolean(KEY_MIN_TRIP_MET, false),
            lastSampleAtUtcMs = prefs.getLong(KEY_LAST_SAMPLE_AT, 0L)
        )
    }

    /** Persist a state transition. Called only when the trip state actually changes. */
    fun saveSnapshot(snapshot: TripSnapshot, lastSampleAtUtcMs: Long) {
        prefs.edit()
            .putString(KEY_PHASE, snapshot.phase.name)
            .putString(KEY_SESSION_ID, snapshot.sessionId?.toString())
            .putLong(KEY_STARTED_AT, snapshot.startedAtUtcMs)
            .putLong(KEY_DISCONNECT_AT, snapshot.disconnectAtUtcMs)
            .putBoolean(KEY_MIN_TRIP_MET, snapshot.minTripMet)
            .putLong(KEY_LAST_SAMPLE_AT, lastSampleAtUtcMs)
            .apply()
    }

    /** Refresh only the "last evidence of life" timestamp; state is unchanged. */
    fun saveHeartbeat(lastSampleAtUtcMs: Long) {
        // Never move the persisted timestamp backwards: the tick and a state-change write
        // can race, and a stale value must not shorten the resume window.
        if (lastSampleAtUtcMs <= prefs.getLong(KEY_LAST_SAMPLE_AT, 0L)) return
        prefs.edit().putLong(KEY_LAST_SAMPLE_AT, lastSampleAtUtcMs).apply()
    }

    /** Drop the trip but keep the user's recording intent. */
    fun clearTrip() {
        prefs.edit()
            .remove(KEY_PHASE)
            .remove(KEY_SESSION_ID)
            .remove(KEY_STARTED_AT)
            .remove(KEY_DISCONNECT_AT)
            .remove(KEY_MIN_TRIP_MET)
            .remove(KEY_LAST_SAMPLE_AT)
            .remove(KEY_SOURCE_FINGERPRINT)
            .apply()
    }

    /**
     * Terminal write used when recording stops (user Stop, debounce expiry, fatal error).
     * Uses one synchronous `commit()` so a process kill cannot leave "recording requested"
     * or an active trip on disk and resurrect it on the next START_STICKY restart.
     */
    @SuppressLint("ApplySharedPref")
    fun markStoppedAndClearTrip() {
        prefs.edit()
            .putBoolean(KEY_RECORDING_REQUESTED, false)
            .remove(KEY_PHASE)
            .remove(KEY_SESSION_ID)
            .remove(KEY_STARTED_AT)
            .remove(KEY_DISCONNECT_AT)
            .remove(KEY_MIN_TRIP_MET)
            .remove(KEY_LAST_SAMPLE_AT)
            .remove(KEY_SOURCE_FINGERPRINT)
            .commit()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val PREFS = "trip_state"
        const val KEY_PHASE = "phase"
        const val KEY_SESSION_ID = "session_id"
        const val KEY_STARTED_AT = "started_at"
        const val KEY_DISCONNECT_AT = "disconnect_at"
        const val KEY_MIN_TRIP_MET = "min_trip_met"
        const val KEY_LAST_SAMPLE_AT = "last_sample_at"
        const val KEY_RECORDING_REQUESTED = "recording_requested"
        const val KEY_SOURCE_FINGERPRINT = "source_fingerprint"
    }
}
