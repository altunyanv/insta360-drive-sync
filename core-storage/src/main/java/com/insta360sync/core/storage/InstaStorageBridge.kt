package com.insta360sync.core.storage

import android.os.ParcelFileDescriptor
import com.insta360sync.core.model.LocalFileEntry
import com.insta360sync.core.model.StorageBridgeStatus
import kotlinx.coroutines.flow.StateFlow
import java.io.InputStream
import java.io.OutputStream

/**
 * Abstraction over privileged access to Insta360's Android/data gallery folder.
 * Primary implementation uses Shizuku AIDL UserService (no root required on Android 11–16+).
 */
interface InstaStorageBridge {
    val status: StateFlow<StorageBridgeStatus>

    /** Refreshes Shizuku/permission state and attempts to bind the file UserService. */
    suspend fun refreshConnection()

    /** Triggers the Shizuku runtime permission dialog if Shizuku is running. */
    fun requestPermission()

    /** Returns the base Insta360 files root directory on external storage. */
    fun getPackageFilesRoot(customOverrideDir: String? = null): String

    /** Discovers all galleryOriginal directories under Insta360's files root. */
    suspend fun discoverGalleryDirs(customOverrideDir: String? = null): List<String>

    /** Recursively lists all media files inside discovered galleryOriginal directories. */
    suspend fun listGalleryFiles(customOverrideDir: String? = null): List<LocalFileEntry>

    /** Opens a streaming InputStream over ParcelFileDescriptor (zero extra disk copies). */
    suspend fun openReadStream(absolutePath: String): InputStream

    /** Opens a read-only ParcelFileDescriptor (used for MediaMetadataRetriever thumbnail extraction). */
    suspend fun openReadPfd(absolutePath: String): ParcelFileDescriptor

    /** Opens a streaming OutputStream over ParcelFileDescriptor (supports resuming .part files). */
    suspend fun openWriteStream(absolutePath: String, append: Boolean): OutputStream

    /** Atomically commits a .part file to its final destination filename. */
    suspend fun renameFile(fromPath: String, toPath: String): Boolean

    /** Deletes a local file (used only after verified Drive MD5 check or staging cleanup). */
    suspend fun deleteFile(absolutePath: String): Boolean

    suspend fun exists(absolutePath: String): Boolean

    suspend fun getFileSize(absolutePath: String): Long

    suspend fun getLastModified(absolutePath: String): Long

    suspend fun getAvailableBytes(path: String): Long

    suspend fun computeMd5(absolutePath: String): String

    /**
     * Explicit user-triggered helper to restart Insta360 so it rescans restored/offloaded clips.
     * Never called automatically without user action.
     */
    suspend fun forceStopInsta360(): Boolean

    fun dispose()
}
