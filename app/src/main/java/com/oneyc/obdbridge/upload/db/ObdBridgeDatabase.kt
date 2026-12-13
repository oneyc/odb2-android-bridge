package com.oneyc.obdbridge.upload.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [PendingFrameEntity::class], version = 1, exportSchema = false)
abstract class ObdBridgeDatabase : RoomDatabase() {

    abstract fun pendingFrameDao(): PendingFrameDao

    companion object {
        private const val NAME = "obdbridge.db"

        fun build(context: Context): ObdBridgeDatabase =
            Room.databaseBuilder(context.applicationContext, ObdBridgeDatabase::class.java, NAME)
                .fallbackToDestructiveMigration()
                .build()
    }
}
