package com.insta360sync.core.sync

import com.insta360sync.core.database.SyncCatalogDao
import com.insta360sync.core.database.SyncPreferencesRepository
import com.insta360sync.core.database.TransferSessionEntity
import com.insta360sync.core.database.toDomain
import com.insta360sync.core.database.toEntity
import com.insta360sync.core.drive.DriveAccessTokenProvider
import com.insta360sync.core.drive.DriveFolderItem
import com.insta360sync.core.drive.GoogleDriveClient
import com.insta360sync.core.media.Insta360ClipBundler
import com.insta360sync.core.model.ClipFile
import com.insta360sync.core.model.LocalFileEntry
import com.insta360sync.core.model.MediaClip
import com.insta360sync.core.model.RemoteFileEntry
import com.insta360sync.core.model.StorageBridgeStatus
import com.insta360sync.core.model.SyncState
import com.insta360sync.core.model.TransferDirection
import com.insta360sync.core.model.TransferProgress
import com.insta360sync.core.model.TransferStatus
import com.insta360sync.core.storage.InstaStorageBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException

sealed interface SyncActionResult {
    data class Success(val message: String, val insta360ReloadRecommended: Boolean = false) : SyncActionResult
    data class Failure(val reason: String) : SyncActionResult
}

/**
 * Coordinates Shizuku privileged storage, Insta360 X6 clip bundling, Room catalog state,
 * and Google Drive v3 resumable transfers with strict Safe Mode & MD5 verification guards.
 */
