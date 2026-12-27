package com.insta360sync.core.storage.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.insta360sync.core.model.LocalFileEntry
import com.insta360sync.core.model.StorageBridgeStatus
import com.insta360sync.core.storage.IInstaFileService
import com.insta360sync.core.storage.InstaStorageBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class ShizukuStorageBridge(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : InstaStorageBridge {

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val bindMutex = Mutex()

    private val _status = MutableStateFlow<StorageBridgeStatus>(StorageBridgeStatus.ShizukuNotRunning)
    override val status: StateFlow<StorageBridgeStatus> = _status.asStateFlow()

    @Volatile
    private var fileService: IInstaFileService? = null

    @Volatile
    private var pendingBind: CompletableDeferred<IInstaFileService>? = null

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, InstaFileUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("insta_file_service")
            .debuggable(false)
            .version(1)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bound = if (service != null && service.pingBinder()) {
                IInstaFileService.Stub.asInterface(service)
            } else {
                null
            }
            fileService = bound
            if (bound != null) {
                pendingBind?.complete(bound)
                scope.launch { updateConnectedStatus(bound) }
            } else {
                pendingBind?.completeExceptionally(IOException("Shizuku service binder is dead"))
                _status.value = StorageBridgeStatus.Error("Shizuku service binder disconnected")
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            fileService = null
            _status.value = StorageBridgeStatus.ShizukuNotRunning
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        scope.launch { refreshConnection() }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        fileService = null
        pendingBind?.cancel()
        pendingBind = null
        _status.value = StorageBridgeStatus.ShizukuNotRunning
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    scope.launch { refreshConnection() }
                } else {
                    _status.value = StorageBridgeStatus.PermissionRequired
                }
            }
        }

    init {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
    }

    override suspend fun refreshConnection() = withContext(ioDispatcher) {
        if (!isShizukuAppInstalled()) {
            _status.value = StorageBridgeStatus.ShizukuNotInstalled
            return@withContext
        }
        if (!Shizuku.pingBinder()) {
            fileService = null
            _status.value = StorageBridgeStatus.ShizukuNotRunning
            return@withContext
        }
        if (Shizuku.isPreV11()) {
            _status.value = StorageBridgeStatus.Error("Shizuku v11+ is required")
            return@withContext
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            _status.value = StorageBridgeStatus.PermissionRequired
            return@withContext
        }

        try {
            val svc = ensureServiceBound()
            updateConnectedStatus(svc)
        } catch (t: Throwable) {
            _status.value = StorageBridgeStatus.Error(t.message ?: "Failed to bind Shizuku service")
        }
    }

    override fun requestPermission() {
        if (Shizuku.pingBinder() && !Shizuku.isPreV11()) {
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            } else {
                scope.launch { refreshConnection() }
            }
        } else {
            scope.launch { refreshConnection() }
        }
    }

    override fun getPackageFilesRoot(customOverrideDir: String?): String {
        return customOverrideDir?.takeIf { it.isNotBlank() }
            ?: DEFAULT_INSTA360_FILES_ROOT
    }

    override suspend fun discoverGalleryDirs(customOverrideDir: String?): List<String> =
        withService { svc ->
            val root = getPackageFilesRoot(customOverrideDir)
            if (!customOverrideDir.isNullOrBlank() && customOverrideDir.contains("galleryOriginal", ignoreCase = true)) {
                listOf(customOverrideDir)
            } else {
                svc.discoverGalleryDirs(root)
            }
        }

    override suspend fun listGalleryFiles(customOverrideDir: String?): List<LocalFileEntry> =
        withService { svc ->
            val root = getPackageFilesRoot(customOverrideDir)
            val dirs = if (!customOverrideDir.isNullOrBlank() &&
                customOverrideDir.contains("galleryOriginal", ignoreCase = true)
            ) {
                listOf(customOverrideDir)
            } else {
                svc.discoverGalleryDirs(root)
            }

            dirs.flatMap { dir ->
                svc.listFilesRecursive(dir, root).map { parcel ->
                    LocalFileEntry(
                        absolutePath = parcel.absolutePath,
                        relativePath = parcel.relativePath,
                        fileName = parcel.fileName,
                        sizeBytes = parcel.sizeBytes,
                        lastModifiedMs = parcel.lastModifiedMs
                    )
                }
            }
        }

    override suspend fun openReadStream(absolutePath: String): InputStream {
        val pfd = openReadPfd(absolutePath)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd)
    }

    override suspend fun openReadPfd(absolutePath: String): ParcelFileDescriptor =
        withService { svc ->
            svc.openForRead(absolutePath)
                ?: throw IOException("Failed to open read descriptor for $absolutePath")
        }

    override suspend fun openWriteStream(absolutePath: String, append: Boolean): OutputStream =
        withService { svc ->
            val pfd = svc.openForWrite(absolutePath, append)
                ?: throw IOException("Failed to open write descriptor for $absolutePath")
            ParcelFileDescriptor.AutoCloseOutputStream(pfd)
        }

    override suspend fun renameFile(fromPath: String, toPath: String): Boolean =
        withService { it.renameFile(fromPath, toPath) }

    override suspend fun deleteFile(absolutePath: String): Boolean =
        withService { it.deleteFile(absolutePath) }

    override suspend fun exists(absolutePath: String): Boolean =
        withService { it.exists(absolutePath) }

    override suspend fun getFileSize(absolutePath: String): Long =
        withService { it.getFileSize(absolutePath) }

    override suspend fun getLastModified(absolutePath: String): Long =
        withService { it.getLastModified(absolutePath) }

    override suspend fun getAvailableBytes(path: String): Long =
        withService { it.getAvailableBytes(path) }

    override suspend fun computeMd5(absolutePath: String): String =
        withService { it.computeMd5(absolutePath) }

    override suspend fun forceStopInsta360(): Boolean =
        withService { it.forceStopInsta360() }

    override fun dispose() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        runCatching {
            if (fileService != null) {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
            }
        }
        fileService = null
        scope.cancel()
    }

    private suspend fun <T> withService(block: (IInstaFileService) -> T): T =
        withContext(ioDispatcher) {
            val svc = ensureServiceBound()
            try {
                block(svc)
            } catch (t: Throwable) {
                if (!Shizuku.pingBinder()) {
                    fileService = null
                    _status.value = StorageBridgeStatus.ShizukuNotRunning
                }
                throw t
            }
        }

    private suspend fun ensureServiceBound(): IInstaFileService {
        fileService?.let { existing ->
            if (existing.asBinder().pingBinder()) return existing
            fileService = null
        }

        return bindMutex.withLock {
            fileService?.let { existing ->
                if (existing.asBinder().pingBinder()) return@withLock existing
                fileService = null
            }

            if (!Shizuku.pingBinder()) {
                _status.value = StorageBridgeStatus.ShizukuNotRunning
                throw IOException("Shizuku service is not running. Start Shizuku via Wireless Debugging.")
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                _status.value = StorageBridgeStatus.PermissionRequired
                throw SecurityException("Shizuku permission has not been granted.")
            }

            _status.value = StorageBridgeStatus.Connecting
            val deferred = CompletableDeferred<IInstaFileService>()
            pendingBind = deferred
            Shizuku.bindUserService(userServiceArgs, serviceConnection)

            withTimeout(SERVICE_BIND_TIMEOUT_MS) {
                deferred.await()
            }
        }
    }

    private fun updateConnectedStatus(service: IInstaFileService) {
        val dirs = runCatching {
            service.discoverGalleryDirs(DEFAULT_INSTA360_FILES_ROOT)
        }.getOrDefault(emptyList())
        _status.value = StorageBridgeStatus.Connected(
            detectedGalleryDirs = dirs,
            insta360Installed = isPackageInstalled(InstaFileUserService.INSTA360_PACKAGE_NAME)
        )
    }

    private fun isShizukuAppInstalled(): Boolean {
        return SHIZUKU_PACKAGES.any { isPackageInstalled(it) } || Shizuku.pingBinder()
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    companion object {
        const val SHIZUKU_PERMISSION_REQUEST_CODE = 3601
        const val DEFAULT_INSTA360_FILES_ROOT =
            "/storage/emulated/0/Android/data/com.arashivision.insta360akiko/files"
        private const val SERVICE_BIND_TIMEOUT_MS = 10_000L
        private val SHIZUKU_PACKAGES = listOf(
            "moe.shizuku.privileged.api",
            "moe.shizuku.privileged.api.plus"
        )
    }
}
