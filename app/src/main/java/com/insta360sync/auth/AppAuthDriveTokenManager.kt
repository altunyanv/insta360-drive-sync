package com.insta360sync.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.insta360sync.BuildConfig
import com.insta360sync.core.database.SyncPreferencesRepository
import com.insta360sync.core.drive.DriveAccessTokenProvider
import com.insta360sync.core.drive.GoogleDriveClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * OAuth 2.0 PKCE manager for Google Drive using AppAuth-Android.
 * Requests only the narrow `drive.file` scope so personal/open-source APK builds
 * do not require full-Drive CASA verification.
 */
class AppAuthDriveTokenManager(
    private val context: Context,
    private val prefsRepo: SyncPreferencesRepository,
    private val httpClient: OkHttpClient
) : DriveAccessTokenProvider {

    private val authPrefs by lazy {
        context.getSharedPreferences(AUTH_PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val serviceConfig = AuthorizationServiceConfiguration(
        Uri.parse("https://accounts.google.com/o/oauth2/v2/auth"),
        Uri.parse("https://oauth2.googleapis.com/token")
    )

    @Volatile
    private var cachedAuthState: AuthState? = loadAuthState()

    override fun isSignedIn(): Boolean {
        val state = cachedAuthState ?: loadAuthState()
        return state?.isAuthorized == true
    }

    suspend fun resolveClientId(): String {
        val override = prefsRepo.getCurrentSettings().oauthClientIdOverride
        return override?.takeIf { it.isNotBlank() } ?: BuildConfig.GOOGLE_OAUTH_CLIENT_ID
    }

    suspend fun createSignInIntent(): Intent {
        val clientId = resolveClientId()
        require(clientId.isNotBlank()) {
            "Configure your Google OAuth Android Client ID in Settings or oauth.properties first."
        }
        val redirectUri = Uri.parse("${BuildConfig.GOOGLE_OAUTH_REDIRECT_SCHEME}:/oauth2redirect")
        val authRequest = AuthorizationRequest.Builder(
            serviceConfig,
            clientId,
            ResponseTypeValues.CODE,
            redirectUri
        )
            .setScopes(GoogleDriveClient.DRIVE_FILE_SCOPE, "openid", "email")
            .build()

        val authService = AuthorizationService(context)
        return authService.getAuthorizationRequestIntent(authRequest)
    }

    suspend fun handleAuthResult(intent: Intent?): Result<String> = withContext(Dispatchers.IO) {
        if (intent == null) {
            return@withContext Result.failure(IllegalStateException("Sign-in canceled."))
        }
        val response = AuthorizationResponse.fromIntent(intent)
        val ex = AuthorizationException.fromIntent(intent)
        if (response == null) {
            return@withContext Result.failure(ex ?: IllegalStateException("Google sign-in failed."))
        }

        val state = AuthState(response, ex)
        val authService = AuthorizationService(context)
        try {
            val tokenResponse = suspendCancellableCoroutine { cont ->
                authService.performTokenRequest(response.createTokenExchangeRequest()) { resp, tokenEx ->
                    if (resp != null) {
                        cont.resume(resp)
                    } else {
                        cont.resumeWithException(tokenEx ?: IOException("Token exchange failed"))
                    }
                }
            }
            state.update(tokenResponse, null)
            saveAuthState(state)

            val accessToken = state.accessToken.orEmpty()
            val email = fetchUserEmail(accessToken) ?: "Google Drive Account"
            prefsRepo.setDriveAccount(email = email)
            Result.success(email)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            authService.dispose()
        }
    }

    override suspend fun getValidAccessToken(): String = withContext(Dispatchers.IO) {
        val state = cachedAuthState ?: loadAuthState()
            ?: throw IOException("Not signed in to Google Drive.")
        if (!state.isAuthorized) {
            throw IOException("Google Drive authorization expired. Please sign in again.")
        }

        val authService = AuthorizationService(context)
        try {
            val freshToken = suspendCancellableCoroutine<String> { cont ->
                state.performActionWithFreshTokens(authService) { accessToken, _, ex ->
                    if (!accessToken.isNullOrBlank()) {
                        cont.resume(accessToken)
                    } else {
                        cont.resumeWithException(ex ?: IOException("Failed to refresh Google Drive token."))
                    }
                }
            }
            saveAuthState(state)
            freshToken
        } finally {
            authService.dispose()
        }
    }

    suspend fun signOut() {
        cachedAuthState = null
        authPrefs.edit().remove(KEY_AUTH_STATE_JSON).apply()
        prefsRepo.setDriveAccount(email = null)
    }

    private fun fetchUserEmail(accessToken: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url("https://www.googleapis.com/oauth2/v3/userinfo")
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                JSONObject(resp.body?.string().orEmpty()).optString("email").takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    private fun saveAuthState(state: AuthState) {
        cachedAuthState = state
        authPrefs.edit().putString(KEY_AUTH_STATE_JSON, state.jsonSerializeString()).apply()
    }

    private fun loadAuthState(): AuthState? {
        val raw = authPrefs.getString(KEY_AUTH_STATE_JSON, null) ?: return null
        return runCatching { AuthState.jsonDeserialize(raw) }.getOrNull()
    }

    companion object {
        private const val AUTH_PREFS_NAME = "insta360_drive_auth"
        private const val KEY_AUTH_STATE_JSON = "auth_state_json"
    }
}
