package com.insta360sync.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncCatalogDao {

    @Transaction
    @Query("SELECT * FROM media_clips ORDER BY captureTimeMs DESC")
    fun observeAllClips(): Flow<List<MediaClipWithFiles>>

    @Transaction
    @Query("SELECT * FROM media_clips ORDER BY captureTimeMs DESC")
    suspend fun getAllClipsOnce(): List<MediaClipWithFiles>

    @Transaction
    @Query("SELECT * FROM media_clips WHERE clipId = :clipId LIMIT 1")
    suspend fun getClipById(clipId: String): MediaClipWithFiles?

    @Query("SELECT * FROM clip_files")
    suspend fun getAllClipFilesOnce(): List<ClipFileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertClips(clips: List<MediaClipEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertClipFiles(files: List<ClipFileEntity>)

    @Query("DELETE FROM media_clips WHERE clipId NOT IN (:keepClipIds)")
    suspend fun deleteClipsNotIn(keepClipIds: List<String>)

    @Query("DELETE FROM media_clips")
    suspend fun deleteAllClips()

    @Query("UPDATE media_clips SET syncState = :syncState, lastError = :lastError WHERE clipId = :clipId")
    suspend fun updateClipState(clipId: String, syncState: String, lastError: String?)

    @Query("UPDATE media_clips SET thumbnailPath = :thumbnailPath, durationMs = COALESCE(:durationMs, durationMs) WHERE clipId = :clipId")
    suspend fun updateClipThumbnail(clipId: String, thumbnailPath: String?, durationMs: Long?)

    @Query(
        """
        UPDATE clip_files
        SET localMd5 = :localMd5,
            driveFileId = :driveFileId,
            remoteSizeBytes = :remoteSizeBytes,
            remoteMd5 = :remoteMd5,
            isRemotePresent = 1
        WHERE id = :fileId
        """
    )
    suspend fun markFileUploaded(
        fileId: String,
        localMd5: String,
        driveFileId: String,
        remoteSizeBytes: Long,
        remoteMd5: String?
    )

    @Query(
        """
        UPDATE clip_files
        SET localAbsolutePath = NULL,
            localSizeBytes = NULL,
            localMd5 = NULL,
            localLastModifiedMs = NULL,
            isLocalPresent = 0
        WHERE id = :fileId
        """
    )
    suspend fun markFileOffloaded(fileId: String)

    @Query(
        """
        UPDATE clip_files
        SET localAbsolutePath = :localAbsolutePath,
            localSizeBytes = :localSizeBytes,
            localMd5 = :localMd5,
            localLastModifiedMs = :localLastModifiedMs,
            isLocalPresent = 1
        WHERE id = :fileId
        """
    )
    suspend fun markFileRestored(
        fileId: String,
        localAbsolutePath: String,
        localSizeBytes: Long,
        localMd5: String,
        localLastModifiedMs: Long
    )

    @Transaction
    suspend fun replaceCatalog(clips: List<MediaClipEntity>, files: List<ClipFileEntity>) {
        if (clips.isEmpty()) {
            deleteAllClips()
            return
        }
        deleteClipsNotIn(clips.map { it.clipId })
        upsertClips(clips)
        upsertClipFiles(files)
    }

    // --- Transfer sessions (resumable uploads & downloads) ---

    @Query("SELECT * FROM transfer_sessions ORDER BY updatedAtMs DESC")
    fun observeTransferSessions(): Flow<List<TransferSessionEntity>>

    @Query("SELECT * FROM transfer_sessions WHERE clipFileId = :clipFileId LIMIT 1")
    suspend fun getTransferSession(clipFileId: String): TransferSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTransferSession(session: TransferSessionEntity)

    @Query("DELETE FROM transfer_sessions WHERE clipFileId = :clipFileId")
    suspend fun deleteTransferSession(clipFileId: String)

    @Query("DELETE FROM transfer_sessions WHERE status IN ('COMPLETED', 'CANCELED')")
    suspend fun clearFinishedTransferSessions()
}
