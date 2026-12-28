package com.insta360sync.core.drive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

@Serializable
data class GoogleDesktopOAuthCredentials(
    val clientId: String,
    val clientSecret: String
)

@Serializable
data class OAuthTokenSet(
    val accessToken: String,
    val refreshToken: String?,
    val expiresAtMs: Long,
    val scope: String = ""
)

@Serializable
private data class GoogleClientSecretWrapper(
    val installed: InstalledCredentialsDto? = null,
    val web: InstalledCredentialsDto? = null
)

@Serializable
private data class InstalledCredentialsDto(
    val client_id: String,
    val client_secret: String = ""
)

@Serializable
private data class GoogleTokenResponseDto(
    val access_token: String,
    val expires_in: Long = 3600L,
    val refresh_token: String? = null,
    val scope: String = ""
)

/**
 * Pure-Kotlin RFC 8252 Loopback OAuth 2.0 PKCE client for Google Cloud "Desktop app" credentials.
 *
 * Why Loopback Desktop OAuth:
 * - Works in ANY pre-built sideloaded APK with ZERO SHA-1 certificate matching and ZERO recompilation.
 * - Explicitly supported by Google OAuth 2.0 for "Desktop app" client types.
 * - Supports importing Google's downloaded `client_secret_*.json` directly in Settings.
 */
