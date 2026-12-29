package com.insta360sync.core.database

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        MediaClipEntity::class,
        ClipFileEntity::class,
        TransferSessionEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class SyncCatalogDatabase : RoomDatabase() {
    abstract fun syncCatalogDao(): SyncCatalogDao

    companion object {
        const val DATABASE_NAME = "insta360_drive_sync.db"
    }
}
