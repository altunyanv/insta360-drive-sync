package com.insta360sync.core.drive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class LoopbackGoogleOAuthClientTest {

    private lateinit var server: MockWebServer
    private lateinit var oauthClient: LoopbackGoogleOAuthClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        oauthClient = LoopbackGoogleOAuthClient(
            tokenEndpoint = server.url("/token").toString(),
            userInfoEndpoint = server.url("/userinfo").toString()
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `parses Google Cloud Desktop app client_secret json`() {
        val sampleJson = """
            {
              "installed": {
                "client_id": "123456-abc.apps.googleusercontent.com",
                "project_id": "insta360-sync",
                "client_secret": "GOCSPX-secretvalue"
              }
            }
        """.trimIndent()

        val creds = oauthClient.parseClientSecretJson(sampleJson)
        assertEquals("123456-abc.apps.googleusercontent.com", creds.clientId)
        assertEquals("GOCSPX-secretvalue", creds.clientSecret)
    }

    @Test
    fun `completes full loopback PKCE flow and exchanges code for tokens`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "access_token": "ya29.test-access",
                  "expires_in": 3600,
                  "refresh_token": "1//test-refresh",
                  "scope": "https://www.googleapis.com/auth/drive"
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"email": "creator@example.com"}"""
            )
        )

        val creds = GoogleDesktopOAuthCredentials("cid-1", "csec-1")
        val client = OkHttpClient()

        val (tokens, email) = oauthClient.authorizeViaLoopback(
            credentials = creds,
            fullDriveScope = true,
            timeoutMs = 15_000,
            openBrowserUrl = { authUrl ->
                // Simulate browser redirecting back to our 127.0.0.1 callback URL with code & state
                val query = URI(authUrl).rawQuery.split('&').associate { pair ->
                    val idx = pair.indexOf('=')
                    URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                        URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                }
                val redirectUri = query.getValue("redirect_uri")
                val state = query.getValue("state")
                assertTrue(redirectUri.startsWith("http://127.0.0.1:"))

                launch(Dispatchers.IO) {
                    val req = Request.Builder()
                        .url("$redirectUri?code=auth-code-999&state=$state")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        assertEquals(200, resp.code)
                    }
                }
            }
        )

        assertEquals("ya29.test-access", tokens.accessToken)
        assertEquals("1//test-refresh", tokens.refreshToken)
        assertEquals("creator@example.com", email)
    }

    @Test
    fun `extracts folder ID cleanly from full Google Drive folder URL`() {
        assertEquals(
            "1AbCdEfGhIjKlMnOpQrStUv",
            GoogleDriveClient.extractFolderIdFromInput(
                "https://drive.google.com/drive/folders/1AbCdEfGhIjKlMnOpQrStUv?usp=sharing"
            )
        )
        assertEquals(
            "1RawFolderId",
            GoogleDriveClient.extractFolderIdFromInput("  1RawFolderId  ")
        )
    }
}
