package com.insta360sync.core.drive

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class GoogleDriveClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: GoogleDriveClient

    private val fakeTokens = object : DriveAccessTokenProvider {
        override fun isSignedIn(): Boolean = true
        override suspend fun getValidAccessToken(): String = "test-access-token"
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val base = server.url("").toString().trimEnd('/')
        client = GoogleDriveClient(
            tokenProvider = fakeTokens,
            apiBaseUrl = base,
            uploadBaseUrl = base,
            chunkSizeBytes = 4 // tiny chunk size to exercise multi-chunk resumable protocol
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `resumable upload streams chunks and returns verified MD5 metadata`() = runTest {
        val sessionUrl = server.url("/upload-session-1").toString()
        val payload = "INSTA360X6DATA".toByteArray() // 14 bytes -> 4 chunks (4 + 4 + 4 + 2)

        // 1. Resumable session init
        server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", sessionUrl))
        // 2. Chunk 0-3
        server.enqueue(MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-3"))
        // 3. Chunk 4-7
        server.enqueue(MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-7"))
        // 4. Chunk 8-11
        server.enqueue(MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-11"))
        // 5. Final chunk 12-13
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "id": "drv-x6-01",
                  "name": "VID_20261227_143012_00_045.insv",
                  "size": "14",
                  "md5Checksum": "deadbeef1234",
                  "modifiedTime": "2026-12-27T14:30:12Z",
                  "trashed": false,
                  "appProperties": {
                    "insta360RelativePath": "Insta360OneR/galleryOriginal/VID_20261227_143012_00_045.insv"
                  }
                }
                """.trimIndent()
            )
        )

        var capturedSessionUri: String? = null
        val progressEvents = mutableListOf<Long>()

        val result = client.uploadFileResumable(
            fileName = "VID_20261227_143012_00_045.insv",
            relativePath = "Insta360OneR/galleryOriginal/VID_20261227_143012_00_045.insv",
            clipId = "clip-1",
            parentFolderId = "folder-1",
            totalBytes = payload.size.toLong(),
            originalModifiedMs = 123456L,
            existingSessionUri = null,
            openStreamAtOffset = { offset ->
                ByteArrayInputStream(payload, offset.toInt(), payload.size - offset.toInt())
            },
            onSessionCreated = { capturedSessionUri = it },
            onProgress = { uploaded, _ -> progressEvents.add(uploaded) }
        )

        assertEquals(sessionUrl, capturedSessionUri)
        assertEquals("drv-x6-01", result.remoteFile.driveFileId)
        assertEquals("deadbeef1234", result.remoteFile.md5Checksum)
        assertEquals(14L, result.remoteFile.sizeBytes)
        assertEquals(listOf(0L, 4L, 8L, 12L, 14L), progressEvents)
    }

    @Test
    fun `resumable upload probes existing session URI and resumes from exact offset`() = runTest {
        val sessionUrl = server.url("/upload-session-resumed").toString()
        val payload = "ABCDEFGH".toByteArray() // 8 bytes; assume 0..3 already uploaded

        // 1. Probe returns 308 Range: bytes=0-3
        server.enqueue(MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-3"))
        // 2. Remaining chunk 4-7 completes
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "id": "drv-resumed",
                  "name": "clip.insv",
                  "size": "8",
                  "md5Checksum": "cafebabe"
                }
                """.trimIndent()
            )
        )

        var streamStartOffset = -1L
        val result = client.uploadFileResumable(
            fileName = "clip.insv",
            relativePath = "Insta360OneR/galleryOriginal/clip.insv",
            clipId = "clip-2",
            parentFolderId = "folder-1",
            totalBytes = 8L,
            originalModifiedMs = 1L,
            existingSessionUri = sessionUrl,
            openStreamAtOffset = { offset ->
                streamStartOffset = offset
                ByteArrayInputStream(payload, offset.toInt(), payload.size - offset.toInt())
            },
            onSessionCreated = {},
            onProgress = { _, _ -> }
        )

        assertEquals(4L, streamStartOffset)
        assertEquals("drv-resumed", result.remoteFile.driveFileId)
        val probeReq = server.takeRequest()
        assertEquals("bytes */8", probeReq.getHeader("Content-Range"))
        val chunkReq = server.takeRequest()
        assertEquals("bytes 4-7/8", chunkReq.getHeader("Content-Range"))
        assertEquals("EFGH", chunkReq.body.readUtf8())
    }

    @Test
    fun `resumable download sends Range header and appends remaining bytes`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setBody("56789")
        )

        val out = ByteArrayOutputStream()
        out.write("01234".toByteArray())

        client.downloadFileResumable(
            driveFileId = "drv-dl-1",
            expectedTotalBytes = 10L,
            existingBytes = 5L,
            outputStream = out,
            onProgress = { _, _ -> }
        )

        val req = server.takeRequest()
        assertEquals("bytes=5-", req.getHeader("Range"))
        assertArrayEquals("0123456789".toByteArray(), out.toByteArray())
    }
}
