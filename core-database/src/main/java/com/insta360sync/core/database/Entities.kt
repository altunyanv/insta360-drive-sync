package com.insta360sync.core.database

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import com.insta360sync.core.model.ClipFile
import com.insta360sync.core.model.ClipFileRole
import com.insta360sync.core.model.MediaClip
import com.insta360sync.core.model.MediaType
import com.insta360sync.core.model.SyncState
import com.insta360sync.core.model.TransferDirection
import com.insta360sync.core.model.TransferStatus

@Entity(tableName = "media_clips")
data class MediaClipEntity(
    @PrimaryKey val clipId: String,
    val displayName: String,
    val captureTimeMs: Long,
    val cameraSubdir: String,
    val mediaType: String,
    val syncState: String,
    val totalSizeBytes: Long,
    val localSizeBytes: Long,
    val remoteSizeBytes: Long,
    val durationMs: Long?,
    val thumbnailPath: String?,
    val lastError: String?
)

@Entity(
    tableName = "clip_files",
    foreignKeys = [
        ForeignKey(
            entity = MediaClipEntity::class,
            parentColumns = ["clipId"],
            childColumns = ["clipId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("clipId"),
        Index(value = ["relativePath"], unique = true)
    ]
)
data class ClipFileEntity(
    @PrimaryKey val id: String,
    val clipId: String,
    val fileName: String,
    val relativePath: String,
    val role: String,
    val localAbsolutePath: String?,
    val localSizeBytes: Long?,
    val localMd5: String?,
    val localLastModifiedMs: Long?,
    val driveFileId: String?,
    val remoteSizeBytes: Long?,
    val remoteMd5: String?,
    val isLocalPresent: Boolean,
    val isRemotePresent: Boolean
)

@Entity(tableName = "transfer_sessions")
data class TransferSessionEntity(
    @PrimaryKey val clipFileId: String,
    val clipId: String,
    val fileName: String,
    val direction: String,
    val sessionUri: String?,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val status: String,
    val errorMessage: String?,
    val updatedAtMs: Long
)

data class MediaClipWithFiles(
    @Embedded val clip: MediaClipEntity,
    @Relation(
        parentColumn = "clipId",
        entityColumn = "clipId"
    )
    val files: List<ClipFileEntity>
)

fun MediaClipWithFiles.toDomain(): MediaClip = MediaClip(
    clipId = clip.clipId,
    displayName = clip.displayName,
    captureTimeMs = clip.captureTimeMs,
    cameraSubdir = clip.cameraSubdir,
    mediaType = runCatching { MediaType.valueOf(clip.mediaType) }.getOrDefault(MediaType.OTHER),
    syncState = runCatching { SyncState.valueOf(clip.syncState) }.getOrDefault(SyncState.LOCAL_ONLY),
    totalSizeBytes = clip.totalSizeBytes,
    localSizeBytes = clip.localSizeBytes,
    remoteSizeBytes = clip.remoteSizeBytes,
    durationMs = clip.durationMs,
    thumbnailPath = clip.thumbnailPath,
    lastError = clip.lastError,
    files = files.map { it.toDomain() }
        .sortedWith(compareBy<ClipFile> { it.role.ordinal }.thenBy { it.fileName })
)

fun ClipFileEntity.toDomain(): ClipFile = ClipFile(
    id = id,
    clipId = clipId,
    fileName = fileName,
    relativePath = relativePath,
    role = runCatching { ClipFileRole.valueOf(role) }.getOrDefault(ClipFileRole.OTHER),
    localAbsolutePath = localAbsolutePath,
    localSizeBytes = localSizeBytes,
    localMd5 = localMd5,
    localLastModifiedMs = localLastModifiedMs,
    driveFileId = driveFileId,
    remoteSizeBytes = remoteSizeBytes,
    remoteMd5 = remoteMd5,
    isLocalPresent = isLocalPresent,
    isRemotePresent = isRemotePresent
)

fun MediaClip.toEntity(): MediaClipEntity = MediaClipEntity(
    clipId = clipId,
    displayName = displayName,
    captureTimeMs = captureTimeMs,
    cameraSubdir = cameraSubdir,
    mediaType = mediaType.name,
    syncState = syncState.name,
    totalSizeBytes = totalSizeBytes,
    localSizeBytes = localSizeBytes,
    remoteSizeBytes = remoteSizeBytes,
    durationMs = durationMs,
    thumbnailPath = thumbnailPath,
    lastError = lastError
)

fun ClipFile.toEntity(): ClipFileEntity = ClipFileEntity(
    id = id,
    clipId = clipId,
    fileName = fileName,
    relativePath = relativePath,
    role = role.name,
    localAbsolutePath = localAbsolutePath,
    localSizeBytes = localSizeBytes,
    localMd5 = localMd5,
    localLastModifiedMs = localLastModifiedMs,
    driveFileId = driveFileId,
    remoteSizeBytes = remoteSizeBytes,
    remoteMd5 = remoteMd5,
    isLocalPresent = isLocalPresent,
    isRemotePresent = isRemotePresent
)

fun TransferSessionEntity.directionEnum(): TransferDirection =
    runCatching { TransferDirection.valueOf(direction) }.getOrDefault(TransferDirection.UPLOAD)

fun TransferSessionEntity.statusEnum(): TransferStatus =
    runCatching { TransferStatus.valueOf(status) }.getOrDefault(TransferStatus.QUEUED)