class LoopbackGoogleOAuthClient(
    private val httpClient: OkHttpClient = GoogleDriveClient.defaultHttpClient(),
    private val tokenEndpoint: String = DEFAULT_TOKEN_ENDPOINT,
    private val userInfoEndpoint: String = DEFAULT_USERINFO_ENDPOINT
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseClientSecretJson(rawJson: String): GoogleDesktopOAuthCredentials {
        val wrapper = json.decodeFromString<GoogleClientSecretWrapper>(rawJson)
        val creds = wrapper.installed ?: wrapper.web
            ?: throw IllegalArgumentException("Invalid Google OAuth JSON: expected an 'installed' Desktop app client file.")
        require(creds.client_id.isNotBlank()) { "OAuth JSON is missing client_id." }
        return GoogleDesktopOAuthCredentials(
            clientId = creds.client_id.trim(),
            clientSecret = creds.client_secret.trim()
        )
    }

    /**
     * Starts an ephemeral local HTTP listener on 127.0.0.1, returns the Google consent URL
     * to open in Chrome/Custom Tabs, and awaits the OAuth redirect code.
     */
    suspend fun authorizeViaLoopback(
        credentials: GoogleDesktopOAuthCredentials,
        fullDriveScope: Boolean,
        timeoutMs: Int = 180_000,
        waitForForeground: suspend () -> Unit = {},
        openBrowserUrl: suspend (authUrl: String) -> Unit
    ): Pair<OAuthTokenSet, String?> = withContext(Dispatchers.IO) {
        val codeVerifier = generateCodeVerifier()
        val codeChallenge = computeS256Challenge(codeVerifier)
        val state = generateCodeVerifier().take(24)
        val scope = if (fullDriveScope) {
            "${GoogleDriveClient.DRIVE_FULL_SCOPE} openid email"
        } else {
            "${GoogleDriveClient.DRIVE_FILE_SCOPE} openid email"
        }

        val (authCode, redirectUri) = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = timeoutMs
            val port = server.localPort
            val uri = "http://127.0.0.1:$port/callback"

            val authUrl = buildAuthUrl(
                clientId = credentials.clientId,
                redirectUri = uri,
                scope = scope,
                state = state,
                codeChallenge = codeChallenge
            )

            openBrowserUrl(authUrl)

            val code = acceptRedirectCode(server, expectedState = state)
            code to uri
        }

        // Wait until Android brings our app back to the foreground so background DNS restrictions don't block oauth2.googleapis.com
        waitForForeground()

        val tokens = exchangeCodeForTokensWithRetry(
            credentials = credentials,
            authCode = authCode,
            redirectUri = redirectUri,
            codeVerifier = codeVerifier
        )
        val email = fetchUserEmail(tokens.accessToken)
        tokens to email
    }

    suspend fun refreshAccessToken(
        credentials: GoogleDesktopOAuthCredentials,
        refreshToken: String
    ): OAuthTokenSet = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("client_id", credentials.clientId)
            .apply {
                if (credentials.clientSecret.isNotBlank()) {
                    add("client_secret", credentials.clientSecret)
                }
            }
            .add("refresh_token", refreshToken)
            .add("grant_type", "refresh_token")
            .build()

        val request = Request.Builder()
            .url(tokenEndpoint)
            .post(form)
            .build()

        httpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("Failed to refresh Google token (${resp.code}): $body")
            }
            val parsed = json.decodeFromString<GoogleTokenResponseDto>(body)
            OAuthTokenSet(
                accessToken = parsed.access_token,
                refreshToken = parsed.refresh_token ?: refreshToken,
                expiresAtMs = System.currentTimeMillis() + (parsed.expires_in * 1000L) - 60_000L,
                scope = parsed.scope
            )
        }
    }

    private suspend fun exchangeCodeForTokensWithRetry(
        credentials: GoogleDesktopOAuthCredentials,
        authCode: String,
        redirectUri: String,
        codeVerifier: String
    ): OAuthTokenSet {
        var lastError: Throwable? = null
        val delays = listOf(800L, 1_500L, 2_500L)
        for (attempt in 0..delays.size) {
            try {
                return exchangeCodeForTokens(credentials, authCode, redirectUri, codeVerifier)
            } catch (t: java.net.UnknownHostException) {
                lastError = t
                if (attempt < delays.size) {
                    kotlinx.coroutines.delay(delays[attempt])
                }
            } catch (t: IOException) {
                lastError = t
                if (attempt < delays.size) {
                    kotlinx.coroutines.delay(delays[attempt])
                } else {
                    throw t
                }
            }
        }
        throw lastError ?: IOException("Token exchange failed")
    }

    internal suspend fun exchangeCodeForTokens(
        credentials: GoogleDesktopOAuthCredentials,
        authCode: String,
        redirectUri: String,
        codeVerifier: String
    ): OAuthTokenSet = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("client_id", credentials.clientId)
            .apply {
                if (credentials.clientSecret.isNotBlank()) {
                    add("client_secret", credentials.clientSecret)
                }
            }
            .add("code", authCode)
            .add("code_verifier", codeVerifier)
            .add("redirect_uri", redirectUri)
            .add("grant_type", "authorization_code")
            .build()

        val request = Request.Builder()
            .url(tokenEndpoint)
            .post(form)
            .build()

        httpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("Google token exchange failed (${resp.code}): $body")
            }
            val parsed = json.decodeFromString<GoogleTokenResponseDto>(body)
            OAuthTokenSet(
                accessToken = parsed.access_token,
                refreshToken = parsed.refresh_token,
                expiresAtMs = System.currentTimeMillis() + (parsed.expires_in * 1000L) - 60_000L,
                scope = parsed.scope
            )
        }
    }

    private fun acceptRedirectCode(server: ServerSocket, expectedState: String): String {
        while (true) {
            val socket = server.accept()
            var receivedCode: String? = null
            socket.use { client ->
                val reader = client.getInputStream().bufferedReader(Charsets.UTF_8)
                val requestLine = reader.readLine() ?: return@use
                // Consume remaining headers
                while (true) {
                    val line = reader.readLine()
                    if (line.isNullOrEmpty()) break
                }

                val parts = requestLine.split(' ')
                if (parts.size < 2 || !parts[1].startsWith("/callback")) {
                    writeHtmlResponse(client, 404, "Not Found", "Waiting for OAuth callback...", includeReturnButton = false)
                    return@use
                }

                val queryParams = parseQueryParams(URI("http://127.0.0.1${parts[1]}").rawQuery.orEmpty())
                val error = queryParams["error"]
                if (!error.isNullOrBlank()) {
                    writeHtmlResponse(
                        client,
                        400,
                        "Sign-In Canceled",
                        "Google Drive sign-in returned an error ($error). You can return to Insta360 Drive Sync.",
                        includeReturnButton = true
                    )
                    throw IOException("Google sign-in denied: $error")
                }

                val returnedState = queryParams["state"]
                val code = queryParams["code"]
                if (returnedState != expectedState || code.isNullOrBlank()) {
                    writeHtmlResponse(
                        client,
                        400,
                        "Invalid OAuth Response",
                        "State validation failed. Please retry from Insta360 Drive Sync.",
                        includeReturnButton = true
                    )
                    throw IOException("OAuth state mismatch or missing authorization code.")
                }

                writeHtmlResponse(
                    client,
                    200,
                    "Google Drive Authorized",
                    "Tap the button below to return to Insta360 Drive Sync and finish connecting.",
                    includeReturnButton = true
                )
                receivedCode = code
            }
            if (receivedCode != null) return receivedCode!!
        }
    }

    private fun writeHtmlResponse(
        socket: java.net.Socket,
        statusCode: Int,
        title: String,
        message: String,
        includeReturnButton: Boolean
    ) {
        val returnBlock = if (includeReturnButton) {
            """
                <a href="insta360sync://oauth-done" style="display:inline-block;margin-top:16px;padding:12px 24px;background:#FFC107;color:#1A1400;text-decoration:none;font-weight:700;border-radius:10px;">Return to Insta360 Drive Sync</a>
                <script>setTimeout(function(){ window.location.href = "insta360sync://oauth-done"; }, 250);</script>
            """.trimIndent()
        } else {
            ""
        }
        val html = """
            <!doctype html>
            <html>
            <head><meta name="viewport" content="width=device-width,initial-scale=1"><title>$title</title></head>
            <body style="font-family:sans-serif;background:#0D1117;color:#F0F6FC;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;padding:24px;text-align:center;">
              <div style="max-width:420px;background:#161B22;padding:28px;border-radius:16px;border:1px solid #30363D;">
                <h2 style="color:#FFC107;margin-top:0;">$title</h2>
                <p style="line-height:1.5;color:#C9D1D9;">$message</p>
                $returnBlock
              </div>
            </body>
            </html>
        """.trimIndent()
        val bytes = html.toByteArray(Charsets.UTF_8)
        val statusText = if (statusCode == 200) "OK" else "Bad Request"
        val headers = "HTTP/1.1 $statusCode $statusText\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun fetchUserEmail(accessToken: String): String? {
        return runCatching {
            val request = Request.Builder()
                .url(userInfoEndpoint)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                val match = Regex("\"email\"\\s*:\\s*\"([^\"]+)\"").find(body)
                match?.groupValues?.get(1)
            }
        }.getOrNull()
    }

    internal fun buildAuthUrl(
        clientId: String,
        redirectUri: String,
        scope: String,
        state: String,
        codeChallenge: String
    ): String {
        fun enc(v: String) = URLEncoder.encode(v, Charsets.UTF_8.name())
        return "https://accounts.google.com/o/oauth2/v2/auth" +
            "?client_id=${enc(clientId)}" +
            "&redirect_uri=${enc(redirectUri)}" +
            "&response_type=code" +
            "&scope=${enc(scope)}" +
            "&access_type=offline" +
            "&prompt=consent" +
            "&state=${enc(state)}" +
            "&code_challenge=${enc(codeChallenge)}" +
            "&code_challenge_method=S256"
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) return@mapNotNull null
            val k = URLDecoder.decode(pair.substring(0, eq), Charsets.UTF_8.name())
            val v = URLDecoder.decode(pair.substring(eq + 1), Charsets.UTF_8.name())
            k to v
        }.toMap()
    }

    private fun generateCodeVerifier(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun computeS256Challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    companion object {
        const val DEFAULT_TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val DEFAULT_USERINFO_ENDPOINT = "https://www.googleapis.com/oauth2/v3/userinfo"
    }
}
