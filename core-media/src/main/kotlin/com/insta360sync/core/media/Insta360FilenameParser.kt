package com.insta360sync.core.media

import com.insta360sync.core.model.ClipFileRole
import com.insta360sync.core.model.MediaType
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class ParsedInstaFile(
    val groupKey: String,
    val displayName: String,
    val captureTimeMs: Long?,
    val role: ClipFileRole,
    val suggestedMediaType: MediaType,
    val isPreviewProxy: Boolean
)

/**
 * Parses Insta360 X6, X5, X4, X3, X2, Ace, and GO media filenames into deterministic clip bundles.
 *
 * Examples supported:
 * - X6 / X5 / X4 360° video (single dual-lens INSV + LRV):
 *     VID_20261227_143012_00_045.insv + LRV_20261227_143012_01_045.lrv
 * - X6 FreeFrame video:
 *     PRO_VID_20261227_143012_00_045.mp4 + PRO_LRV_20261227_143012_01_045.lrv
 * - X3 / X2 dual-file 360° video:
 *     VID_20261227_143012_00_045.insv + VID_20261227_143012_10_045.insv + LRV_20261227_143012_01_045.lrv
 * - 360° / RAW photo pairs:
 *     IMG_20261227_143500_00_046.insp + IMG_20261227_143500_00_046.dng
 */
object Insta360FilenameParser {

    // Matches standard Insta360 naming:
    // (PRO_VID|PRO_LRV|VID|LRV|IMG|TIMELAPSE|HDR)_YYYYMMDD_HHMMSS_<streamCode>_<seq>[_extra].<ext>
    private val STANDARD_REGEX = Regex(
        pattern = "^(PRO_VID|PRO_LRV|VID|LRV|IMG)_(\\d{8})_(\\d{6})_(\\d{2})_(\\d+)(?:_.*)?\\.([a-zA-Z0-9]+)$",
        option = RegexOption.IGNORE_CASE
    )

    private val DATE_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    fun parse(fileName: String, relativePath: String): ParsedInstaFile {
        val groupRoot = extractGalleryGroupRoot(relativePath)
        val match = STANDARD_REGEX.matchEntire(fileName)

        if (match != null) {
            val prefix = match.groupValues[1].uppercase()
            val datePart = match.groupValues[2]
            val timePart = match.groupValues[3]
            val streamCode = match.groupValues[4]
            val seq = match.groupValues[5]
            val ext = match.groupValues[6].lowercase()

            val captureTimeMs = parseCaptureTime(datePart, timePart)
            val isFreeFrame = prefix.startsWith("PRO_")
            val groupPrefix = when {
                prefix == "IMG" -> "IMG"
                isFreeFrame -> "PRO"
                else -> "VID"
            }

            val role = classifyRole(prefix, streamCode, ext)
            val mediaType = classifyMediaType(prefix, ext)
            val groupKey = "$groupRoot::$groupPrefix:${datePart}_${timePart}_$seq"
            val displayName = "${groupPrefix}_${datePart}_${timePart}_$seq"

            return ParsedInstaFile(
                groupKey = groupKey,
                displayName = displayName,
                captureTimeMs = captureTimeMs,
                role = role,
                suggestedMediaType = mediaType,
                isPreviewProxy = role == ClipFileRole.PREVIEW_LRV
            )
        }

        // Fallback for unrecognized filenames: group by basename (without extension) inside group root
        val baseName = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val role = when (ext) {
            "insv" -> ClipFileRole.VIDEO_PRIMARY
            "lrv" -> ClipFileRole.PREVIEW_LRV
            "insp", "jpg", "jpeg" -> ClipFileRole.PHOTO_PRIMARY
            "dng" -> ClipFileRole.PHOTO_RAW
            "mp4", "mov" -> ClipFileRole.VIDEO_PRIMARY
            else -> ClipFileRole.OTHER
        }
        val mediaType = when (ext) {
            "insv", "lrv" -> MediaType.VIDEO_360
            "mp4", "mov" -> MediaType.VIDEO_FLAT
            "insp" -> MediaType.PHOTO_360
            "dng", "jpg", "jpeg" -> MediaType.PHOTO_FLAT
            else -> MediaType.OTHER
        }

        return ParsedInstaFile(
            groupKey = "$groupRoot::RAW:$baseName",
            displayName = baseName,
            captureTimeMs = null,
            role = role,
            suggestedMediaType = mediaType,
            isPreviewProxy = role == ClipFileRole.PREVIEW_LRV
        )
    }

    fun extractParentDir(relativePath: String): String {
        val normalized = relativePath.replace('\\', '/').trimStart('/')
        return normalized.substringBeforeLast('/', "")
    }

    /**
     * Insta360 stores high-res .insv files under `.../galleryOriginal/Camera01/` (or `.../X6/Camera01/`)
     * and low-res .lrv proxies in a sibling `.../galleryOriginal/LRV/` (or `.../X6/LRV/`) folder.
     * Strip these media-type leaf folders when forming the logical clip grouping key so the .insv
     * and .lrv bundle together into one clip, while each ClipFile still retains its exact relativePath.
     */
    fun extractGalleryGroupRoot(relativePath: String): String {
        val parent = extractParentDir(relativePath)
        if (parent.isBlank()) return ""
        val segments = parent.split('/').filter { it.isNotBlank() }.toMutableList()
        while (segments.isNotEmpty()) {
            val last = segments.last()
            val isMediaSubfolder = last.equals("LRV", ignoreCase = true) ||
                last.equals("DCIM", ignoreCase = true) ||
                last.matches(Regex("^Camera\\d+$", RegexOption.IGNORE_CASE))
            if (isMediaSubfolder) {
                segments.removeAt(segments.lastIndex)
            } else {
                break
            }
        }
        return segments.joinToString("/")
    }

    private fun classifyRole(prefix: String, streamCode: String, ext: String): ClipFileRole {
        if (prefix == "LRV" || prefix == "PRO_LRV" || ext == "lrv") {
            return ClipFileRole.PREVIEW_LRV
        }
        if (prefix == "IMG") {
            return when (ext) {
                "dng" -> ClipFileRole.PHOTO_RAW
                else -> ClipFileRole.PHOTO_PRIMARY
            }
        }
        // Video stream code: "10" is second lens on legacy X3/X2; "00" (or "10" if single) on X6/X5/X4
        // Stream code second digit "1" indicates low-res stream (e.g. 01, 11)
        if (streamCode.length == 2 && streamCode[1] == '1') {
            return ClipFileRole.PREVIEW_LRV
        }
        if (streamCode == "10") {
            return ClipFileRole.VIDEO_SECONDARY_LENS
        }
        return ClipFileRole.VIDEO_PRIMARY
    }

    private fun classifyMediaType(prefix: String, ext: String): MediaType {
        return when {
            prefix == "PRO_VID" || prefix == "PRO_LRV" -> MediaType.VIDEO_FREEFRAME
            prefix == "IMG" && ext == "insp" -> MediaType.PHOTO_360
            prefix == "IMG" -> MediaType.PHOTO_FLAT
            ext == "insv" || ext == "lrv" -> MediaType.VIDEO_360
            ext == "mp4" || ext == "mov" -> MediaType.VIDEO_FLAT
            else -> MediaType.OTHER
        }
    }

    private fun parseCaptureTime(datePart: String, timePart: String): Long? {
        return try {
            val ldt = LocalDateTime.parse("$datePart$timePart", DATE_TIME_FMT)
            ldt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        } catch (_: Throwable) {
            null
        }
    }
}
