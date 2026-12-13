package com.oneyc.obdbridge.upload.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.oneyc.obdbridge.telemetry.TelemetryFrame
import java.util.UUID

/**
 * Persisted telemetry frame awaiting upload. [frameId] is the primary key so re-enqueuing
 * the same frame (process death, retry) is a no-op.
 */
@Entity(tableName = "pending_frames")
data class PendingFrameEntity(
    @PrimaryKey val frameId: String,
    val sessionId: String,
    val timestampUtcMs: Long,
    val rpm: Double?,
    val speedKph: Double?,
    val coolantTempC: Double?,
    val throttlePosPct: Double?,
    val latitude: Double?,
    val longitude: Double?,
    val gpsAccuracyM: Float?,
    val gpsTimestampUtcMs: Long?,
    val valuesJson: String,
    val enqueuedAtUtcMs: Long,
    val uploaded: Boolean = false,
    val uploadedAtUtcMs: Long? = null
) {
    fun toDomain(): TelemetryFrame = TelemetryFrame(
        frameId = UUID.fromString(frameId),
        sessionId = UUID.fromString(sessionId),
        timestampUtcMs = timestampUtcMs,
        rpm = rpm,
        speedKph = speedKph,
        coolantTempC = coolantTempC,
        throttlePosPct = throttlePosPct,
        latitude = latitude,
        longitude = longitude,
        gpsAccuracyM = gpsAccuracyM,
        gpsTimestampUtcMs = gpsTimestampUtcMs,
        valuesJson = FrameValuesJson.decode(valuesJson)
    )

    companion object {
        fun from(frame: TelemetryFrame, enqueuedAtUtcMs: Long): PendingFrameEntity =
            PendingFrameEntity(
                frameId = frame.frameId.toString(),
                sessionId = frame.sessionId.toString(),
                timestampUtcMs = frame.timestampUtcMs,
                rpm = frame.rpm,
                speedKph = frame.speedKph,
                coolantTempC = frame.coolantTempC,
                throttlePosPct = frame.throttlePosPct,
                latitude = frame.latitude,
                longitude = frame.longitude,
                gpsAccuracyM = frame.gpsAccuracyM,
                gpsTimestampUtcMs = frame.gpsTimestampUtcMs,
                valuesJson = FrameValuesJson.encode(frame.valuesJson),
                enqueuedAtUtcMs = enqueuedAtUtcMs
            )
    }
}
