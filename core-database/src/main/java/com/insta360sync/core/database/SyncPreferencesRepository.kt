package com.insta360sync.core.database

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.syncPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "insta360_sync_preferences"
)

data class SyncSettings(
    val driveAccountEmail: String? = null,
    val driveRootFolderId: String? = null,
    val driveRootFolderName: String = "Insta360 Gallery Sync",
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val autoBackupEnabled: Boolean = false,
    /** Read-only Safe Mode is ON by default in V1 so no local Insta360 files can be deleted accidentally. */
    val safeModeReadOnly: Boolean = true,
    /** Full Drive scope lets the user browse and pick any existing folder in Google Drive. */
    val fullDriveScope: Boolean = true,
    /** When false (default), clips upload directly into the designated Drive folder while preserving exact restore path in metadata. */
    val preserveSubfoldersOnDrive: Boolean = false,
    val customGalleryPath: String? = null,
    val oauthClientIdOverride: String? = null,
    val oauthClientSecretOverride: String? = null
)

class SyncPreferencesRepository(private val context: Context) {

    val settingsFlow: Flow<SyncSettings> = context.syncPrefsDataStore.data.map { prefs ->
        SyncSettings(
            driveAccountEmail = prefs[KEY_DRIVE_EMAIL],
            driveRootFolderId = prefs[KEY_DRIVE_ROOT_FOLDER_ID],
            driveRootFolderName = prefs[KEY_DRIVE_ROOT_FOLDER_NAME] ?: DEFAULT_DRIVE_FOLDER_NAME,
            wifiOnly = prefs[KEY_WIFI_ONLY] ?: true,
            chargingOnly = prefs[KEY_CHARGING_ONLY] ?: false,
            autoBackupEnabled = prefs[KEY_AUTO_BACKUP] ?: false,
            safeModeReadOnly = prefs[KEY_SAFE_MODE_READ_ONLY] ?: true,
            fullDriveScope = prefs[KEY_FULL_DRIVE_SCOPE] ?: true,
            preserveSubfoldersOnDrive = prefs[KEY_PRESERVE_SUBFOLDERS] ?: false,
            customGalleryPath = prefs[KEY_CUSTOM_GALLERY_PATH],
            oauthClientIdOverride = prefs[KEY_OAUTH_CLIENT_ID],
            oauthClientSecretOverride = prefs[KEY_OAUTH_CLIENT_SECRET]
        )
    }

    suspend fun getCurrentSettings(): SyncSettings = settingsFlow.first()

    suspend fun setDriveAccount(email: String?, rootFolderId: String? = null) {
        context.syncPrefsDataStore.edit { prefs ->
            if (email == null) {
                prefs.remove(KEY_DRIVE_EMAIL)
                prefs.remove(KEY_DRIVE_ROOT_FOLDER_ID)
            } else {
                prefs[KEY_DRIVE_EMAIL] = email
                if (rootFolderId != null) {
                    prefs[KEY_DRIVE_ROOT_FOLDER_ID] = rootFolderId
                }
            }
        }
    }

    suspend fun setDriveRootFolder(folderId: String, folderName: String) {
        context.syncPrefsDataStore.edit { prefs ->
            prefs[KEY_DRIVE_ROOT_FOLDER_ID] = folderId
            prefs[KEY_DRIVE_ROOT_FOLDER_NAME] = folderName
        }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        context.syncPrefsDataStore.edit { it[KEY_WIFI_ONLY] = enabled }
    }

    suspend fun setChargingOnly(enabled: Boolean) {
        context.syncPrefsDataStore.edit { it[KEY_CHARGING_ONLY] = enabled }
    }

    suspend fun setAutoBackupEnabled(enabled: Boolean) {
        context.syncPrefsDataStore.edit { it[KEY_AUTO_BACKUP] = enabled }
    }

    suspend fun setSafeModeReadOnly(enabled: Boolean) {
        context.syncPrefsDataStore.edit { it[KEY_SAFE_MODE_READ_ONLY] = enabled }
    }

    suspend fun setFullDriveScope(enabled: Boolean) {
        context.syncPrefsDataStore.edit { it[KEY_FULL_DRIVE_SCOPE] = enabled }
    }

    suspend fun setPreserveSubfoldersOnDrive(enabled: Boolean) {
        context.syncPrefsDataStore.edit { it[KEY_PRESERVE_SUBFOLDERS] = enabled }
    }

    suspend fun setCustomGalleryPath(path: String?) {
        context.syncPrefsDataStore.edit { prefs ->
            if (path.isNullOrBlank()) {
                prefs.remove(KEY_CUSTOM_GALLERY_PATH)
            } else {
                prefs[KEY_CUSTOM_GALLERY_PATH] = path.trim()
            }
        }
    }

    suspend fun setOAuthCredentials(clientId: String?, clientSecret: String?) {
        context.syncPrefsDataStore.edit { prefs ->
            if (clientId.isNullOrBlank()) {
                prefs.remove(KEY_OAUTH_CLIENT_ID)
            } else {
                prefs[KEY_OAUTH_CLIENT_ID] = clientId.trim()
            }
            if (clientSecret.isNullOrBlank()) {
                prefs.remove(KEY_OAUTH_CLIENT_SECRET)
            } else {
                prefs[KEY_OAUTH_CLIENT_SECRET] = clientSecret.trim()
            }
        }
    }

    companion object {
        const val DEFAULT_DRIVE_FOLDER_NAME = "Insta360 Gallery Sync"

        private val KEY_DRIVE_EMAIL = stringPreferencesKey("drive_account_email")
        private val KEY_DRIVE_ROOT_FOLDER_ID = stringPreferencesKey("drive_root_folder_id")
        private val KEY_DRIVE_ROOT_FOLDER_NAME = stringPreferencesKey("drive_root_folder_name")
        private val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only")
        private val KEY_CHARGING_ONLY = booleanPreferencesKey("charging_only")
        private val KEY_AUTO_BACKUP = booleanPreferencesKey("auto_backup_enabled")
        private val KEY_SAFE_MODE_READ_ONLY = booleanPreferencesKey("safe_mode_read_only")
        private val KEY_FULL_DRIVE_SCOPE = booleanPreferencesKey("full_drive_scope")
        private val KEY_PRESERVE_SUBFOLDERS = booleanPreferencesKey("preserve_subfolders_on_drive")
        private val KEY_CUSTOM_GALLERY_PATH = stringPreferencesKey("custom_gallery_path")
        private val KEY_OAUTH_CLIENT_ID = stringPreferencesKey("oauth_client_id_override")
        private val KEY_OAUTH_CLIENT_SECRET = stringPreferencesKey("oauth_client_secret_override")
    }
}
