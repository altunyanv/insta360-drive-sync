package com.insta360sync.core.drive

interface DriveAccessTokenProvider {
    fun isSignedIn(): Boolean
    suspend fun getValidAccessToken(): String
}
