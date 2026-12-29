package com.insta360sync.core.sync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import com.insta360sync.core.model.ClipFileRole
import com.insta360sync.core.model.MediaClip
import com.insta360sync.core.model.MediaType
import com.insta360sync.core.storage.AuthenticatedMediaUrl
import com.insta360sync.core.storage.InstaStorageBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class ExtractedThumbnail(
    val thumbnailPath: String,
    val durationMs: Long?
)

/**
 * Extracts lightweight WebP thumbnails (~30-50 KB) via an in-process seekable [MediaDataSource]
 * backed by buffered HTTP Range requests to our 127.0.0.1 helper daemon.
 *
 * Why MediaDataSource instead of setDataSource(httpUrl):
 * Android's native `media.extractor` service does not inherit our app's 127.0.0.1 cleartext
 * network_security_config and rejects custom .insv/.lrv URL extensions. Reading Ranges in-process
 * via MediaDataSource works reliably on Android 11–16+ without copying multi-GB files to disk.
 */
class ClipThumbnailExtractor(
    private val context: Context,
    private val storageBridge: InstaStorageBridge
) {
    private val thumbDir: File by lazy {
        File(context.filesDir, "thumbnails").apply { mkdirs() }
    }

    private val rangeHttp = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun extractIfMissing(clip: MediaClip): ExtractedThumbnail? = withContext(Dispatchers.IO) {
        val outFile = File(thumbDir, "${clip.clipId}.webp")
        if (outFile.exists() && outFile.length() > 0L) {
            return@withContext ExtractedThumbnail(outFile.absolutePath, clip.durationMs)
        }

        // Prefer LRV proxy (fast H.264), then primary video, then photo
        val candidate = clip.files.firstOrNull { it.isLocalPresent && it.role == ClipFileRole.PREVIEW_LRV }
            ?: clip.files.firstOrNull { it.isLocalPresent && it.role == ClipFileRole.VIDEO_PRIMARY }
            ?: clip.files.firstOrNull { it.isLocalPresent && it.role == ClipFileRole.PHOTO_PRIMARY }
            ?: return@withContext null

        val absPath = candidate.localAbsolutePath ?: return@withContext null
        val isPhoto = clip.mediaType == MediaType.PHOTO_360 || clip.mediaType == MediaType.PHOTO_FLAT

        return@withContext runCatching {
            if (isPhoto) {
                storageBridge.openReadStream(absPath, 0L).use { stream ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    val bmp = BitmapFactory.decodeStream(stream, null, opts) ?: return@use null
                    val scaled = scaleDown(bmp, 480)
                    saveWebp(scaled, outFile)
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                    ExtractedThumbnail(outFile.absolutePath, null)
                }
            } else {
                val totalSize = candidate.localSizeBytes ?: storageBridge.getFileSize(absPath)
                if (totalSize <= 0L) return@runCatching null
                val mediaUrl = storageBridge.getAuthenticatedReadUrl(absPath)
                val dataSource = DaemonRangeMediaDataSource(
                    httpClient = rangeHttp,
                    mediaUrl = mediaUrl,
                    fileSize = totalSize
                )
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(dataSource)
                    val durationMs = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION
                    )?.toLongOrNull()
                    val frame = retriever.getFrameAtTime(
                        1_000_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    ) ?: retriever.getFrameAtTime(0L)
                        ?: retriever.frameAtTime
                        ?: return@runCatching null
                    val scaled = scaleDown(frame, 480)
                    saveWebp(scaled, outFile)
                    if (scaled !== frame) scaled.recycle()
                    frame.recycle()
                    ExtractedThumbnail(outFile.absolutePath, durationMs)
                } finally {
                    runCatching { retriever.release() }
                    runCatching { dataSource.close() }
                }
            }
        }.getOrNull()
    }

    private fun scaleDown(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val largest = maxOf(w, h)
        if (largest <= maxEdge) return bitmap
        val ratio = maxEdge.toFloat() / largest.toFloat()
        return Bitmap.createScaledBitmap(
            bitmap,
            (w * ratio).toInt().coerceAtLeast(1),
            (h * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    private fun saveWebp(bitmap: Bitmap, target: File) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        FileOutputStream(tmp).use { out ->
            bitmap.compress(format, 80, out)
        }
        if (target.exists()) target.delete()
        tmp.renameTo(target)
    }

    /**
     * Seekable MediaDataSource with a 256 KB sliding buffer over our 127.0.0.1 HTTP Range endpoint.
     */
    private class DaemonRangeMediaDataSource(
        private val httpClient: OkHttpClient,
        private val mediaUrl: AuthenticatedMediaUrl,
        private val fileSize: Long
    ) : MediaDataSource() {

        private var cachedStart: Long = -1L
        private var cachedBytes: ByteArray = ByteArray(0)

        override fun getSize(): Long = fileSize

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= fileSize) return -1
            val toRead = minOf(size.toLong(), fileSize - position).toInt()
            if (toRead <= 0) return 0

            // Fast path: serve directly from our 256 KB read-ahead window
            val cachedEnd = cachedStart + cachedBytes.size
            if (cachedStart in 0..position && position + toRead <= cachedEnd) {
                val rel = (position - cachedStart).toInt()
                System.arraycopy(cachedBytes, rel, buffer, offset, toRead)
                return toRead
            }

            // Fetch a 256 KB (or larger if requested) window from 127.0.0.1
            val windowSize = maxOf(READ_AHEAD_BYTES, toRead)
            val rangeEnd = minOf(fileSize - 1L, position + windowSize - 1L)

            val reqBuilder = Request.Builder()
                .url(mediaUrl.url)
                .header("Range", "bytes=$position-$rangeEnd")
                .get()
            mediaUrl.headers.forEach { (k, v) -> reqBuilder.header(k, v) }

            val bytes = httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) return -1
                resp.body?.bytes() ?: return -1
            }

            if (bytes.isEmpty()) return -1
            cachedStart = position
            cachedBytes = bytes

            val copyLen = minOf(toRead, bytes.size)
            System.arraycopy(bytes, 0, buffer, offset, copyLen)
            return copyLen
        }

        override fun close() {
            cachedBytes = ByteArray(0)
            cachedStart = -1L
        }

        companion object {
            private const val READ_AHEAD_BYTES = 256 * 1024
        }
    }
}
