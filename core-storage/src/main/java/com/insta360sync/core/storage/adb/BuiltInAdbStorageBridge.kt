package com.insta360sync.core.storage.adb

import android.content.Context
import android.content.pm.PackageManager
import com.insta360sync.core.model.LocalFileEntry
import com.insta360sync.core.model.StorageBridgeStatus
import com.insta360sync.core.storage.AuthenticatedMediaUrl
import com.insta360sync.core.storage.InstaStorageBridge
import com.insta360sync.core.storage.daemon.InstaFileDaemon
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

@Serializable
private data class OkResponse(val ok: Boolean = false)

@Serializable
private data class StatResponse(
    val exists: Boolean = false,
    val sizeBytes: Long = -1L,
    val lastModifiedMs: Long = 0L
)

@Serializable
private data class AvailResponse(val availableBytes: Long = -1L)

@Serializable
private data class Md5Response(val md5: String = "")

/**
 * Self-contained storage bridge that embeds Wireless Debugging pairing + auto-connect
 * and runs our own token-authenticated [InstaFileDaemon] on 127.0.0.1 — no external Shizuku app required.
 */
class BuiltInAdbStorageBridge(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : InstaStorageBridge {

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val connectMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private val fastHttp = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val streamHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // multi-GB streaming reads & MD5 hashing
        .writeTimeout(0, TimeUnit.SECONDS)
        .build()

    private val adbManager: InstaAdbConnectionManager by lazy {
        InstaAdbConnectionManager(context)
    }

    private val _status = MutableStateFlow<StorageBridgeStatus>(
        if (isPaired()) StorageBridgeStatus.DaemonStopped else StorageBridgeStatus.PairingRequired
    )
    override val status: StateFlow<StorageBridgeStatus> = _status.asStateFlow()

    @Volatile
    private var pairingMdns: AdbMdns? = null

    @Volatile
    private var discoveredPairingHost: String = "127.0.0.1"

    @Volatile
    private var discoveredPairingPort: Int? = null

    private fun isPaired(): Boolean = prefs.getBoolean(KEY_PAIRED, false)

    private fun getDaemonPort(): Int = prefs.getInt(KEY_DAEMON_PORT, InstaFileDaemon.DEFAULT_PORT)

    private fun getOrCreateAuthToken(): String {
        val existing = prefs.getString(KEY_DAEMON_TOKEN, null)
        if (!existing.isNullOrBlank()) return existing
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val created = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_DAEMON_TOKEN, created).apply()
        return created
    }

    override suspend fun refreshConnection() = withContext(ioDispatcher) {
        connectMutex.withLock {
            if (pingDaemon()) {
                publishConnectedStatus()
                return@withLock
            }

            if (!isPaired()) {
                if (_status.value !is StorageBridgeStatus.PairingListening) {
                    _status.value = StorageBridgeStatus.PairingRequired
                }
                return@withLock
            }

            // Already paired: try a quick silent auto-connect in case Wireless Debugging is currently on
            val autoStarted = runCatching {
                connectAdbAndLaunchDaemon(manualPort = null, timeoutMs = 3_000L)
            }.isSuccess

            if (autoStarted && pingDaemon()) {
                publishConnectedStatus()
            } else {
                _status.value = StorageBridgeStatus.DaemonStopped
            }
        }
    }

    override fun startPairingDiscovery(onPortDiscovered: (Int) -> Unit) {
        stopPairingDiscovery()
        discoveredPairingPort = null
        _status.value = StorageBridgeStatus.PairingListening(detectedPort = null)

        val mdns = AdbMdns(context, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { hostAddress, port ->
            if (port > 0) {
                discoveredPairingHost = hostAddress?.hostAddress ?: "127.0.0.1"
                discoveredPairingPort = port
                _status.value = StorageBridgeStatus.PairingListening(detectedPort = port)
                onPortDiscovered(port)
            }
        }
        pairingMdns = mdns
        mdns.start()
    }

    override fun stopPairingDiscovery() {
        runCatching { pairingMdns?.stop() }
        pairingMdns = null
    }

    override suspend fun pairAndConnect(
        pairingCode: String,
        manualPort: Int?
    ): Result<Unit> = withContext(ioDispatcher) {
        connectMutex.withLock {
            runCatching {
                val cleanCode = pairingCode.filter { it.isDigit() }
                require(cleanCode.length == 6) { "Enter the 6-digit Wireless Debugging pairing code." }

                val port = manualPort ?: discoveredPairingPort
                    ?: throw IOException(
                        "Pairing port not detected yet. Keep the 'Pair device with pairing code' dialog open, or enter the port manually."
                    )
                val host = if (manualPort != null) "127.0.0.1" else discoveredPairingHost

                _status.value = StorageBridgeStatus.Connecting
                val pairedOk = adbManager.pair(host, port, cleanCode)
                if (!pairedOk) {
                    throw IOException("Wireless Debugging pairing failed. Double-check the 6-digit code and try again.")
                }

                prefs.edit().putBoolean(KEY_PAIRED, true).apply()
                stopPairingDiscovery()

                // Give adbd a moment to switch back to TLS connect advertisement
                delay(500L)
                connectAdbAndLaunchDaemon(manualPort = null, timeoutMs = 10_000L)
                publishConnectedStatus()
            }.onFailure { err ->
                _status.value = StorageBridgeStatus.Error(err.message ?: "Pairing failed")
            }
        }
    }

    override suspend fun reconnectAndStartDaemon(manualConnectPort: Int?): Result<Unit> =
        withContext(ioDispatcher) {
            connectMutex.withLock {
                runCatching {
                    if (pingDaemon()) {
                        publishConnectedStatus()
                        return@runCatching
                    }
                    _status.value = StorageBridgeStatus.Connecting
                    connectAdbAndLaunchDaemon(manualPort = manualConnectPort, timeoutMs = 10_000L)
                    publishConnectedStatus()
                }.onFailure { err ->
                    _status.value = if (isPaired()) {
                        StorageBridgeStatus.DaemonStopped
                    } else {
                        StorageBridgeStatus.PairingRequired
                    }
                    throw err
                }
            }
        }

    override fun resetPairing() {
        stopPairingDiscovery()
        prefs.edit().putBoolean(KEY_PAIRED, false).apply()
        _status.value = StorageBridgeStatus.PairingRequired
    }

    override fun getPackageFilesRoot(customOverrideDir: String?): String {
        return customOverrideDir?.takeIf { it.isNotBlank() }
            ?: DEFAULT_INSTA360_FILES_ROOT
    }

    override suspend fun discoverGalleryDirs(customOverrideDir: String?): List<String> =
        withContext(ioDispatcher) {
            val root = getPackageFilesRoot(customOverrideDir)
            if (!customOverrideDir.isNullOrBlank() &&
                customOverrideDir.contains("galleryOriginal", ignoreCase = true)
            ) {
                return@withContext listOf(customOverrideDir)
            }
            val url = daemonUrl("/discover")
                .addQueryParameter("root", root)
                .build()
            val body = executeStringRequest(Request.Builder().url(url).get())
            json.decodeFromString<List<String>>(body)
        }

    override suspend fun listGalleryFiles(customOverrideDir: String?): List<LocalFileEntry> =
        withContext(ioDispatcher) {
            val root = getPackageFilesRoot(customOverrideDir)
            val dirs = discoverGalleryDirs(customOverrideDir)
            dirs.flatMap { dir ->
                val url = daemonUrl("/list")
                    .addQueryParameter("dir", dir)
                    .addQueryParameter("root", root)
                    .build()
                val body = executeStringRequest(Request.Builder().url(url).get())
                json.decodeFromString<List<LocalFileEntry>>(body)
            }
        }

    override suspend fun openReadStream(absolutePath: String, offset: Long): InputStream =
        withContext(ioDispatcher) {
            val url = daemonUrl("/read")
                .addQueryParameter("path", absolutePath)
                .addQueryParameter("offset", offset.coerceAtLeast(0L).toString())
                .build()
            val req = Request.Builder()
                .url(url)
                .header(InstaFileDaemon.HEADER_AUTH_TOKEN, getOrCreateAuthToken())
                .get()
                .build()
            val response = streamHttp.newCall(req).execute()
            if (!response.isSuccessful) {
                val err = response.body?.string().orEmpty()
                response.close()
                throw IOException("Helper daemon read failed (${response.code}): $err")
            }
            val body = response.body ?: run {
                response.close()
                throw IOException("Empty stream from helper daemon for $absolutePath")
            }
            val delegate = body.byteStream()
            object : InputStream() {
                override fun read(): Int = delegate.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
                override fun close() {
                    runCatching { delegate.close() }
                    runCatching { response.close() }
                }
            }
        }

    override suspend fun getAuthenticatedReadUrl(absolutePath: String): AuthenticatedMediaUrl {
        val url = daemonUrl("/read")
            .addQueryParameter("path", absolutePath)
            .build()
            .toString()
        return AuthenticatedMediaUrl(
            url = url,
            headers = mapOf(InstaFileDaemon.HEADER_AUTH_TOKEN to getOrCreateAuthToken())
        )
    }

    override suspend fun openWriteStream(absolutePath: String, append: Boolean): OutputStream =
        withContext(ioDispatcher) {
            val encodedPath = URLEncoder.encode(absolutePath, "UTF-8")
            val url = URL("http://127.0.0.1:${getDaemonPort()}/write?path=$encodedPath&append=$append")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 0
                setRequestProperty(InstaFileDaemon.HEADER_AUTH_TOKEN, getOrCreateAuthToken())
                setRequestProperty("Content-Type", "application/octet-stream")
                setChunkedStreamingMode(256 * 1024)
                connect()
            }
            val rawOut = conn.outputStream
            object : FilterOutputStream(rawOut) {
                private var closed = false
                override fun write(b: ByteArray, off: Int, len: Int) {
                    out.write(b, off, len)
                }

                override fun close() {
                    if (closed) return
                    closed = true
                    try {
                        out.flush()
                        out.close()
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            val err = runCatching {
                                conn.errorStream?.bufferedReader()?.readText()
                            }.getOrNull().orEmpty()
                            throw IOException("Helper daemon write failed ($code): $err")
                        }
                    } finally {
                        conn.disconnect()
                    }
                }
            }
        }

    override suspend fun renameFile(fromPath: String, toPath: String): Boolean =
        withContext(ioDispatcher) {
            val url = daemonUrl("/rename")
                .addQueryParameter("from", fromPath)
                .addQueryParameter("to", toPath)
                .build()
            val body = executeStringRequest(Request.Builder().url(url).post(ByteArray(0).toRequestBody()))
            json.decodeFromString<OkResponse>(body).ok
        }

    override suspend fun deleteFile(absolutePath: String): Boolean =
        withContext(ioDispatcher) {
            val url = daemonUrl("/file")
                .addQueryParameter("path", absolutePath)
                .build()
            val body = executeStringRequest(Request.Builder().url(url).delete())
            json.decodeFromString<OkResponse>(body).ok
        }

    override suspend fun exists(absolutePath: String): Boolean = fetchStat(absolutePath).exists

    override suspend fun getFileSize(absolutePath: String): Long = fetchStat(absolutePath).sizeBytes

    override suspend fun getLastModified(absolutePath: String): Long = fetchStat(absolutePath).lastModifiedMs

    override suspend fun getAvailableBytes(path: String): Long = withContext(ioDispatcher) {
        val url = daemonUrl("/avail")
            .addQueryParameter("path", path)
            .build()
        val body = executeStringRequest(Request.Builder().url(url).get())
        json.decodeFromString<AvailResponse>(body).availableBytes
    }

    override suspend fun computeMd5(absolutePath: String): String = withContext(ioDispatcher) {
        val url = daemonUrl("/md5")
            .addQueryParameter("path", absolutePath)
            .build()
        val body = executeStringRequest(
            builder = Request.Builder().url(url).get(),
            client = streamHttp
        )
        json.decodeFromString<Md5Response>(body).md5
    }

    override suspend fun forceStopInsta360(): Boolean = withContext(ioDispatcher) {
        val url = daemonUrl("/force-stop-insta360").build()
        val body = executeStringRequest(Request.Builder().url(url).post(ByteArray(0).toRequestBody()))
        json.decodeFromString<OkResponse>(body).ok
    }

    override fun dispose() {
        stopPairingDiscovery()
        runCatching { adbManager.disconnect() }
    }

    private suspend fun connectAdbAndLaunchDaemon(manualPort: Int?, timeoutMs: Long) {
        val connected = if (manualPort != null) {
            adbManager.connect("127.0.0.1", manualPort)
        } else {
            adbManager.autoConnect(context, timeoutMs)
        }
        if (!connected) {
            throw IOException(
                "Could not connect to Wireless Debugging. Turn ON 'Wireless debugging' in Developer Options and tap Reconnect."
            )
        }

        try {
            val port = getDaemonPort()
            val token = getOrCreateAuthToken()
            val pkg = context.packageName
            val daemonClass = InstaFileDaemon::class.java.name
            val shellCmd = buildString {
                append("APK=\$(pm path ").append(pkg).append(" | head -n 1 | cut -d: -f2); ")
                append("TMP_APK=/data/local/tmp/insta360sync_daemon.apk; ")
                append("rm -f \"\$TMP_APK\" && cp \"\$APK\" \"\$TMP_APK\" && chmod 400 \"\$TMP_APK\"; ")
                append("pkill -f ").append(daemonClass).append(" >/dev/null 2>&1 || true; ")
                append("if command -v setsid >/dev/null 2>&1; then ")
                append("setsid sh -c \"CLASSPATH='\$TMP_APK' app_process / ")
                append(daemonClass).append(" ").append(port).append(" ").append(token)
                append(" </dev/null >/dev/null 2>&1\" </dev/null >/dev/null 2>&1 & ")
                append("else ")
                append("nohup sh -c \"CLASSPATH='\$TMP_APK' app_process / ")
                append(daemonClass).append(" ").append(port).append(" ").append(token)
                append(" </dev/null >/dev/null 2>&1\" </dev/null >/dev/null 2>&1 & ")
                append("fi; ")
                append("echo INSTA_DAEMON\"\"_LAUNCHED; exit\n")
            }

            adbManager.openStream("shell:").use { stream ->
                val out = stream.openOutputStream()
                out.write(shellCmd.toByteArray(Charsets.UTF_8))
                out.flush()
                withTimeoutOrNull(4_000L) {
                    val reader = stream.openInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.contains("INSTA_DAEMON_LAUNCHED")) break
                    }
                }
            }
        } finally {
            // Immediately close ADB session so the user can turn Wireless Debugging OFF safely
            runCatching { adbManager.disconnect() }
        }

        // Wait up to 6 seconds for InstaFileDaemon to start listening on 127.0.0.1
        repeat(20) {
            if (pingDaemon()) return
            delay(300L)
        }
        throw IOException("Helper daemon did not respond after launch. Check that Wireless Debugging is enabled and retry.")
    }

    private fun pingDaemon(): Boolean {
        return runCatching {
            val req = Request.Builder()
                .url(daemonUrl("/ping").build())
                .header(InstaFileDaemon.HEADER_AUTH_TOKEN, getOrCreateAuthToken())
                .get()
                .build()
            fastHttp.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    private suspend fun publishConnectedStatus() {
        val dirs = runCatching { discoverGalleryDirs() }.getOrDefault(emptyList())
        _status.value = StorageBridgeStatus.Connected(
            detectedGalleryDirs = dirs,
            insta360Installed = isPackageInstalled(InstaFileDaemon.INSTA360_PACKAGE_NAME),
            daemonPort = getDaemonPort()
        )
    }

    private suspend fun fetchStat(absolutePath: String): StatResponse = withContext(ioDispatcher) {
        val url = daemonUrl("/stat")
            .addQueryParameter("path", absolutePath)
            .build()
        val body = executeStringRequest(Request.Builder().url(url).get())
        json.decodeFromString<StatResponse>(body)
    }

    private fun executeStringRequest(
        builder: Request.Builder,
        client: OkHttpClient = fastHttp
    ): String {
        val req = builder
            .header(InstaFileDaemon.HEADER_AUTH_TOKEN, getOrCreateAuthToken())
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Helper daemon error (${resp.code}): $body")
                }
                return body
            }
        } catch (io: IOException) {
            if (!pingDaemon()) {
                _status.value = if (isPaired()) {
                    StorageBridgeStatus.DaemonStopped
                } else {
                    StorageBridgeStatus.PairingRequired
                }
            }
            throw io
        }
    }

    private fun daemonUrl(path: String) =
        "http://127.0.0.1:${getDaemonPort()}$path".toHttpUrl().newBuilder()

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    companion object {
        const val DEFAULT_INSTA360_FILES_ROOT =
            "/storage/emulated/0/Android/data/com.arashivision.insta360akiko/files"
        private const val PREFS_NAME = "insta360_builtin_adb_bridge"
        private const val KEY_PAIRED = "is_paired"
        private const val KEY_DAEMON_PORT = "daemon_port"
        private const val KEY_DAEMON_TOKEN = "daemon_auth_token"
    }
}
