package com.oneyc.obdbridge.upload

import com.oneyc.obdbridge.telemetry.TelemetryFrame
import java.util.UUID

/**
 * Persistence abstraction — Room/SQLite.
 */
interface FrameDao {
    suspend fun insertFrame(frame: TelemetryFrame): Long
    suspend fun getPendingFrames(limit: Int): List<TelemetryFrame>
    suspend fun markUploaded(frameIds: List<UUID>): Int
    suspend fun deleteUploadedOlderThan(days: Int): Int
    suspend fun countPending(): Int
}
