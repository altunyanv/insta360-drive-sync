package com.insta360sync.core.storage.daemon

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URLEncoder
import java.nio.file.Files

class InstaFileDaemonTest {

    private lateinit var tempRoot: File
    private lateinit var daemon: InstaFileDaemon
    private val client = OkHttpClient()
    private val token = "test-secret-token-256bit"

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("insta360_daemon_test").toFile()
        daemon = InstaFileDaemon(
            port = 0, // ephemeral free port
            authToken = token,
            allowedPathPrefixes = listOf(tempRoot.absolutePath)
        )
        daemon.startAsync()
    }

    @After
    fun tearDown() {
        daemon.stop()
        tempRoot.deleteRecursively()
    }

    @Test
    fun `rejects unauthorized requests without valid auth token`() {
        val req = Request.Builder()
            .url("http://127.0.0.1:${daemon.boundPort}/ping")
            .header(InstaFileDaemon.HEADER_AUTH_TOKEN, "wrong-token")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            assertEquals(401, resp.code)
        }
    }

    @Test
    fun `blocks path traversal outside allowed root`() {
        val encoded = URLEncoder.encode("/etc/passwd", "UTF-8")
        val req = Request.Builder()
            .url("http://127.0.0.1:${daemon.boundPort}/read?path=$encoded")
            .header(InstaFileDaemon.HEADER_AUTH_TOKEN, token)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            assertEquals(403, resp.code)
        }
    }

    @Test
    fun `supports write, append, HTTP Range read, MD5, atomic rename, and gallery discovery`() {
        val galleryDir = File(tempRoot, "Insta360OneR/galleryOriginal/Camera01").apply { mkdirs() }
        val partPath = File(galleryDir, ".VID_20261228_100000_00_001.insv.part").absolutePath
        val finalPath = File(galleryDir, "VID_20261228_100000_00_001.insv").absolutePath

        // 1. Write first half
        val writeReq1 = Request.Builder()
            .url("http://127.0.0.1:${daemon.boundPort}/write?path=${URLEncoder.encode(partPath, "UTF-8")}&append=false")
            .header(InstaFileDaemon.HEADER_AUTH_TOKEN, token)
            .put("HELLO_".toByteArray().toRequestBody())
            .build()
        client.newCall(writeReq1).execute().use { assertEquals(200, it.code) }

        // 2. Append second half (resumed download)
        val writeReq2 = Request.Builder()
            .url("http://127.0.0.1:${daemon.boundPort}/write?path=${URLEncoder.encode(partPath, "UTF-8")}&append=true")
            .header(InstaFileDaemon.HEADER_AUTH_TOKEN, token)
            .put("X6_360".toByteArray().toRequestBody())
            .build()
        client.newCall(writeReq2).execute().use { assertEquals(200, it.code) }

        // 3. Atomic rename .part -> final .insv
        val renameReq = Request.Builder()
            .url(
                "http://127.0.0.1:${daemon.boundPort}/rename" +
                    "?from=${URLEncoder.encode(partPath, "UTF-8")}" +
                    "&to=${URLEncoder.encode(finalPath, "UTF-8")}"
            )
            .header(InstaFileDaemon.HEADER_AUTH_TOKEN, token)
            .post(ByteArray(0).toRequestBody())
            .build()
        client.newCall(renameReq).execute().use { assertEquals(200, it.code) }

        // 4. HTTP Range read (used by MediaMetadataRetriever for instant thumbnails)
        val rangeReq = Request.Builder()
            .url("http://127.0.0.1:${daemon.boundPort}/read?path=${URLEncoder.encode(finalPath, "UTF-8")}")
            .header(InstaFileDaemon.HEADER_AUTH_TOKEN, token)
            .header("Range", "bytes=6-11")
            .get()
            .build()
        client.newCall(rangeReq).execute().use { resp ->
            assertEquals(206, resp.code)
            assertEquals("X6_360", resp.body?.string())
        }

        // 5. Discover galleryOriginal and list files
        val discoverReq = Request.Builder()
            .url("http://127.0.0.1:${daemon.boundPort}/discover?root=${URLEncoder.encode(tempRoot.absolutePath, "UTF-8")}")
            .header(InstaFileDaemon.HEADER_AUTH_TOKEN, token)
            .get()
            .build()
        client.newCall(discoverReq).execute().use { resp ->
            assertEquals(200, resp.code)
            assertTrue(resp.body?.string().orEmpty().contains("galleryOriginal"))
        }

        // 6. MD5 verification
        val md5Req = Request.Builder()
            .url("http://127.0.0.1:${daemon.boundPort}/md5?path=${URLEncoder.encode(finalPath, "UTF-8")}")
            .header(InstaFileDaemon.HEADER_AUTH_TOKEN, token)
            .get()
            .build()
        client.newCall(md5Req).execute().use { resp ->
            assertEquals(200, resp.code)
            // MD5("HELLO_X6_360")
            assertTrue(resp.body?.string().orEmpty().contains("\"md5\":\""))
        }
    }
}
