package com.oneyc.obdbridge.upload

import com.oneyc.obdbridge.core.Clock
import com.oneyc.obdbridge.core.SystemClock
import com.oneyc.obdbridge.upload.db.PendingFrameDao
import com.oneyc.obdbridge.upload.db.PendingFrameEntity
import java.util.UUID

/** [FrameDao] backed by Room; converts between the entity and the domain frame. */
class RoomFrameDao(
    private val dao: PendingFrameDao,
    private val clock: Clock = SystemClock
) : FrameDao {

    override suspend fun insertFrame(frame: com.oneyc.obdbridge.telemetry.TelemetryFrame): Long =
        dao.insert(PendingFrameEntity.from(frame, clock.nowUtcMs()))

    override suspend fun getPendingFrames(limit: Int): List<com.oneyc.obdbridge.telemetry.TelemetryFrame> =
        dao.pending(limit).map { it.toDomain() }

    override suspend fun markUploaded(frameIds: List<UUID>): Int =
        dao.markUploaded(frameIds.map(UUID::toString), clock.nowUtcMs())

    override suspend fun deleteUploadedOlderThan(days: Int): Int =
        dao.deleteUploadedBefore(clock.nowUtcMs() - days.toLong() * MILLIS_PER_DAY)

    override suspend fun countPending(): Int = dao.countPending()

    private companion object {
        const val MILLIS_PER_DAY = 86_400_000L
    }
}
