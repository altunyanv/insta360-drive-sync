package com.insta360sync.auth

import android.content.Context
import android.net.Uri
import com.insta360sync.BuildConfig
import com.insta360sync.core.database.SyncPreferencesRepository
import com.insta360sync.core.drive.DriveAccessTokenProvider
import com.insta360sync.core.drive.GoogleDesktopOAuthCredentials
import com.insta360sync.core.drive.LoopbackGoogleOAuthClient
import com.insta360sync.core.drive.OAuthTokenSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Manages Google Drive OAuth 2.0 credentials and refreshable access tokens using
 * RFC 8252 loopback flow (compatible with any Google Cloud "Desktop app" OAuth client,
 * requiring zero SHA-1 matching and zero APK recompilation).
 */
class DriveAuthManager(
    private val context: Context,
    private val prefsRepo: SyncPreferencesRepository,
    private val oauthClient: LoopbackGoogleOAuthClient
) : DriveAccessTokenProvider {

    private val tokenMutex = Mutex()
    private val authPrefs by lazy {
        context.getSharedPreferences(AUTH_PREFS_NAME, Context.MODE_PRIVATE)
    }

    override fun isSignedIn(): Boolean {
        val access = authPrefs.getString(KEY_ACCESS_TOKEN, null)
        val refresh = authPrefs.getString(KEY_REFRESH_TOKEN, null)
        return !access.isNullOrBlank() || !refresh.isNullOrBlank()
    }

    suspend fun importClientSecretJson(uri: Uri): Result<GoogleDesktopOAuthCredentials> =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = context.contentResolver.openInputStream(uri)?.use { input ->
                    input.bufferedReader(Charsets.UTF_8).readText()
                } ?: throw IOException("Unable to read selected JSON file.")
                val creds = oauthClient.parseClientSecretJson(raw)
                prefsRepo.setOAuthCredentials(creds.clientId, creds.clientSecret)
                creds
            }
        }

    private val isAppForeground = kotlinx.coroutines.flow.MutableStateFlow(true)

    fun setAppForeground(foreground: Boolean) {
        isAppForeground.value = foreground
    }

    suspend fun signInViaBrowser(
        openBrowserUrl: suspend (authUrl: String) -> Unit
    ): Result<String> = runCatching {
        val settings = prefsRepo.getCurrentSettings()
        val creds = resolveCredentials(
            overrideId = settings.oauthClientIdOverride,
            overrideSecret = settings.oauthClientSecretOverride
        )
        val (tokens, email) = oauthClient.authorizeViaLoopback(
            credentials = creds,
            fullDriveScope = settings.fullDriveScope,
            waitForForeground = {
                // Wait up to 60s for the user/deep-link to return to our app so Android restores foreground DNS
                kotlinx.coroutines.withTimeoutOrNull(60_000L) {
                    isAppForeground.first { it }
                }
                kotlinx.coroutines.delay(350L)
            },
            openBrowserUrl = openBrowserUrl
        )
        saveTokens(tokens)
        val displayEmail = email ?: "Google Drive Account"
        prefsRepo.setDriveAccount(email = displayEmail)
        displayEmail
    }

    override suspend fun getValidAccessToken(): String = tokenMutex.withLock {
        val access = authPrefs.getString(KEY_ACCESS_TOKEN, null)
        val refresh = authPrefs.getString(KEY_REFRESH_TOKEN, null)
        val expiresAt = authPrefs.getLong(KEY_EXPIRES_AT, 0L)

        if (!access.isNullOrBlank() && System.currentTimeMillis() < expiresAt) {
            return@withLock access
        }

        if (refresh.isNullOrBlank()) {
            throw IOException("Google Drive session expired. Please reconnect in Settings.")
        }

        val settings = prefsRepo.getCurrentSettings()
        val creds = resolveCredentials(
            overrideId = settings.oauthClientIdOverride,
            overrideSecret = settings.oauthClientSecretOverride
        )
        val refreshed = oauthClient.refreshAccessToken(creds, refresh)
        saveTokens(refreshed)
        refreshed.accessToken
    }

    suspend fun signOut() {
        authPrefs.edit().clear().apply()
        prefsRepo.setDriveAccount(email = null)
    }

    private fun resolveCredentials(
        overrideId: String?,
        overrideSecret: String?
    ): GoogleDesktopOAuthCredentials {
        val clientId = overrideId?.takeIf { it.isNotBlank() } ?: BuildConfig.GOOGLE_OAUTH_CLIENT_ID
        val clientSecret = overrideSecret?.takeIf { it.isNotBlank() } ?: BuildConfig.GOOGLE_OAUTH_CLIENT_SECRET
        require(clientId.isNotBlank()) {
            "Import your Google Cloud Desktop client_secret.json or enter Client ID & Secret in Settings first."
        }
        return GoogleDesktopOAuthCredentials(
            clientId = clientId.trim(),
            clientSecret = clientSecret.trim()
        )
    }

    private fun saveTokens(tokens: OAuthTokenSet) {
        authPrefs.edit()
            .putString(KEY_ACCESS_TOKEN, tokens.accessToken)
            .apply {
                if (!tokens.refreshToken.isNullOrBlank()) {
                    putString(KEY_REFRESH_TOKEN, tokens.refreshToken)
                }
            }
            .putLong(KEY_EXPIRES_AT, tokens.expiresAtMs)
            .apply()
    }

    companion object {
        private const val AUTH_PREFS_NAME = "insta360_drive_loopback_auth"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_EXPIRES_AT = "expires_at_ms"
    }
}
