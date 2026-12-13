package com.oneyc.obdbridge.upload.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface PendingFrameDao {

    /** Returns the row id, or -1 when [frame] already exists (dedup by frameId). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(frame: PendingFrameEntity): Long

    @Query("SELECT * FROM pending_frames WHERE uploaded = 0 ORDER BY timestampUtcMs ASC LIMIT :limit")
    suspend fun pending(limit: Int): List<PendingFrameEntity>

    @Query("UPDATE pending_frames SET uploaded = 1, uploadedAtUtcMs = :uploadedAt WHERE frameId IN (:frameIds)")
    suspend fun markUploaded(frameIds: List<String>, uploadedAt: Long): Int

    @Query("DELETE FROM pending_frames WHERE uploaded = 1 AND uploadedAtUtcMs IS NOT NULL AND uploadedAtUtcMs < :cutoff")
    suspend fun deleteUploadedBefore(cutoff: Long): Int

    @Query("SELECT COUNT(*) FROM pending_frames WHERE uploaded = 0")
    suspend fun countPending(): Int

    @Query("SELECT COUNT(*) FROM pending_frames")
    suspend fun countAll(): Int
}
