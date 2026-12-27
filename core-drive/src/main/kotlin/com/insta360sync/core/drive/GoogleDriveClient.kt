package com.insta360sync.core.drive

import com.insta360sync.core.model.RemoteFileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Serializable
data class DriveFileDto(
    val id: String,
    val name: String = "",
    val mimeType: String = "",
    val size: String? = null,
    val md5Checksum: String? = null,
    val modifiedTime: String? = null,
    val parents: List<String> = emptyList(),
    val trashed: Boolean = false,
    val appProperties: Map<String, String> = emptyMap()
)

@Serializable
data class DriveFolderItem(
    val id: String,
    val name: String
)

@Serializable
private data class DriveFileListResponse(
    val files: List<DriveFileDto> = emptyList(),
    val nextPageToken: String? = null
)

@Serializable
private data class CreateFolderRequest(
    val name: String,
    val mimeType: String = GoogleDriveClient.FOLDER_MIME_TYPE,
    val parents: List<String>? = null
)

@Serializable
private data class ResumableInitMetadata(
    val name: String,
    val parents: List<String>,
    val appProperties: Map<String, String>
)

data class DriveUploadResult(
    val remoteFile: RemoteFileEntry,
    val sessionUri: String?
)

/**
 * Direct Google Drive REST API v3 client tailored for multi-GB Insta360 X6 .insv files.
 */
