package com.insta360sync.core.storage.daemon

import androidx.annotation.Keep
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight standalone HTTP/1.1 loopback file helper spawned inside shell UID (2000) via
 * `app_process` directly from our own APK — zero external Shizuku app required.
 *
 * Security invariants:
 * - Binds strictly to 127.0.0.1 (unreachable from Wi-Fi / LAN).
 * - Requires constant-time verified 256-bit `X-Auth-Token` header on every request.
 * - Restricts all file paths strictly to `/storage/emulated/` or `/sdcard/` (or test root in unit tests).
 * - Outlives Android Wireless Debugging once started, so the user can turn Wireless Debugging OFF.
 */
@Keep
class InstaFileDaemon(
    private val port: Int,
    private val authToken: String,
    private val allowedPathPrefixes: List<String> = DEFAULT_ALLOWED_PREFIXES
) {
    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool()

    @Volatile
    private var serverSocket: ServerSocket? = null

    val boundPort: Int
        get() = serverSocket?.localPort ?: port

    fun startBlocking() {
        val server = startListening()
        while (running.get()) {
            try {
                val client = server.accept()
                executor.execute { handleClient(client) }
            } catch (_: Throwable) {
                if (!running.get()) break
            }
        }
    }

    fun startAsync(): Thread {
        startListening()
        return Thread({
            val server = serverSocket ?: return@Thread
            while (running.get()) {
                try {
                    val client = server.accept()
                    executor.execute { handleClient(client) }
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }, "InstaFileDaemon-Accept").apply {
            isDaemon = true
            start()
        }
    }

    private fun startListening(): ServerSocket {
        val server = ServerSocket(port, 32, InetAddress.getByName("127.0.0.1")).apply {
            reuseAddress = true
        }
        serverSocket = server
        running.set(true)
        return server
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        executor.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
        socket.use { conn ->
            conn.soTimeout = 120_000
            val input = BufferedInputStream(conn.getInputStream(), 64 * 1024)
            val output = conn.getOutputStream()

            val requestLine = readLineAscii(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeJson(output, 400, """{"error":"Bad request"}""")
                return
            }
            val method = parts[0].uppercase()
            val rawTarget = parts[1]

            val headers = linkedMapOf<String, String>()
            while (true) {
                val line = readLineAscii(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val k = line.substring(0, colon).trim().lowercase()
                    val v = line.substring(colon + 1).trim()
                    headers[k] = v
                }
            }

            val providedToken = headers[HEADER_AUTH_TOKEN] ?: ""
            if (!constantTimeEquals(providedToken, authToken)) {
                writeJson(output, 401, """{"error":"Unauthorized"}""")
                return
            }

            val pathOnly = rawTarget.substringBefore('?')
            val query = parseQuery(rawTarget.substringAfter('?', ""))

            try {
                when {
                    method == "GET" && pathOnly == "/ping" -> {
                        writeJson(output, 200, """{"ok":true,"version":1}""")
                    }
                    method == "GET" && pathOnly == "/discover" -> {
                        val root = requireAllowedPath(query["root"])
                        val dirs = discoverGalleryDirs(root)
                        val jsonArray = dirs.joinToString(prefix = "[", postfix = "]") { quoteJson(it) }
                        writeJson(output, 200, jsonArray)
                    }
                    method == "GET" && pathOnly == "/list" -> {
                        val dir = requireAllowedPath(query["dir"])
                        val root = requireAllowedPath(query["root"])
                        val entries = listFilesRecursive(dir, root)
                        writeJson(output, 200, entries)
                    }
                    (method == "GET" || method == "HEAD") && pathOnly == "/read" -> {
                        val filePath = requireAllowedPath(query["path"])
                        val offsetParam = query["offset"]?.toLongOrNull() ?: 0L
                        handleRead(
                            output = output,
                            filePath = filePath,
                            offsetParam = offsetParam,
                            rangeHeader = headers["range"],
                            headOnly = (method == "HEAD")
                        )
                    }
                    method == "PUT" && pathOnly == "/write" -> {
                        val filePath = requireAllowedPath(query["path"])
                        val append = query["append"].equals("true", ignoreCase = true)
                        handleWrite(input, output, headers, filePath, append)
                    }
                    method == "POST" && pathOnly == "/rename" -> {
                        val from = requireAllowedPath(query["from"])
                        val to = requireAllowedPath(query["to"])
                        val ok = renameFile(from, to)
                        writeJson(output, 200, """{"ok":$ok}""")
                    }
                    method == "DELETE" && pathOnly == "/file" -> {
                        val filePath = requireAllowedPath(query["path"])
                        val file = File(filePath)
                        val ok = !file.exists() || file.delete()
                        writeJson(output, 200, """{"ok":$ok}""")
                    }
                    method == "GET" && pathOnly == "/stat" -> {
                        val filePath = requireAllowedPath(query["path"])
                        val file = File(filePath)
                        val exists = file.exists()
                        val size = if (exists && file.isFile) file.length() else -1L
                        val mod = if (exists) file.lastModified() else 0L
                        writeJson(output, 200, """{"exists":$exists,"sizeBytes":$size,"lastModifiedMs":$mod}""")
                    }
                    method == "GET" && pathOnly == "/avail" -> {
                        val filePath = requireAllowedPath(query["path"])
                        var target = File(filePath)
                        while (!target.exists() && target.parentFile != null) {
                            target = target.parentFile!!
                        }
                        val avail = runCatching { target.usableSpace }.getOrDefault(-1L)
                        writeJson(output, 200, """{"availableBytes":$avail}""")
                    }
                    method == "GET" && pathOnly == "/md5" -> {
                        val filePath = requireAllowedPath(query["path"])
                        val md5 = computeMd5(filePath)
                        writeJson(output, 200, """{"md5":${quoteJson(md5)}}""")
                    }
                    method == "POST" && pathOnly == "/force-stop-insta360" -> {
                        val ok = runCatching {
                            ProcessBuilder("am", "force-stop", INSTA360_PACKAGE_NAME)
                                .redirectErrorStream(true)
                                .start()
                                .waitFor() == 0
                        }.getOrDefault(false)
                        writeJson(output, 200, """{"ok":$ok}""")
                    }
                    method == "POST" && pathOnly == "/shutdown" -> {
                        writeJson(output, 200, """{"ok":true}""")
                        stop()
                    }
                    else -> {
                        writeJson(output, 404, """{"error":"Unknown endpoint"}""")
                    }
                }
            } catch (sec: SecurityException) {
                writeJson(output, 403, """{"error":${quoteJson(sec.message ?: "Forbidden")}}""")
            } catch (t: Throwable) {
                writeJson(output, 500, """{"error":${quoteJson(t.message ?: "Internal error")}}""")
            }
        }
    }

    private fun handleRead(
        output: OutputStream,
        filePath: String,
        offsetParam: Long,
        rangeHeader: String?,
        headOnly: Boolean
    ) {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) {
            writeJson(output, 404, """{"error":"File not found"}""")
            return
        }
        val fileLen = file.length()

        var start = offsetParam.coerceIn(0L, fileLen)
        var end = (fileLen - 1L).coerceAtLeast(0L)
        var partial = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=", ignoreCase = true)) {
            val spec = rangeHeader.substring(6).substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val startStr = spec.substring(0, dash).trim()
                val endStr = spec.substring(dash + 1).trim()
                start = startStr.toLongOrNull() ?: 0L
                end = endStr.toLongOrNull() ?: (fileLen - 1L)
                if (start >= fileLen) {
                    val hdr = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                        "Content-Range: bytes */$fileLen\r\n" +
                        "Content-Length: 0\r\n" +
                        "Connection: close\r\n\r\n"
                    output.write(hdr.toByteArray(Charsets.US_ASCII))
                    output.flush()
                    return
                }
                end = end.coerceAtMost(fileLen - 1L)
                partial = true
            }
        }

        val contentLength = if (fileLen == 0L) 0L else (end - start + 1L).coerceAtLeast(0L)
        val statusLine = if (partial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
        val headersBuilder = StringBuilder()
            .append(statusLine).append("\r\n")
            .append("Content-Type: application/octet-stream\r\n")
            .append("Accept-Ranges: bytes\r\n")
            .append("Content-Length: ").append(contentLength).append("\r\n")
        if (partial && fileLen > 0L) {
            headersBuilder.append("Content-Range: bytes $start-$end/$fileLen\r\n")
        }
        headersBuilder.append("Connection: close\r\n\r\n")

        output.write(headersBuilder.toString().toByteArray(Charsets.US_ASCII))
        output.flush()

        if (headOnly || contentLength == 0L) return

        RandomAccessFile(file, "r").use { raf ->
            if (start > 0L) raf.seek(start)
            val buf = ByteArray(256 * 1024)
            var remaining = contentLength
            while (remaining > 0L) {
                val toRead = minOf(buf.size.toLong(), remaining).toInt()
                val read = raf.read(buf, 0, toRead)
                if (read <= 0) break
                output.write(buf, 0, read)
                remaining -= read
            }
            output.flush()
        }
    }

    private fun handleWrite(
        input: BufferedInputStream,
        output: OutputStream,
        headers: Map<String, String>,
        filePath: String,
        append: Boolean
    ) {
        val file = File(filePath)
        file.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }

        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentLength = headers["content-length"]?.toLongOrNull()

        var bytesWritten = 0L
        FileOutputStream(file, append).use { fos ->
            val buf = ByteArray(256 * 1024)
            if (isChunked) {
                while (true) {
                    val sizeLine = readLineAscii(input) ?: break
                    val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
                    if (chunkSize <= 0) {
                        readLineAscii(input) // trailing CRLF
                        break
                    }
                    var remaining = chunkSize
                    while (remaining > 0) {
                        val read = input.read(buf, 0, minOf(buf.size, remaining))
                        if (read <= 0) break
                        fos.write(buf, 0, read)
                        remaining -= read
                        bytesWritten += read
                    }
                    readLineAscii(input) // chunk trailing CRLF
                }
            } else if (contentLength != null) {
                var remaining = contentLength
                while (remaining > 0L) {
                    val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (read <= 0) break
                    fos.write(buf, 0, read)
                    remaining -= read
                    bytesWritten += read
                }
            } else {
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    fos.write(buf, 0, read)
                    bytesWritten += read
                }
            }
            fos.flush()
        }

        writeJson(output, 200, """{"ok":true,"bytesWritten":$bytesWritten}""")
    }

    private fun discoverGalleryDirs(packageFilesRoot: String): List<String> {
        val root = File(packageFilesRoot)
        if (!root.exists() || !root.isDirectory) return emptyList()

        val found = linkedSetOf<String>()
        val defaultDir = File(root, "Insta360OneR/galleryOriginal")
        if (defaultDir.exists() && defaultDir.isDirectory) {
            found += defaultDir.absolutePath
        }
        root.walkTopDown()
            .maxDepth(3)
            .filter { it.isDirectory && it.name.equals("galleryOriginal", ignoreCase = true) }
            .forEach { found += it.absolutePath }

        return found.toList()
    }

    private fun listFilesRecursive(galleryDir: String, packageFilesRoot: String): String {
        val dir = File(galleryDir)
        if (!dir.exists() || !dir.isDirectory) return "[]"

        val basePrefix = File(packageFilesRoot).absolutePath.trimEnd('/') + "/"
        val sb = StringBuilder("[")
        var first = true

        dir.walkTopDown()
            .onEnter { sub -> !sub.name.startsWith(".") }
            .filter { file ->
                file.isFile &&
                    !file.name.startsWith(".") &&
                    !file.name.endsWith(".part", ignoreCase = true) &&
                    !file.name.endsWith(".tmp", ignoreCase = true)
            }
            .forEach { file ->
                if (!first) sb.append(',')
                first = false
                val abs = file.absolutePath
                val rel = if (abs.startsWith(basePrefix)) abs.removePrefix(basePrefix) else file.name
                sb.append('{')
                    .append("\"absolutePath\":").append(quoteJson(abs)).append(',')
                    .append("\"relativePath\":").append(quoteJson(rel)).append(',')
                    .append("\"fileName\":").append(quoteJson(file.name)).append(',')
                    .append("\"sizeBytes\":").append(file.length()).append(',')
                    .append("\"lastModifiedMs\":").append(file.lastModified())
                    .append('}')
            }
        sb.append(']')
        return sb.toString()
    }

    private fun renameFile(fromPath: String, toPath: String): Boolean {
        val src = File(fromPath)
        val dst = File(toPath)
        if (!src.exists()) return false
        dst.parentFile?.let { parent -> if (!parent.exists()) parent.mkdirs() }
        if (dst.exists()) dst.delete()
        return src.renameTo(dst)
    }

    private fun computeMd5(absolutePath: String): String {
        val file = File(absolutePath)
        require(file.exists() && file.isFile) { "File not found: $absolutePath" }
        val digest = MessageDigest.getInstance("MD5")
        val buf = ByteArray(1024 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun requireAllowedPath(rawPath: String?): String {
        if (rawPath.isNullOrBlank()) throw SecurityException("Missing path parameter")
        val canonical = File(rawPath).canonicalPath
        val allowed = allowedPathPrefixes.any { prefix ->
            val normPrefix = File(prefix).canonicalPath.trimEnd('/')
            canonical == normPrefix || canonical.startsWith("$normPrefix/")
        }
        if (!allowed) {
            throw SecurityException("Path outside allowed storage scope: $canonical")
        }
        return canonical
    }

    private fun writeJson(output: OutputStream, statusCode: Int, jsonBody: String) {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val statusText = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Internal Server Error"
        }
        val headers = "HTTP/1.1 $statusCode $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun readLineAscii(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString(Charsets.US_ASCII.name())
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.US_ASCII)
            }
            baos.write(b)
            prev = b
        }
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) return@mapNotNull null
            val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
            val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
            k to v
        }.toMap()
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }

    private fun quoteJson(value: String): String {
        val sb = StringBuilder(value.length + 2).append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    companion object {
        const val HEADER_AUTH_TOKEN = "x-auth-token"
        const val DEFAULT_PORT = 18360
        const val INSTA360_PACKAGE_NAME = "com.arashivision.insta360akiko"

        val DEFAULT_ALLOWED_PREFIXES = listOf(
            "/storage/emulated",
            "/sdcard"
        )

        @JvmStatic
        fun main(args: Array<String>) {
            val port = args.getOrNull(0)?.toIntOrNull() ?: DEFAULT_PORT
            val token = args.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: error("Missing auth token argument")
            val daemon = InstaFileDaemon(port = port, authToken = token)
            daemon.startBlocking()
        }
    }
}
