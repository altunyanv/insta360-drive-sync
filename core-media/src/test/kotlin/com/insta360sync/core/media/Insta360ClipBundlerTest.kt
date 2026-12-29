package com.insta360sync.core.media

import com.insta360sync.core.model.ClipFileRole
import com.insta360sync.core.model.LocalFileEntry
import com.insta360sync.core.model.MediaType
import com.insta360sync.core.model.RemoteFileEntry
import com.insta360sync.core.model.SyncState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Insta360ClipBundlerTest {

    @Test
    fun `bundles Insta360 X6 single INSV and LRV into one 360 video clip`() {
        val local = listOf(
            LocalFileEntry(
                absolutePath = "/storage/emulated/0/Android/data/com.arashivision.insta360akiko/files/Insta360OneR/galleryOriginal/Camera01/VID_20261220_143012_00_045.insv",
                relativePath = "Insta360OneR/galleryOriginal/Camera01/VID_20261220_143012_00_045.insv",
                fileName = "VID_20261220_143012_00_045.insv",
                sizeBytes = 4_200_000_000L,
                lastModifiedMs = 1_700_000_000_000L
            ),
            LocalFileEntry(
                absolutePath = "/storage/emulated/0/Android/data/com.arashivision.insta360akiko/files/Insta360OneR/galleryOriginal/Camera01/LRV_20261220_143012_01_045.lrv",
                relativePath = "Insta360OneR/galleryOriginal/Camera01/LRV_20261220_143012_01_045.lrv",
                fileName = "LRV_20261220_143012_01_045.lrv",
                sizeBytes = 120_000_000L,
                lastModifiedMs = 1_700_000_000_000L
            )
        )

        val clips = Insta360ClipBundler.bundle(localFiles = local, remoteFiles = emptyList())

        assertEquals(1, clips.size)
        val clip = clips.single()
        assertEquals(MediaType.VIDEO_360, clip.mediaType)
        assertEquals(SyncState.LOCAL_ONLY, clip.syncState)
        assertEquals(2, clip.files.size)
        assertEquals(4_320_000_000L, clip.totalSizeBytes)
        assertEquals(ClipFileRole.VIDEO_PRIMARY, clip.files[0].role)
        assertEquals(ClipFileRole.PREVIEW_LRV, clip.files[1].role)
        assertTrue(clip.canBackup)
        assertFalse(clip.canOffload)
    }

    @Test
    fun `bundles X6 FreeFrame PRO_VID and PRO_LRV and marks verified offloadable when MD5 matches`() {
        val vidRel = "Insta360OneR/galleryOriginal/PRO_VID_20261221_090000_00_012.mp4"
        val lrvRel = "Insta360OneR/galleryOriginal/PRO_LRV_20261221_090000_01_012.lrv"

        val local = listOf(
            LocalFileEntry("/abs/$vidRel", vidRel, "PRO_VID_20261221_090000_00_012.mp4", 900L, 1000L),
            LocalFileEntry("/abs/$lrvRel", lrvRel, "PRO_LRV_20261221_090000_01_012.lrv", 100L, 1000L)
        )
        val remote = listOf(
            RemoteFileEntry("drv-1", "PRO_VID_20261221_090000_00_012.mp4", vidRel, 900L, "aaa111", 2000L),
            RemoteFileEntry("drv-2", "PRO_LRV_20261221_090000_01_012.lrv", lrvRel, 100L, "bbb222", 2000L)
        )
        val existing = mapOf(
            vidRel to Insta360ClipBundler.ExistingFileState(vidRel, "aaa111", 900L, 1000L, "drv-1", "aaa111", 900L),
            lrvRel to Insta360ClipBundler.ExistingFileState(lrvRel, "bbb222", 100L, 1000L, "drv-2", "bbb222", 100L)
        )

        val clips = Insta360ClipBundler.bundle(local, remote, existing)

        assertEquals(1, clips.size)
        val clip = clips.single()
        assertEquals(MediaType.VIDEO_FREEFRAME, clip.mediaType)
        assertEquals(SyncState.SYNCED, clip.syncState)
        assertTrue(clip.canOffload)
    }

    @Test
    fun `bundles legacy X3 dual lens 00 and 10 INSV plus LRV together`() {
        val local = listOf(
            LocalFileEntry("/a/VID_20250101_120000_00_001.insv", "Insta360OneR/galleryOriginal/VID_20250101_120000_00_001.insv", "VID_20250101_120000_00_001.insv", 500L, 100L),
            LocalFileEntry("/a/VID_20250101_120000_10_001.insv", "Insta360OneR/galleryOriginal/VID_20250101_120000_10_001.insv", "VID_20250101_120000_10_001.insv", 500L, 100L),
            LocalFileEntry("/a/LRV_20250101_120000_01_001.lrv", "Insta360OneR/galleryOriginal/LRV_20250101_120000_01_001.lrv", "LRV_20250101_120000_01_001.lrv", 50L, 100L)
        )

        val clips = Insta360ClipBundler.bundle(local, emptyList())
        assertEquals(1, clips.size)
        assertEquals(3, clips.single().files.size)
        assertEquals(
            listOf(ClipFileRole.VIDEO_PRIMARY, ClipFileRole.VIDEO_SECONDARY_LENS, ClipFileRole.PREVIEW_LRV),
            clips.single().files.map { it.role }
        )
    }

    @Test
    fun `bundles 360 photo INSP and RAW DNG and detects CLOUD_ONLY when offloaded`() {
        val remote = listOf(
            RemoteFileEntry("drv-p1", "IMG_20261225_180000_00_007.insp", "Insta360OneR/galleryOriginal/IMG_20261225_180000_00_007.insp", 18_000_000L, "md5a", 5000L),
            RemoteFileEntry("drv-p2", "IMG_20261225_180000_00_007.dng", "Insta360OneR/galleryOriginal/IMG_20261225_180000_00_007.dng", 42_000_000L, "md5b", 5000L)
        )

        val clips = Insta360ClipBundler.bundle(emptyList(), remote)
        assertEquals(1, clips.size)
        val clip = clips.single()
        assertEquals(MediaType.PHOTO_360, clip.mediaType)
        assertEquals(SyncState.CLOUD_ONLY, clip.syncState)
        assertTrue(clip.canRestore)
        assertEquals(0L, clip.localSizeBytes)
        assertEquals(60_000_000L, clip.remoteSizeBytes)
    }

    @Test
    fun `blocks offload when only part of a clip is uploaded to Drive`() {
        val vidRel = "Insta360OneR/galleryOriginal/VID_20261226_101010_00_009.insv"
        val lrvRel = "Insta360OneR/galleryOriginal/LRV_20261226_101010_01_009.lrv"
        val local = listOf(
            LocalFileEntry("/a/$vidRel", vidRel, "VID_20261226_101010_00_009.insv", 1000L, 100L),
            LocalFileEntry("/a/$lrvRel", lrvRel, "LRV_20261226_101010_01_009.lrv", 100L, 100L)
        )
        // Only LRV is uploaded; primary INSV is missing from Drive!
        val remote = listOf(
            RemoteFileEntry("drv-lrv", "LRV_20261226_101010_01_009.lrv", lrvRel, 100L, "md5lrv", 200L)
        )

        val clips = Insta360ClipBundler.bundle(local, remote)
        val clip = clips.single()
        assertEquals(SyncState.LOCAL_ONLY, clip.syncState)
        assertFalse(clip.canOffload)
    }

    @Test
    fun `bundles X6 INSV in Camera01 and LRV in sibling LRV folder into single clip`() {
        val local = listOf(
            LocalFileEntry(
                absolutePath = "/storage/emulated/0/Android/data/com.arashivision.insta360akiko/files/Insta360OneR/galleryOriginal/Camera01/VID_20261227_133231_00_045.insv",
                relativePath = "Insta360OneR/galleryOriginal/Camera01/VID_20261227_133231_00_045.insv",
                fileName = "VID_20261227_133231_00_045.insv",
                sizeBytes = 2_220_000_000L,
                lastModifiedMs = 1_700_000_000_000L
            ),
            LocalFileEntry(
                absolutePath = "/storage/emulated/0/Android/data/com.arashivision.insta360akiko/files/Insta360OneR/galleryOriginal/LRV/LRV_20261227_133231_01_045.lrv",
                relativePath = "Insta360OneR/galleryOriginal/LRV/LRV_20261227_133231_01_045.lrv",
                fileName = "LRV_20261227_133231_01_045.lrv",
                sizeBytes = 179_700_000L,
                lastModifiedMs = 1_700_000_000_000L
            )
        )

        val clips = Insta360ClipBundler.bundle(local, emptyList())
        assertEquals(1, clips.size)
        assertEquals(2, clips.single().files.size)
        assertEquals(2_399_700_000L, clips.single().totalSizeBytes)
        assertEquals(
            "Insta360OneR/galleryOriginal/Camera01/VID_20261227_133231_00_045.insv",
            clips.single().files[0].relativePath
        )
        assertEquals(
            "Insta360OneR/galleryOriginal/LRV/LRV_20261227_133231_01_045.lrv",
            clips.single().files[1].relativePath
        )
    }

    @Test
    fun `allows verify-and-offload when SYNCED clip was found on Drive without cached local MD5`() {
        val vidRel = "Insta360OneR/galleryOriginal/Camera01/VID_20261031_145113_00_010.insv"
        val lrvRel = "Insta360OneR/galleryOriginal/LRV/LRV_20261031_145113_01_010.lrv"
        val local = listOf(
            LocalFileEntry("/abs/$vidRel", vidRel, "VID_20261031_145113_00_010.insv", 4_400_000_000L, 1000L),
            LocalFileEntry("/abs/$lrvRel", lrvRel, "LRV_20261031_145113_01_010.lrv", 180_000_000L, 1000L)
        )
        val remote = listOf(
            RemoteFileEntry("drv-1", "VID_20261031_145113_00_010.insv", vidRel, 4_400_000_000L, "deadbeef111", 2000L),
            RemoteFileEntry("drv-2", "LRV_20261031_145113_01_010.lrv", lrvRel, 180_000_000L, "deadbeef222", 2000L)
        )

        // No existing localMd5 cached in Room (e.g. interrupted right after Drive finished, or after Scan)
        val clips = Insta360ClipBundler.bundle(local, remote, existingByPath = emptyMap())
        val clip = clips.single()

        assertEquals(SyncState.SYNCED, clip.syncState)
        assertTrue(clip.canOffload)
        assertFalse(clip.files.all { it.isVerifiedOnDrive })
    }
}