class GoogleDriveClient(
    private val tokenProvider: DriveAccessTokenProvider,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
    private val uploadBaseUrl: String = DEFAULT_UPLOAD_BASE_URL,
    private val chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE_BYTES
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val folderIdCache = ConcurrentHashMap<String, String>()

    fun clearFolderCache() {
        folderIdCache.clear()
    }

    /**
     * Lists child folders inside [parentFolderId] ("root" for My Drive root), sorted by name.
     * Used by the UI Google Drive Folder Picker so the user can designate any directory.
     */
    suspend fun listFolders(parentFolderId: String = "root"): List<DriveFolderItem> =
        withContext(Dispatchers.IO) {
            val token = tokenProvider.getValidAccessToken()
            val folders = mutableListOf<DriveFolderItem>()
            var pageToken: String? = null

            do {
                val urlBuilder = "$apiBaseUrl/files".toHttpUrl().newBuilder()
                    .addQueryParameter(
                        "q",
                        "'$parentFolderId' in parents and mimeType = '$FOLDER_MIME_TYPE' and trashed = false"
                    )
                    .addQueryParameter("fields", "nextPageToken,files(id,name)")
                    .addQueryParameter("orderBy", "name")
                    .addQueryParameter("pageSize", "200")
                if (!pageToken.isNullOrBlank()) {
                    urlBuilder.addQueryParameter("pageToken", pageToken)
                }

                val request = Request.Builder()
                    .url(urlBuilder.build())
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("Failed to list Drive folders (${response.code}): ${response.body?.string()}")
                    }
                    val parsed = json.decodeFromString<DriveFileListResponse>(response.body?.string().orEmpty())
                    parsed.files.forEach { dto ->
                        folders.add(DriveFolderItem(id = dto.id, name = dto.name))
                    }
                    pageToken = parsed.nextPageToken
                }
            } while (!pageToken.isNullOrBlank())

            folders
        }

    /**
     * Creates a new subfolder inside [parentFolderId] ("root" for My Drive root).
     */
    suspend fun createSubfolder(name: String, parentFolderId: String = "root"): DriveFolderItem =
        withContext(Dispatchers.IO) {
            val id = createFolder(
                name = name.trim(),
                parentId = if (parentFolderId == "root") null else parentFolderId
            )
            DriveFolderItem(id = id, name = name.trim())
        }

    /**
     * Resolves a folder by ID (e.g. extracted from a pasted Google Drive folder URL) and verifies it exists.
     */
    suspend fun getFolderById(folderId: String): DriveFolderItem = withContext(Dispatchers.IO) {
        val token = tokenProvider.getValidAccessToken()
        val url = "$apiBaseUrl/files/$folderId".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "id,name,mimeType,trashed")
            .build()

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Cannot access Drive folder '$folderId' (${response.code}).")
            }
            val dto = json.decodeFromString<DriveFileDto>(response.body?.string().orEmpty())
            if (dto.trashed) {
                throw IOException("Drive folder '${dto.name}' is in Trash.")
            }
            if (dto.mimeType != FOLDER_MIME_TYPE) {
                throw IOException("Selected Drive item '${dto.name}' is not a folder.")
            }
            DriveFolderItem(id = dto.id, name = dto.name)
        }
    }

    suspend fun ensureRootFolder(folderName: String): String = withContext(Dispatchers.IO) {
        val cacheKey = "root::$folderName"
        folderIdCache[cacheKey]?.let { return@withContext it }

        val existing = findFolderByName(name = folderName, parentId = null)
        val id = existing ?: createFolder(name = folderName, parentId = null)
        folderIdCache[cacheKey] = id
        id
    }

    suspend fun ensureNestedFolder(rootFolderId: String, relativeDirPath: String): String =
        withContext(Dispatchers.IO) {
            val segments = relativeDirPath.replace('\\', '/')
                .split('/')
                .filter { it.isNotBlank() }

            var currentParent = rootFolderId
            var pathSoFar = rootFolderId
            for (segment in segments) {
                pathSoFar = "$pathSoFar/$segment"
                val cached = folderIdCache[pathSoFar]
                if (cached != null) {
                    currentParent = cached
                    continue
                }
                val existing = findFolderByName(name = segment, parentId = currentParent)
                val folderId = existing ?: createFolder(name = segment, parentId = currentParent)
                folderIdCache[pathSoFar] = folderId
                currentParent = folderId
            }
            currentParent
        }

    suspend fun listAllSyncedFiles(rootFolderId: String): List<RemoteFileEntry> =
        withContext(Dispatchers.IO) {
            val results = mutableListOf<RemoteFileEntry>()
            val queue = ArrayDeque<Pair<String, String>>()
            queue.add(rootFolderId to "")

            while (queue.isNotEmpty()) {
                val (folderId, prefix) = queue.removeFirst()
                val children = listChildren(folderId)
                for (child in children) {
                    if (child.trashed) continue
                    val childRel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                    if (child.mimeType == FOLDER_MIME_TYPE) {
                        folderIdCache["$folderId/${child.name}"] = child.id
                        queue.add(child.id to childRel)
                    } else {
                        val relPath = child.appProperties[PROP_RELATIVE_PATH]
                            ?.takeIf { it.isNotBlank() }
                            ?: childRel
                        results.add(child.toRemoteFileEntry(relPath))
                    }
                }
            }
            results
        }

    suspend fun getFileMetadata(driveFileId: String): RemoteFileEntry? =
        withContext(Dispatchers.IO) {
            val token = tokenProvider.getValidAccessToken()
            val url = "$apiBaseUrl/files/$driveFileId".toHttpUrl().newBuilder()
                .addQueryParameter("fields", FILE_FIELDS)
                .build()

            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (response.code == 404) return@withContext null
                if (!response.isSuccessful) {
                    throw IOException("Drive metadata fetch failed (${response.code}): ${response.body?.string()}")
                }
                val body = response.body?.string().orEmpty()
                val dto = json.decodeFromString<DriveFileDto>(body)
                val relPath = dto.appProperties[PROP_RELATIVE_PATH] ?: dto.name
                dto.toRemoteFileEntry(relPath)
            }
        }

    suspend fun uploadFileResumable(
        fileName: String,
        relativePath: String,
        clipId: String,
        parentFolderId: String,
        totalBytes: Long,
        originalModifiedMs: Long,
        existingSessionUri: String?,
        openStreamAtOffset: suspend (offset: Long) -> InputStream,
        onSessionCreated: suspend (sessionUri: String) -> Unit,
        onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit
    ): DriveUploadResult = withContext(Dispatchers.IO) {
        require(totalBytes >= 0L) { "Invalid totalBytes: $totalBytes" }

        var sessionUri = existingSessionUri
        var startOffset = 0L

        if (!sessionUri.isNullOrBlank()) {
            when (val probe = probeResumableSession(sessionUri, totalBytes)) {
                is ProbeResult.AlreadyCompleted -> {
                    val rel = probe.dto.appProperties[PROP_RELATIVE_PATH] ?: relativePath
                    return@withContext DriveUploadResult(probe.dto.toRemoteFileEntry(rel), null)
                }
                is ProbeResult.ResumeAt -> {
                    startOffset = probe.nextOffset
                }
                ProbeResult.Expired -> {
                    sessionUri = null
                    startOffset = 0L
                }
            }
        }

        if (sessionUri.isNullOrBlank()) {
            sessionUri = initiateResumableSession(
                fileName = fileName,
                relativePath = relativePath,
                clipId = clipId,
                parentFolderId = parentFolderId,
                totalBytes = totalBytes,
                originalModifiedMs = originalModifiedMs
            )
            onSessionCreated(sessionUri)
        }

        if (totalBytes == 0L) {
            val dto = uploadChunk(
                sessionUri = sessionUri,
                data = ByteArray(0),
                length = 0,
                startOffset = 0L,
                totalBytes = 0L
            ) ?: throw IOException("Empty file upload did not return Drive metadata")
            return@withContext DriveUploadResult(dto.toRemoteFileEntry(relativePath), null)
        }

        var offset = startOffset
        onProgress(offset, totalBytes)

        openStreamAtOffset(offset).use { stream ->
            val buffer = ByteArray(chunkSizeBytes)
            while (offset < totalBytes) {
                val read = readFully(stream, buffer)
                if (read <= 0) {
                    throw IOException("Unexpected EOF while uploading $fileName at offset $offset / $totalBytes")
                }

                val completedDto = uploadChunk(
                    sessionUri = sessionUri,
                    data = buffer,
                    length = read,
                    startOffset = offset,
                    totalBytes = totalBytes
                )

                offset += read
                onProgress(offset, totalBytes)

                if (completedDto != null) {
                    val rel = completedDto.appProperties[PROP_RELATIVE_PATH] ?: relativePath
                    return@withContext DriveUploadResult(
                        remoteFile = completedDto.toRemoteFileEntry(rel),
                        sessionUri = null
                    )
                }
            }
        }

        throw IOException("Upload reached EOF without completion response from Drive for $fileName")
    }

    suspend fun downloadFileResumable(
        driveFileId: String,
        expectedTotalBytes: Long,
        existingBytes: Long,
        outputStream: OutputStream,
        onProgress: suspend (bytesDownloaded: Long, totalBytes: Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        val token = tokenProvider.getValidAccessToken()
        val url = "$apiBaseUrl/files/$driveFileId".toHttpUrl().newBuilder()
            .addQueryParameter("alt", "media")
            .build()

        val reqBuilder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()

        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (response.code == 416 && existingBytes >= expectedTotalBytes && expectedTotalBytes > 0L) {
                onProgress(expectedTotalBytes, expectedTotalBytes)
                return@withContext
            }
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("Drive download failed (${response.code}): ${response.body?.string()}")
            }

            val body = response.body ?: throw IOException("Empty response body from Drive download")
            val total = if (expectedTotalBytes > 0L) expectedTotalBytes else existingBytes + body.contentLength()
            var downloaded = if (response.code == 206) existingBytes else 0L

            val buffer = ByteArray(256 * 1024)
            body.byteStream().use { input ->
                var lastReported = downloaded
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    outputStream.write(buffer, 0, read)
                    downloaded += read
                    if (downloaded - lastReported >= 512 * 1024 || downloaded >= total) {
                        onProgress(downloaded, total)
                        lastReported = downloaded
                    }
                }
                outputStream.flush()
            }
            onProgress(downloaded, total)
        }
    }

    private suspend fun initiateResumableSession(
        fileName: String,
        relativePath: String,
        clipId: String,
        parentFolderId: String,
        totalBytes: Long,
        originalModifiedMs: Long
    ): String {
        val token = tokenProvider.getValidAccessToken()
        val url = "$uploadBaseUrl/files".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "resumable")
            .addQueryParameter("fields", FILE_FIELDS)
            .build()

        val metadata = ResumableInitMetadata(
            name = fileName,
            parents = listOf(parentFolderId),
            appProperties = mapOf(
                PROP_CLIP_ID to clipId,
                PROP_RELATIVE_PATH to relativePath,
                PROP_ORIGINAL_MODIFIED to originalModifiedMs.toString()
            )
        )

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("X-Upload-Content-Type", "application/octet-stream")
            .header("X-Upload-Content-Length", totalBytes.toString())
            .post(json.encodeToString(metadata).toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Failed to initiate Drive upload (${response.code}): ${response.body?.string()}")
            }
            return response.header("Location")
                ?: throw IOException("Drive resumable init response missing Location header")
        }
    }

    private sealed interface ProbeResult {
        data class AlreadyCompleted(val dto: DriveFileDto) : ProbeResult
        data class ResumeAt(val nextOffset: Long) : ProbeResult
        data object Expired : ProbeResult
    }

    private suspend fun probeResumableSession(sessionUri: String, totalBytes: Long): ProbeResult {
        val token = tokenProvider.getValidAccessToken()
        val request = Request.Builder()
            .url(sessionUri)
            .header("Authorization", "Bearer $token")
            .header("Content-Range", "bytes */$totalBytes")
            .put(ByteArray(0).toRequestBody(OCTET_MEDIA_TYPE))
            .build()

        return httpClient.newCall(request).execute().use { response ->
            when (response.code) {
                200, 201 -> {
                    val dto = json.decodeFromString<DriveFileDto>(response.body?.string().orEmpty())
                    ProbeResult.AlreadyCompleted(dto)
                }
                308 -> {
                    val rangeHeader = response.header("Range")
                    val nextOffset = parseNextOffsetFromRangeHeader(rangeHeader)
                    ProbeResult.ResumeAt(nextOffset)
                }
                404, 410 -> ProbeResult.Expired
                else -> ProbeResult.Expired
            }
        }
    }

    private suspend fun uploadChunk(
        sessionUri: String,
        data: ByteArray,
        length: Int,
        startOffset: Long,
        totalBytes: Long
    ): DriveFileDto? {
        val token = tokenProvider.getValidAccessToken()
        val endOffset = startOffset + length - 1
        val contentRange = if (totalBytes == 0L) {
            "bytes */0"
        } else {
            "bytes $startOffset-$endOffset/$totalBytes"
        }

        val body = data.toRequestBody(OCTET_MEDIA_TYPE, 0, length)
        val request = Request.Builder()
            .url(sessionUri)
            .header("Authorization", "Bearer $token")
            .header("Content-Range", contentRange)
            .put(body)
            .build()

        httpClient.newCall(request).execute().use { response ->
            return when (response.code) {
                200, 201 -> json.decodeFromString<DriveFileDto>(response.body?.string().orEmpty())
                308 -> null
                else -> throw IOException("Drive chunk upload failed (${response.code}): ${response.body?.string()}")
            }
        }
    }

    private suspend fun findFolderByName(name: String, parentId: String?): String? {
        val token = tokenProvider.getValidAccessToken()
        val escapedName = name.replace("'", "\\'")
        val parentClause = if (parentId != null) " and '$parentId' in parents" else " and 'root' in parents"
        val query = "mimeType = '$FOLDER_MIME_TYPE' and name = '$escapedName' and trashed = false$parentClause"

        val url = "$apiBaseUrl/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("fields", "files(id,name)")
            .addQueryParameter("pageSize", "1")
            .build()

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Drive folder lookup failed (${response.code}): ${response.body?.string()}")
            }
            val parsed = json.decodeFromString<DriveFileListResponse>(response.body?.string().orEmpty())
            return parsed.files.firstOrNull()?.id
        }
    }

    private suspend fun createFolder(name: String, parentId: String?): String {
        val token = tokenProvider.getValidAccessToken()
        val url = "$apiBaseUrl/files".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "id,name")
            .build()

        val payload = CreateFolderRequest(
            name = name,
            parents = parentId?.let { listOf(it) }
        )

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .post(json.encodeToString(payload).toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Drive folder creation failed (${response.code}): ${response.body?.string()}")
            }
            return json.decodeFromString<DriveFileDto>(response.body?.string().orEmpty()).id
        }
    }

    private suspend fun listChildren(folderId: String): List<DriveFileDto> {
        val token = tokenProvider.getValidAccessToken()
        val items = mutableListOf<DriveFileDto>()
        var pageToken: String? = null

        do {
            val urlBuilder = "$apiBaseUrl/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", "'$folderId' in parents and trashed = false")
                .addQueryParameter("fields", "nextPageToken,files($FILE_FIELDS)")
                .addQueryParameter("pageSize", "1000")
            if (!pageToken.isNullOrBlank()) {
                urlBuilder.addQueryParameter("pageToken", pageToken)
            }

            val request = Request.Builder()
                .url(urlBuilder.build())
                .header("Authorization", "Bearer $token")
                .get()
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Drive list failed (${response.code}): ${response.body?.string()}")
                }
                val parsed = json.decodeFromString<DriveFileListResponse>(response.body?.string().orEmpty())
                items.addAll(parsed.files)
                pageToken = parsed.nextPageToken
            }
        } while (!pageToken.isNullOrBlank())

        return items
    }

    private fun DriveFileDto.toRemoteFileEntry(resolvedRelativePath: String): RemoteFileEntry {
        val parsedModified = modifiedTime?.let {
            runCatching { Instant.parse(it).toEpochMilli() }.getOrDefault(0L)
        } ?: 0L
        return RemoteFileEntry(
            driveFileId = id,
            fileName = name,
            relativePath = resolvedRelativePath,
            sizeBytes = size?.toLongOrNull() ?: 0L,
            md5Checksum = md5Checksum,
            modifiedTimeMs = parsedModified,
            clipId = appProperties[PROP_CLIP_ID],
            trashed = trashed
        )
    }

    private fun readFully(stream: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = stream.read(buffer, total, buffer.size - total)
            if (read <= 0) break
            total += read
        }
        return total
    }

    internal fun parseNextOffsetFromRangeHeader(rangeHeader: String?): Long {
        if (rangeHeader.isNullOrBlank()) return 0L
        val endStr = rangeHeader.substringAfter("-", "")
        val endByte = endStr.toLongOrNull() ?: return 0L
        return endByte + 1L
    }

    companion object {
        const val DEFAULT_API_BASE_URL = "https://www.googleapis.com/drive/v3"
        const val DEFAULT_UPLOAD_BASE_URL = "https://www.googleapis.com/upload/drive/v3"
        const val DRIVE_FULL_SCOPE = "https://www.googleapis.com/auth/drive"
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        const val DEFAULT_CHUNK_SIZE_BYTES = 8 * 1024 * 1024 // 8 MB (multiple of 256 KB)

        const val PROP_CLIP_ID = "insta360ClipId"
        const val PROP_RELATIVE_PATH = "insta360RelativePath"
        const val PROP_ORIGINAL_MODIFIED = "insta360OriginalModifiedMs"

        private const val FILE_FIELDS =
            "id,name,mimeType,size,md5Checksum,modifiedTime,parents,trashed,appProperties"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OCTET_MEDIA_TYPE = "application/octet-stream".toMediaType()

        fun extractFolderIdFromInput(rawInput: String): String {
            val trimmed = rawInput.trim()
            val foldersMarker = "/folders/"
            val idx = trimmed.indexOf(foldersMarker)
            if (idx >= 0) {
                return trimmed.substring(idx + foldersMarker.length)
                    .substringBefore('?')
                    .substringBefore('/')
                    .trim()
            }
            return trimmed
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
