package com.insta360sync.core.storage

import com.insta360sync.core.model.LocalFileEntry
import com.insta360sync.core.model.StorageBridgeStatus
import kotlinx.coroutines.flow.StateFlow
import java.io.InputStream
import java.io.OutputStream

data class AuthenticatedMediaUrl(
    val url: String,
    val headers: Map<String, String>
)

/**
 * Abstraction over privileged access to Insta360's Android/data gallery folder.
 * Implemented by [com.insta360sync.core.storage.adb.BuiltInAdbStorageBridge] using
 * built-in Wireless Debugging + a local 127.0.0.1 helper daemon (zero Shizuku app required).
 */
interface InstaStorageBridge {
    val status: StateFlow<StorageBridgeStatus>

    /** Checks if the local helper daemon is running; if paired & Wireless Debugging is on, auto-starts it. */
    suspend fun refreshConnection()

    /** Starts mDNS auto-discovery for Android's Wireless Debugging pairing dialog port. */
    fun startPairingDiscovery(onPortDiscovered: (Int) -> Unit = {})

    /** Stops mDNS pairing discovery. */
    fun stopPairingDiscovery()

    /**
     * Completes one-time Wireless Debugging pairing with the 6-digit code (using auto-discovered
     * mDNS port or optional [manualPort]), then connects and launches the local helper daemon.
     */
    suspend fun pairAndConnect(pairingCode: String, manualPort: Int? = null): Result<Unit>

    /**
     * Reconnects after a phone reboot (no re-pairing needed): auto-discovers Wireless Debugging
     * connect port (or uses [manualConnectPort]), launches the local helper daemon, and disconnects ADB.
     */
    suspend fun reconnectAndStartDaemon(manualConnectPort: Int? = null): Result<Unit>

    /** Clears saved pairing state (for troubleshooting / re-pairing from scratch). */
    fun resetPairing()

    /** Returns the base Insta360 files root directory on external storage. */
    fun getPackageFilesRoot(customOverrideDir: String? = null): String

    /** Discovers all galleryOriginal directories under Insta360's files root. */
    suspend fun discoverGalleryDirs(customOverrideDir: String? = null): List<String>

    /** Recursively lists all media files inside discovered galleryOriginal directories. */
    suspend fun listGalleryFiles(customOverrideDir: String? = null): List<LocalFileEntry>

    /** Opens a streaming InputStream over 127.0.0.1 loopback (supports exact byte [offset] seek). */
    suspend fun openReadStream(absolutePath: String, offset: Long = 0L): InputStream

    /**
     * Returns an authenticated HTTP Range-capable 127.0.0.1 URL for fast MediaMetadataRetriever
     * thumbnail extraction without copying multi-GB .insv files.
     */
    suspend fun getAuthenticatedReadUrl(absolutePath: String): AuthenticatedMediaUrl

    /** Opens a streaming OutputStream over 127.0.0.1 loopback (supports resuming .part files). */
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

    /** Explicit user-triggered helper to restart Insta360 so it rescans restored/offloaded clips. */
    suspend fun forceStopInsta360(): Boolean

    fun dispose()
}
