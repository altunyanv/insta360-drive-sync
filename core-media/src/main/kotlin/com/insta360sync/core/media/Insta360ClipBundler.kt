package com.insta360sync.core.media

import com.insta360sync.core.model.ClipFile
import com.insta360sync.core.model.ClipFileRole
import com.insta360sync.core.model.LocalFileEntry
import com.insta360sync.core.model.MediaClip
import com.insta360sync.core.model.MediaType
import com.insta360sync.core.model.RemoteFileEntry
import com.insta360sync.core.model.SyncState
import java.security.MessageDigest

/**
 * Reconciles raw local files (from Shizuku) and remote files (from Google Drive)
 * into atomic logical [MediaClip] bundles with accurate [SyncState].
 */
object Insta360ClipBundler {

    data class ExistingFileState(
        val relativePath: String,
        val localMd5: String?,
        val localSizeBytes: Long?,
        val localLastModifiedMs: Long?,
        val driveFileId: String?,
        val remoteMd5: String?,
        val remoteSizeBytes: Long?
    )

    fun bundle(
        localFiles: List<LocalFileEntry>,
        remoteFiles: List<RemoteFileEntry>,
        existingByPath: Map<String, ExistingFileState> = emptyMap(),
        existingThumbnailsByClipId: Map<String, String?> = emptyMap(),
        existingDurationsByClipId: Map<String, Long?> = emptyMap(),
        activeClipStates: Map<String, SyncState> = emptyMap()
    ): List<MediaClip> {
        val localByPath = localFiles.associateBy { normalizePath(it.relativePath) }
        val remoteByPath = remoteFiles
            .filterNot { it.trashed }
            .associateBy { normalizePath(it.relativePath) }

        val allPaths = (localByPath.keys + remoteByPath.keys).toSortedSet()

        data class WorkingFile(
            val parsed: ParsedInstaFile,
            val clipFile: ClipFile,
            val fallbackTimeMs: Long
        )

        val grouped = linkedMapOf<String, MutableList<WorkingFile>>()

        for (relPath in allPaths) {
            val local = localByPath[relPath]
            val remote = remoteByPath[relPath]
            val prev = existingByPath[relPath]

            val fileName = local?.fileName ?: remote?.fileName ?: relPath.substringAfterLast('/')
            val parsed = Insta360FilenameParser.parse(fileName, relPath)
            val clipId = stableClipId(parsed.groupKey)

            // Reuse cached local MD5 only if local file size & modified timestamp haven't changed.
            val cachedLocalMd5 = if (
                local != null &&
                prev != null &&
                prev.localSizeBytes == local.sizeBytes &&
                prev.localLastModifiedMs == local.lastModifiedMs
            ) {
                prev.localMd5
            } else {
                null
            }

            val clipFile = ClipFile(
                id = stableFileId(relPath),
                clipId = clipId,
                fileName = fileName,
                relativePath = relPath,
                role = parsed.role,
                localAbsolutePath = local?.absolutePath,
                localSizeBytes = local?.sizeBytes,
                localMd5 = cachedLocalMd5,
                localLastModifiedMs = local?.lastModifiedMs,
                driveFileId = remote?.driveFileId,
                remoteSizeBytes = remote?.sizeBytes,
                remoteMd5 = remote?.md5Checksum,
                isLocalPresent = local != null,
                isRemotePresent = remote != null
            )

            val fallbackTime = local?.lastModifiedMs ?: remote?.modifiedTimeMs ?: 0L
            grouped.getOrPut(clipId) { mutableListOf() }.add(
                WorkingFile(
                    parsed = parsed,
                    clipFile = clipFile,
                    fallbackTimeMs = fallbackTime
                )
            )
        }

        return grouped.map { (clipId, items) ->
            val files = items.map { it.clipFile }
                .sortedWith(compareBy<ClipFile> { it.role.ordinal }.thenBy { it.fileName })
            val primaryParsed = items.firstOrNull { !it.parsed.isPreviewProxy }?.parsed ?: items.first().parsed
            val mediaType = resolveMediaType(items.map { it.parsed.suggestedMediaType })
            val captureTime = items.mapNotNull { it.parsed.captureTimeMs }.minOrNull()
                ?: items.maxOf { it.fallbackTimeMs }
            val cameraSubdir = Insta360FilenameParser.extractParentDir(files.first().relativePath)

            val localBytes = files.sumOf { if (it.isLocalPresent) (it.localSizeBytes ?: 0L) else 0L }
            val remoteBytes = files.sumOf { if (it.isRemotePresent) (it.remoteSizeBytes ?: 0L) else 0L }
            val totalBytes = files.sumOf { it.effectiveSizeBytes }

            val computedState = computeSyncState(files, activeClipStates[clipId])

            MediaClip(
                clipId = clipId,
                displayName = primaryParsed.displayName,
                captureTimeMs = captureTime,
                cameraSubdir = cameraSubdir,
                mediaType = mediaType,
                syncState = computedState,
                totalSizeBytes = totalBytes,
                localSizeBytes = localBytes,
                remoteSizeBytes = remoteBytes,
                durationMs = existingDurationsByClipId[clipId],
                thumbnailPath = existingThumbnailsByClipId[clipId],
                files = files
            )
        }.sortedByDescending { it.captureTimeMs }
    }

    fun computeSyncState(files: List<ClipFile>, activeOverride: SyncState? = null): SyncState {
        if (activeOverride == SyncState.UPLOADING || activeOverride == SyncState.DOWNLOADING) {
            return activeOverride
        }
        if (files.isEmpty()) return SyncState.LOCAL_ONLY

        val allLocal = files.all { it.isLocalPresent }
        val allRemote = files.all { it.isRemotePresent }
        val anyLocal = files.any { it.isLocalPresent }
        val anyRemote = files.any { it.isRemotePresent }

        return when {
            allLocal && allRemote && files.all { it.sizeMatches() && it.md5Compatible() } -> SyncState.SYNCED
            !anyLocal && allRemote -> SyncState.CLOUD_ONLY
            allLocal && !anyRemote -> SyncState.LOCAL_ONLY
            allLocal && anyRemote -> SyncState.LOCAL_ONLY // Partially backed up; still needs backup completion
            else -> SyncState.ERROR // Mixed/partial restore or incomplete offload
        }
    }

    private fun ClipFile.sizeMatches(): Boolean =
        localSizeBytes != null && remoteSizeBytes != null && localSizeBytes == remoteSizeBytes

    private fun ClipFile.md5Compatible(): Boolean {
        if (localMd5.isNullOrBlank() || remoteMd5.isNullOrBlank()) return true
        return localMd5.equals(remoteMd5, ignoreCase = true)
    }

    private fun resolveMediaType(types: List<MediaType>): MediaType {
        return when {
            MediaType.VIDEO_FREEFRAME in types -> MediaType.VIDEO_FREEFRAME
            MediaType.VIDEO_360 in types -> MediaType.VIDEO_360
            MediaType.VIDEO_FLAT in types -> MediaType.VIDEO_FLAT
            MediaType.PHOTO_360 in types -> MediaType.PHOTO_360
            MediaType.PHOTO_FLAT in types -> MediaType.PHOTO_FLAT
            else -> MediaType.OTHER
        }
    }

    fun normalizePath(path: String): String =
        path.replace('\\', '/').trimStart('/')

    fun stableClipId(groupKey: String): String = sha1Short("clip:$groupKey")

    fun stableFileId(relativePath: String): String = sha1Short("file:${normalizePath(relativePath)}")

    private fun sha1Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }
}
