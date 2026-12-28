package com.insta360sync.core.sync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import com.insta360sync.core.model.ClipFileRole
import com.insta360sync.core.model.MediaClip
import com.insta360sync.core.model.MediaType
import com.insta360sync.core.storage.InstaStorageBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class ExtractedThumbnail(
    val thumbnailPath: String,
    val durationMs: Long?
)

/**
 * Extracts lightweight WebP thumbnails (~30-50 KB) via our 127.0.0.1 Range-capable helper daemon
 * so offloaded CLOUD_ONLY clips stay visually browsable in the gallery grid without copying multi-GB files.
 */
class ClipThumbnailExtractor(
    private val context: Context,
    private val storageBridge: InstaStorageBridge
) {
    private val thumbDir: File by lazy {
        File(context.filesDir, "thumbnails").apply { mkdirs() }
    }

    suspend fun extractIfMissing(clip: MediaClip): ExtractedThumbnail? = withContext(Dispatchers.IO) {
        val outFile = File(thumbDir, "${clip.clipId}.webp")
        if (outFile.exists() && outFile.length() > 0L) {
            return@withContext ExtractedThumbnail(outFile.absolutePath, clip.durationMs)
        }

        // Prefer LRV proxy (tiny & fast), then primary video, then photo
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
                val mediaUrl = storageBridge.getAuthenticatedReadUrl(absPath)
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(mediaUrl.url, mediaUrl.headers)
                    val durationMs = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION
                    )?.toLongOrNull()
                    val frame = retriever.getFrameAtTime(
                        1_000_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    ) ?: retriever.frameAtTime ?: return@runCatching null
                    val scaled = scaleDown(frame, 480)
                    saveWebp(scaled, outFile)
                    if (scaled !== frame) scaled.recycle()
                    frame.recycle()
                    ExtractedThumbnail(outFile.absolutePath, durationMs)
                } finally {
                    retriever.release()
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
}