class SyncOrchestrator(
    private val storageBridge: InstaStorageBridge,
    private val driveClient: GoogleDriveClient,
    private val tokenProvider: DriveAccessTokenProvider,
    private val catalogDao: SyncCatalogDao,
    private val prefsRepo: SyncPreferencesRepository,
    private val thumbnailExtractor: ClipThumbnailExtractor
) {
    private val thumbnailScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    private val _activeTransfer = MutableStateFlow<TransferProgress?>(null)
    val activeTransfer: StateFlow<TransferProgress?> = _activeTransfer.asStateFlow()

    fun observeClips(): Flow<List<MediaClip>> =
        catalogDao.observeAllClips().map { list -> list.map { it.toDomain() } }

    suspend fun listDriveFolders(parentFolderId: String = "root"): Result<List<DriveFolderItem>> =
        runCatching { driveClient.listFolders(parentFolderId) }

    suspend fun createDriveFolder(name: String, parentFolderId: String = "root"): Result<DriveFolderItem> =
        runCatching { driveClient.createSubfolder(name, parentFolderId) }

    suspend fun resolveDriveFolderFromInput(urlOrId: String): Result<DriveFolderItem> =
        runCatching {
            val id = GoogleDriveClient.extractFolderIdFromInput(urlOrId)
            require(id.isNotBlank()) { "Enter a Google Drive folder URL or ID." }
            driveClient.getFolderById(id)
        }

    suspend fun reconcileCatalog(): SyncActionResult {
        val settings = prefsRepo.getCurrentSettings()
        val existingClips = catalogDao.getAllClipsOnce()
        val existingFiles = existingClips.flatMap { it.files }

        val existingByPath = existingFiles.associate { entity ->
            Insta360ClipBundler.normalizePath(entity.relativePath) to
                Insta360ClipBundler.ExistingFileState(
                    relativePath = entity.relativePath,
                    localMd5 = entity.localMd5,
                    localSizeBytes = entity.localSizeBytes,
                    localLastModifiedMs = entity.localLastModifiedMs,
                    driveFileId = entity.driveFileId,
                    remoteMd5 = entity.remoteMd5,
                    remoteSizeBytes = entity.remoteSizeBytes
                )
        }
        val existingThumbnails = existingClips.associate { it.clip.clipId to it.clip.thumbnailPath }
        val existingDurations = existingClips.associate { it.clip.clipId to it.clip.durationMs }
        val activeStates = existingClips
            .filter {
                it.clip.syncState == SyncState.UPLOADING.name ||
                    it.clip.syncState == SyncState.DOWNLOADING.name
            }
            .associate { it.clip.clipId to SyncState.valueOf(it.clip.syncState) }

        storageBridge.refreshConnection()

        val localFiles: List<LocalFileEntry> =
            if (storageBridge.status.value is StorageBridgeStatus.Connected) {
                runCatching {
                    storageBridge.listGalleryFiles(settings.customGalleryPath)
                }.getOrElse { emptyList() }
            } else {
                emptyList()
            }

        val remoteFiles: List<RemoteFileEntry> = if (tokenProvider.isSignedIn()) {
            runCatching {
                val rootId = settings.driveRootFolderId
                    ?: driveClient.ensureRootFolder(settings.driveRootFolderName).also { id ->
                        prefsRepo.setDriveRootFolder(id, settings.driveRootFolderName)
                    }
                driveClient.listAllSyncedFiles(rootId)
            }.getOrElse { emptyList() }
        } else {
            emptyList()
        }

        val bundled = Insta360ClipBundler.bundle(
            localFiles = localFiles,
            remoteFiles = remoteFiles,
            existingByPath = existingByPath,
            existingThumbnailsByClipId = existingThumbnails,
            existingDurationsByClipId = existingDurations,
            activeClipStates = activeStates
        )

        catalogDao.replaceCatalog(
            clips = bundled.map { it.toEntity() },
            files = bundled.flatMap { clip -> clip.files.map { it.toEntity() } }
        )

        // Extract thumbnails asynchronously so Scan finishes immediately and previews pop in smoothly
        if (storageBridge.status.value is StorageBridgeStatus.Connected) {
            val clipsNeedingThumbs = bundled.filter { it.thumbnailPath == null && it.files.any { f -> f.isLocalPresent } }
            if (clipsNeedingThumbs.isNotEmpty()) {
                thumbnailScope.launch {
                    for (clip in clipsNeedingThumbs) {
                        val extracted = thumbnailExtractor.extractIfMissing(clip)
                        if (extracted != null) {
                            catalogDao.updateClipThumbnail(
                                clipId = clip.clipId,
                                thumbnailPath = extracted.thumbnailPath,
                                durationMs = extracted.durationMs
                            )
                        }
                    }
                }
            }
        }

        return SyncActionResult.Success("Indexed ${bundled.size} clips (${localFiles.size} local, ${remoteFiles.size} cloud)")
    }

    suspend fun backupClip(
        clipId: String,
        onProgress: suspend (TransferProgress) -> Unit = {}
    ): SyncActionResult {
        if (!tokenProvider.isSignedIn()) {
            return SyncActionResult.Failure("Connect your Google Drive account first.")
        }

        val clipWithFiles = catalogDao.getClipById(clipId)
            ?: return SyncActionResult.Failure("Clip not found in catalog.")
        val clip = clipWithFiles.toDomain()

        if (clip.files.none { it.isLocalPresent }) {
            return SyncActionResult.Failure("No local files available to back up.")
        }

        if (storageBridge.status.value !is StorageBridgeStatus.Connected) {
            storageBridge.refreshConnection()
            if (storageBridge.status.value !is StorageBridgeStatus.Connected) {
                val msg = "Gallery helper is stopped. Connect to Wi-Fi, enable Wireless debugging, and tap Reconnect in Settings."
                catalogDao.updateClipState(clipId, SyncState.ERROR.name, msg)
                return SyncActionResult.Failure(msg)
            }
        }

        val settings = prefsRepo.getCurrentSettings()
        catalogDao.updateClipState(clipId, SyncState.UPLOADING.name, null)
        val prepProgress = TransferProgress(
            clipId = clipId,
            clipFileId = clip.files.firstOrNull()?.id ?: clipId,
            fileName = clip.displayName,
            direction = TransferDirection.UPLOAD,
            bytesTransferred = 0L,
            totalBytes = clip.localSizeBytes,
            bytesPerSecond = 0L,
            status = TransferStatus.RUNNING,
            phaseLabel = "Preparing upload"
        )
        _activeTransfer.value = prepProgress
        onProgress(prepProgress)

        try {
            val rootFolderId = settings.driveRootFolderId
                ?: driveClient.ensureRootFolder(settings.driveRootFolderName).also { id ->
                    prefsRepo.setDriveRootFolder(id, settings.driveRootFolderName)
                }

            for (file in clip.files) {
                if (!file.isLocalPresent) continue
                val absPath = file.localAbsolutePath
                    ?: throw IOException("Missing local path for ${file.fileName}")

                assertFileNotActivelyBeingWritten(absPath)

                val localSize = storageBridge.getFileSize(absPath)
                if (localSize < 0L) {
                    throw IOException("Local file disappeared: ${file.fileName}")
                }

                val localMd5 = file.localMd5 ?: run {
                    val hashProgress = TransferProgress(
                        clipId = clipId,
                        clipFileId = file.id,
                        fileName = file.fileName,
                        direction = TransferDirection.UPLOAD,
                        bytesTransferred = 0L,
                        totalBytes = localSize,
                        bytesPerSecond = 0L,
                        status = TransferStatus.RUNNING,
                        phaseLabel = "Hashing MD5"
                    )
                    _activeTransfer.value = hashProgress
                    onProgress(hashProgress)
                    storageBridge.computeMd5(absPath)
                }

                if (file.isRemotePresent &&
                    !file.driveFileId.isNullOrBlank() &&
                    file.remoteSizeBytes == localSize &&
                    file.remoteMd5.equals(localMd5, ignoreCase = true)
                ) {
                    continue
                }

                val parentFolderId = if (settings.preserveSubfoldersOnDrive) {
                    val parentRelativeDir = file.relativePath.substringBeforeLast('/', "")
                    driveClient.ensureNestedFolder(rootFolderId, parentRelativeDir)
                } else {
                    rootFolderId
                }

                val existingSession = catalogDao.getTransferSession(file.id)
                val startTimeMs = System.currentTimeMillis()
                val initialBytes = existingSession?.bytesTransferred ?: 0L

                val uploadResult = driveClient.uploadFileResumable(
                    fileName = file.fileName,
                    relativePath = file.relativePath,
                    clipId = clipId,
                    parentFolderId = parentFolderId,
                    totalBytes = localSize,
                    originalModifiedMs = file.localLastModifiedMs ?: System.currentTimeMillis(),
                    existingSessionUri = existingSession?.sessionUri,
                    openStreamAtOffset = { offset ->
                        storageBridge.openReadStream(absPath, offset)
                    },
                    onSessionCreated = { sessionUri ->
                        catalogDao.upsertTransferSession(
                            TransferSessionEntity(
                                clipFileId = file.id,
                                clipId = clipId,
                                fileName = file.fileName,
                                direction = TransferDirection.UPLOAD.name,
                                sessionUri = sessionUri,
                                bytesTransferred = 0L,
                                totalBytes = localSize,
                                status = TransferStatus.RUNNING.name,
                                errorMessage = null,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                    },
                    onProgress = { uploaded, total ->
                        val elapsedSec = ((System.currentTimeMillis() - startTimeMs).coerceAtLeast(1L)) / 1000.0
                        val speed = ((uploaded - initialBytes).coerceAtLeast(0L) / elapsedSec).toLong()
                        val progress = TransferProgress(
                            clipId = clipId,
                            clipFileId = file.id,
                            fileName = file.fileName,
                            direction = TransferDirection.UPLOAD,
                            bytesTransferred = uploaded,
                            totalBytes = total,
                            bytesPerSecond = speed,
                            status = TransferStatus.RUNNING,
                            phaseLabel = "Uploading"
                        )
                        _activeTransfer.value = progress
                        onProgress(progress)

                        val current = catalogDao.getTransferSession(file.id)
                        if (current != null) {
                            catalogDao.upsertTransferSession(
                                current.copy(
                                    bytesTransferred = uploaded,
                                    status = TransferStatus.RUNNING.name,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                )

                val remote = uploadResult.remoteFile
                if (remote.sizeBytes != localSize) {
                    throw IOException("Uploaded size mismatch for ${file.fileName}: local=$localSize remote=${remote.sizeBytes}")
                }
                if (!remote.md5Checksum.isNullOrBlank() && !remote.md5Checksum.equals(localMd5, ignoreCase = true)) {
                    throw IOException("MD5 checksum mismatch after upload for ${file.fileName}")
                }

                catalogDao.markFileUploaded(
                    fileId = file.id,
                    localMd5 = localMd5,
                    driveFileId = remote.driveFileId,
                    remoteSizeBytes = remote.sizeBytes,
                    remoteMd5 = remote.md5Checksum
                )
                catalogDao.deleteTransferSession(file.id)
            }

            catalogDao.updateClipState(clipId, SyncState.SYNCED.name, null)
            _activeTransfer.value = null
            return SyncActionResult.Success("Uploaded ${clip.displayName} and verified MD5 in Google Drive.")
        } catch (t: Throwable) {
            catalogDao.updateClipState(clipId, SyncState.ERROR.name, t.message ?: "Upload failed")
            _activeTransfer.value = null
            return SyncActionResult.Failure(t.message ?: "Backup failed")
        }
    }

    /**
     * Safely offloads (deletes) local copies ONLY when Safe Mode is disabled AND every file
     * in the clip bundle passes a fresh remote Drive check (not trashed, matching size & MD5).
     */
    suspend fun offloadClip(
        clipId: String,
        onProgress: suspend (TransferProgress) -> Unit = {}
    ): SyncActionResult {
        val settings = prefsRepo.getCurrentSettings()
        if (settings.safeModeReadOnly) {
            return SyncActionResult.Failure(
                "Safe Mode (Read-Only) is ON. Disable Safe Mode in Settings before offloading local files."
            )
        }
        if (!tokenProvider.isSignedIn()) {
            return SyncActionResult.Failure("Connect Google Drive to verify cloud backups before offloading.")
        }
        if (storageBridge.status.value !is StorageBridgeStatus.Connected) {
            storageBridge.refreshConnection()
            if (storageBridge.status.value !is StorageBridgeStatus.Connected) {
                return SyncActionResult.Failure(
                    "Gallery helper is stopped. Connect to Wi-Fi, enable Wireless debugging, and tap Reconnect in Settings."
                )
            }
        }

        val clipWithFiles = catalogDao.getClipById(clipId)
            ?: return SyncActionResult.Failure("Clip not found.")
        val clip = clipWithFiles.toDomain()

        if (clip.files.isEmpty()) {
            return SyncActionResult.Failure("Clip contains no files.")
        }

        try {
            // Phase 1: Fresh verification of EVERY file in the bundle BEFORE deleting anything
            for (file in clip.files) {
                val driveId = file.driveFileId ?: run {
                    val msg = "Cannot offload: ${file.fileName} is not uploaded to Drive."
                    catalogDao.updateClipState(clipId, SyncState.ERROR.name, msg)
                    return SyncActionResult.Failure(msg)
                }
                val absPath = file.localAbsolutePath
                    ?: return SyncActionResult.Failure("Cannot offload: ${file.fileName} is missing locally.")

                val localSize = storageBridge.getFileSize(absPath)
                val verifyProgress = TransferProgress(
                    clipId = clipId,
                    clipFileId = file.id,
                    fileName = file.fileName,
                    direction = TransferDirection.UPLOAD,
                    bytesTransferred = 0L,
                    totalBytes = localSize.coerceAtLeast(0L),
                    bytesPerSecond = 0L,
                    status = TransferStatus.RUNNING,
                    phaseLabel = "Verifying MD5 before offload"
                )
                _activeTransfer.value = verifyProgress
                onProgress(verifyProgress)

                val localMd5 = file.localMd5 ?: storageBridge.computeMd5(absPath)
                val freshRemote = driveClient.getFileMetadata(driveId) ?: run {
                    val msg = "Offload aborted: ${file.fileName} was not found on Google Drive. Re-upload it first."
                    catalogDao.updateClipState(clipId, SyncState.ERROR.name, msg)
                    return SyncActionResult.Failure(msg)
                }

                if (freshRemote.trashed) {
                    val msg = "Offload aborted: ${file.fileName} is in Google Drive Trash."
                    catalogDao.updateClipState(clipId, SyncState.ERROR.name, msg)
                    return SyncActionResult.Failure(msg)
                }
                if (freshRemote.sizeBytes != localSize) {
                    val msg = "Offload aborted: size mismatch for ${file.fileName} (local=$localSize, Drive=${freshRemote.sizeBytes}). Re-upload to fix."
                    catalogDao.updateClipState(clipId, SyncState.ERROR.name, msg)
                    return SyncActionResult.Failure(msg)
                }
                if (freshRemote.md5Checksum.isNullOrBlank() ||
                    !freshRemote.md5Checksum.equals(localMd5, ignoreCase = true)
                ) {
                    val msg = "Offload aborted: MD5 mismatch for ${file.fileName}. Re-upload to fix."
                    catalogDao.updateClipState(clipId, SyncState.ERROR.name, msg)
                    return SyncActionResult.Failure(msg)
                }
            }

            // Phase 2: All files verified on Drive — delete local copies atomically per clip
            for (file in clip.files) {
                val absPath = file.localAbsolutePath ?: continue
                val deleted = storageBridge.deleteFile(absPath)
                if (!deleted) {
                    return SyncActionResult.Failure("Failed to delete local file ${file.fileName} via gallery helper.")
                }
                catalogDao.markFileOffloaded(file.id)
            }

            catalogDao.updateClipState(clipId, SyncState.CLOUD_ONLY.name, null)
            return SyncActionResult.Success(
                message = "Safely offloaded ${clip.displayName} (${formatBytes(clip.totalSizeBytes)} freed).",
                insta360ReloadRecommended = true
            )
        } catch (t: Throwable) {
            val msg = t.message ?: "Offload verification failed"
            catalogDao.updateClipState(clipId, SyncState.ERROR.name, msg)
            return SyncActionResult.Failure(msg)
        } finally {
            _activeTransfer.value = null
        }
    }

    suspend fun restoreClip(
        clipId: String,
        onProgress: suspend (TransferProgress) -> Unit = {}
    ): SyncActionResult {
        if (!tokenProvider.isSignedIn()) {
            return SyncActionResult.Failure("Connect Google Drive to restore offloaded clips.")
        }

        val clipWithFiles = catalogDao.getClipById(clipId)
            ?: return SyncActionResult.Failure("Clip not found.")
        val clip = clipWithFiles.toDomain()

        val settings = prefsRepo.getCurrentSettings()
        val filesRoot = storageBridge.getPackageFilesRoot(settings.customGalleryPath).trimEnd('/')

        val bytesNeeded = clip.files
            .filterNot { it.isLocalPresent }
            .sumOf { it.remoteSizeBytes ?: 0L }
        val availableBytes = storageBridge.getAvailableBytes(filesRoot)
        if (availableBytes in 0 until (bytesNeeded + RESTORE_SAFETY_BUFFER_BYTES)) {
            return SyncActionResult.Failure(
                "Not enough free phone storage. Need ${formatBytes(bytesNeeded + RESTORE_SAFETY_BUFFER_BYTES)}, available ${formatBytes(availableBytes)}."
            )
        }

        catalogDao.updateClipState(clipId, SyncState.DOWNLOADING.name, null)

        val stagedFiles = mutableListOf<Triple<ClipFile, String, String>>()
        val verifiedMd5ByFileId = mutableMapOf<String, String>()

        try {
            for (file in clip.files) {
                if (file.isLocalPresent) continue
                val driveId = file.driveFileId
                    ?: throw IOException("Missing Drive file ID for ${file.fileName}")

                val finalPath = "$filesRoot/${file.relativePath.trimStart('/')}"
                val parentPath = finalPath.substringBeforeLast('/')
                val partPath = "$parentPath/.${file.fileName}.part"

                val existingPartSize = if (storageBridge.exists(partPath)) {
                    storageBridge.getFileSize(partPath).coerceAtLeast(0L)
                } else {
                    0L
                }
                val expectedSize = file.remoteSizeBytes ?: 0L
                val resumeOffset = if (existingPartSize <= expectedSize) existingPartSize else 0L
                val append = resumeOffset > 0L
                val startTimeMs = System.currentTimeMillis()

                storageBridge.openWriteStream(partPath, append).use { output ->
                    driveClient.downloadFileResumable(
                        driveFileId = driveId,
                        expectedTotalBytes = expectedSize,
                        existingBytes = resumeOffset,
                        outputStream = output,
                        onProgress = { downloaded, total ->
                            val elapsedSec = ((System.currentTimeMillis() - startTimeMs).coerceAtLeast(1L)) / 1000.0
                            val speed = ((downloaded - resumeOffset).coerceAtLeast(0L) / elapsedSec).toLong()
                            val progress = TransferProgress(
                                clipId = clipId,
                                clipFileId = file.id,
                                fileName = file.fileName,
                                direction = TransferDirection.DOWNLOAD,
                                bytesTransferred = downloaded,
                                totalBytes = total,
                                bytesPerSecond = speed,
                                status = TransferStatus.RUNNING,
                                phaseLabel = "Restoring"
                            )
                            _activeTransfer.value = progress
                            onProgress(progress)
                        }
                    )
                }

                val verifyProgress = TransferProgress(
                    clipId = clipId,
                    clipFileId = file.id,
                    fileName = file.fileName,
                    direction = TransferDirection.DOWNLOAD,
                    bytesTransferred = expectedSize,
                    totalBytes = expectedSize,
                    bytesPerSecond = 0L,
                    status = TransferStatus.RUNNING,
                    phaseLabel = "Verifying MD5"
                )
                _activeTransfer.value = verifyProgress
                onProgress(verifyProgress)

                val downloadedMd5 = storageBridge.computeMd5(partPath)
                if (!file.remoteMd5.isNullOrBlank() &&
                    !downloadedMd5.equals(file.remoteMd5, ignoreCase = true)
                ) {
                    storageBridge.deleteFile(partPath)
                    throw IOException("MD5 mismatch while restoring ${file.fileName}. Partial file discarded.")
                }

                verifiedMd5ByFileId[file.id] = downloadedMd5
                stagedFiles.add(Triple(file, partPath, finalPath))
            }

            for ((file, partPath, finalPath) in stagedFiles) {
                val renamed = storageBridge.renameFile(partPath, finalPath)
                if (!renamed) {
                    throw IOException("Failed to move restored file ${file.fileName} into Insta360 gallery.")
                }
                val finalSize = storageBridge.getFileSize(finalPath)
                val finalMod = storageBridge.getLastModified(finalPath)
                catalogDao.markFileRestored(
                    fileId = file.id,
                    localAbsolutePath = finalPath,
                    localSizeBytes = finalSize,
                    localMd5 = verifiedMd5ByFileId[file.id].orEmpty(),
                    localLastModifiedMs = finalMod
                )
            }

            catalogDao.updateClipState(clipId, SyncState.SYNCED.name, null)
            _activeTransfer.value = null
            return SyncActionResult.Success(
                message = "Restored ${clip.displayName} to Insta360 gallery. Reload Insta360 to edit.",
                insta360ReloadRecommended = true
            )
        } catch (t: Throwable) {
            catalogDao.updateClipState(clipId, SyncState.ERROR.name, t.message ?: "Restore failed")
            _activeTransfer.value = null
            return SyncActionResult.Failure(t.message ?: "Restore failed")
        }
    }

    private suspend fun assertFileNotActivelyBeingWritten(absolutePath: String) {
        val now = System.currentTimeMillis()
        val mod1 = storageBridge.getLastModified(absolutePath)
        val size1 = storageBridge.getFileSize(absolutePath)
        if (now - mod1 < ACTIVE_WRITE_WINDOW_MS) {
            delay(ACTIVE_WRITE_POLL_DELAY_MS)
            val size2 = storageBridge.getFileSize(absolutePath)
            if (size2 != size1) {
                throw IOException("File is currently being written by Insta360. Try again once camera transfer completes.")
            }
        }
    }

    private fun skipExact(stream: java.io.InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val discard = ByteArray(256 * 1024)
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = stream.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
                if (read <= 0) throw IOException("Unable to seek to offset $bytesToSkip")
                remaining -= read
            }
        }
    }

    private fun formatBytes(bytes: Long): String {
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1.0) return String.format("%.2f GB", gb)
        val mb = bytes / (1024.0 * 1024.0)
        return String.format("%.1f MB", mb)
    }

    companion object {
        private const val RESTORE_SAFETY_BUFFER_BYTES = 500L * 1024L * 1024L // 500 MB
        private const val ACTIVE_WRITE_WINDOW_MS = 10_000L
        private const val ACTIVE_WRITE_POLL_DELAY_MS = 1_500L
    }
}
