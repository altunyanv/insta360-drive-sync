package com.insta360sync.core.model

import kotlinx.serialization.Serializable

/**
 * High-level synchronization status of a logical Insta360 media clip.
 */
@Serializable
enum class SyncState {
    /** Exists only in local Insta360 galleryOriginal storage. */
    LOCAL_ONLY,
    /** Currently uploading one or more bundle files to Google Drive. */
    UPLOADING,
    /** Every file in the clip exists both locally and on Drive with matching size & MD5. */
    SYNCED,
    /** Verified on Google Drive and safely offloaded (deleted) from local phone storage. */
    CLOUD_ONLY,
    /** Currently restoring one or more bundle files from Drive into local galleryOriginal. */
    DOWNLOADING,
    /** Last transfer failed or clip has inconsistent partial state; safe to retry. */
    ERROR
}

@Serializable
enum class MediaType {
    VIDEO_360,
    VIDEO_FREEFRAME,
    VIDEO_FLAT,
    PHOTO_360,
    PHOTO_FLAT,
    OTHER
}

@Serializable
enum class ClipFileRole {
    /** Single-file dual-lens 360 video (Insta360 X6 / X5 / X4) or primary lens 00 (X3 / X2). */
    VIDEO_PRIMARY,
    /** Secondary lens stream (10) on legacy dual-file cameras (X3 / X2 / ONE X). */
    VIDEO_SECONDARY_LENS,
    /** Low-resolution preview proxy (.lrv) used by Insta360 for smooth scrubbing & AI. */
    PREVIEW_LRV,
    /** Primary photo (.insp / .jpg). */
    PHOTO_PRIMARY,
    /** RAW photo sidecar (.dng). */
    PHOTO_RAW,
    /** Unrecognized companion file preserved verbatim. */
    OTHER
}

@Serializable
enum class TransferDirection {
    UPLOAD,
    DOWNLOAD
}

@Serializable
enum class TransferStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELED
}

/**
 * Raw file entry discovered inside the Insta360 galleryOriginal directory tree.
 */
@Serializable
data class LocalFileEntry(
    val absolutePath: String,
    /** Path relative to the Insta360 files root, e.g. "Insta360OneR/galleryOriginal/Camera01/VID_...insv" */
    val relativePath: String,
    val fileName: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long
)

/**
 * Remote file entry discovered inside the app-owned Google Drive sync folder.
 */
@Serializable
data class RemoteFileEntry(
    val driveFileId: String,
    val fileName: String,
    val relativePath: String,
    val sizeBytes: Long,
    val md5Checksum: String?,
    val modifiedTimeMs: Long,
    val clipId: String? = null,
    val trashed: Boolean = false
)

/**
 * Individual physical file belonging to a logical [MediaClip] bundle.
 */
@Serializable
data class ClipFile(
    val id: String,
    val clipId: String,
    val fileName: String,
    val relativePath: String,
    val role: ClipFileRole,
    val localAbsolutePath: String?,
    val localSizeBytes: Long?,
    val localMd5: String?,
    val localLastModifiedMs: Long?,
    val driveFileId: String?,
    val remoteSizeBytes: Long?,
    val remoteMd5: String?,
    val isLocalPresent: Boolean,
    val isRemotePresent: Boolean
) {
    val effectiveSizeBytes: Long
        get() = localSizeBytes ?: remoteSizeBytes ?: 0L

    /**
     * Strict invariant required before any local file can ever be offloaded (deleted).
     */
    val isVerifiedOnDrive: Boolean
        get() = isRemotePresent &&
            !driveFileId.isNullOrBlank() &&
            remoteSizeBytes != null &&
            localSizeBytes != null &&
            remoteSizeBytes == localSizeBytes &&
            !remoteMd5.isNullOrBlank() &&
            !localMd5.isNullOrBlank() &&
            remoteMd5.equals(localMd5, ignoreCase = true)

    /**
     * True when the file exists both locally and on Drive with matching size and no MD5 conflict.
     * Offload always computes any missing local MD5 and verifies fresh against Drive before deleting.
     */
    val isEligibleForOffload: Boolean
        get() = isLocalPresent &&
            isRemotePresent &&
            !driveFileId.isNullOrBlank() &&
            remoteSizeBytes != null &&
            localSizeBytes != null &&
            remoteSizeBytes == localSizeBytes &&
            !remoteMd5.isNullOrBlank() &&
            (localMd5.isNullOrBlank() || remoteMd5.equals(localMd5, ignoreCase = true))
}

/**
 * Logical Insta360 capture grouping all companion files (e.g. X6 .insv + .lrv, or .insp + .dng).
 */
@Serializable
data class MediaClip(
    val clipId: String,
    val displayName: String,
    val captureTimeMs: Long,
    val cameraSubdir: String,
    val mediaType: MediaType,
    val syncState: SyncState,
    val totalSizeBytes: Long,
    val localSizeBytes: Long,
    val remoteSizeBytes: Long,
    val durationMs: Long?,
    val thumbnailPath: String?,
    val files: List<ClipFile>,
    val lastError: String? = null
) {
    val canBackup: Boolean
        get() = syncState == SyncState.LOCAL_ONLY || syncState == SyncState.ERROR

    val canOffload: Boolean
        get() = syncState == SyncState.SYNCED &&
            files.isNotEmpty() &&
            files.all { it.isEligibleForOffload }

    val canRestore: Boolean
        get() = syncState == SyncState.CLOUD_ONLY &&
            files.isNotEmpty() &&
            files.all { it.isRemotePresent && !it.driveFileId.isNullOrBlank() }
}

/**
 * Snapshot of active transfer progress for UI & notification updates.
 */
@Serializable
data class TransferProgress(
    val clipId: String,
    val clipFileId: String,
    val fileName: String,
    val direction: TransferDirection,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    val status: TransferStatus,
    val phaseLabel: String = "",
    val errorMessage: String? = null
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesTransferred.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Live connectivity status of the built-in Wireless Debugging helper daemon (no Shizuku needed).
 */
@Serializable
sealed interface StorageBridgeStatus {
    /** One-time Wireless Debugging pairing has not been completed yet. */
    data object PairingRequired : StorageBridgeStatus

    /** Pairing notification/mDNS listener is active and waiting for the 6-digit pairing code. */
    data class PairingListening(val detectedPort: Int? = null) : StorageBridgeStatus

    /** Paired previously, but the local helper daemon is stopped (e.g. after a phone reboot). */
    data object DaemonStopped : StorageBridgeStatus

    /** Connecting via Wireless Debugging and starting the local helper daemon. */
    data object Connecting : StorageBridgeStatus

    /** Built-in helper daemon is running on 127.0.0.1; Wireless Debugging can safely be turned OFF. */
    data class Connected(
        val detectedGalleryDirs: List<String>,
        val insta360Installed: Boolean,
        val daemonPort: Int
    ) : StorageBridgeStatus

    data class Error(val message: String) : StorageBridgeStatus
}

@Serializable
data class StorageSummary(
    val totalClips: Int = 0,
    val localOnlyCount: Int = 0,
    val syncedCount: Int = 0,
    val cloudOnlyCount: Int = 0,
    val localUsedBytes: Long = 0L,
    val reclaimableBytes: Long = 0L,
    val cloudTotalBytes: Long = 0L
)
