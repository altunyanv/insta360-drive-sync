package com.insta360sync.ui

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.insta360sync.auth.AppAuthDriveTokenManager
import com.insta360sync.core.database.SyncCatalogDao
import com.insta360sync.core.database.SyncPreferencesRepository
import com.insta360sync.core.database.SyncSettings
import com.insta360sync.core.database.TransferSessionEntity
import com.insta360sync.core.model.MediaClip
import com.insta360sync.core.model.StorageBridgeStatus
import com.insta360sync.core.model.StorageSummary
import com.insta360sync.core.model.SyncState
import com.insta360sync.core.model.TransferProgress
import com.insta360sync.core.storage.InstaStorageBridge
import com.insta360sync.core.sync.SyncActionResult
import com.insta360sync.core.sync.SyncOrchestrator
import com.insta360sync.core.sync.SyncWorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ClipFilter(val label: String) {
    ALL("All"),
    LOCAL_ONLY("On Phone"),
    SYNCED("Synced"),
    CLOUD_ONLY("Cloud Only")
}

data class MainUiState(
    val storageStatus: StorageBridgeStatus = StorageBridgeStatus.ShizukuNotRunning,
    val settings: SyncSettings = SyncSettings(),
    val isDriveSignedIn: Boolean = false,
    val allClips: List<MediaClip> = emptyList(),
    val filteredClips: List<MediaClip> = emptyList(),
    val activeFilter: ClipFilter = ClipFilter.ALL,
    val summary: StorageSummary = StorageSummary(),
    val selectedClipIds: Set<String> = emptySet(),
    val activeTransfer: TransferProgress? = null,
    val transferSessions: List<TransferSessionEntity> = emptyList(),
    val isScanning: Boolean = false,
    val snackbarMessage: String? = null,
    val showReloadInsta360Banner: Boolean = false
)

@HiltViewModel
class MainViewModel @Inject constructor(
    private val storageBridge: InstaStorageBridge,
    private val orchestrator: SyncOrchestrator,
    private val workScheduler: SyncWorkScheduler,
    private val catalogDao: SyncCatalogDao,
    private val prefsRepo: SyncPreferencesRepository,
    private val tokenManager: AppAuthDriveTokenManager
) : ViewModel() {

    private val activeFilter = MutableStateFlow(ClipFilter.ALL)
    private val selectedClipIds = MutableStateFlow<Set<String>>(emptySet())
    private val isScanning = MutableStateFlow(false)
    private val snackbarMessage = MutableStateFlow<String?>(null)
    private val showReloadBanner = MutableStateFlow(false)

    private val primaryData = combine(
        storageBridge.status,
        prefsRepo.settingsFlow,
        orchestrator.observeClips(),
        orchestrator.activeTransfer,
        catalogDao.observeTransferSessions()
    ) { storageStatus, settings, clips, transfer, sessions ->
        PrimarySnapshot(storageStatus, settings, clips, transfer, sessions)
    }

    private val uiControls = combine(
        activeFilter,
        selectedClipIds,
        isScanning,
        snackbarMessage,
        showReloadBanner
    ) { filter, selected, scanning, snack, reload ->
        UiControlSnapshot(filter, selected, scanning, snack, reload)
    }

    val uiState: StateFlow<MainUiState> = combine(primaryData, uiControls) { data, controls ->
        val filtered = when (controls.filter) {
            ClipFilter.ALL -> data.clips
            ClipFilter.LOCAL_ONLY -> data.clips.filter {
                it.syncState == SyncState.LOCAL_ONLY ||
                    it.syncState == SyncState.UPLOADING ||
                    it.syncState == SyncState.ERROR
            }
            ClipFilter.SYNCED -> data.clips.filter { it.syncState == SyncState.SYNCED }
            ClipFilter.CLOUD_ONLY -> data.clips.filter {
                it.syncState == SyncState.CLOUD_ONLY || it.syncState == SyncState.DOWNLOADING
            }
        }

        val summary = StorageSummary(
            totalClips = data.clips.size,
            localOnlyCount = data.clips.count { it.syncState == SyncState.LOCAL_ONLY },
            syncedCount = data.clips.count { it.syncState == SyncState.SYNCED },
            cloudOnlyCount = data.clips.count { it.syncState == SyncState.CLOUD_ONLY },
            localUsedBytes = data.clips.sumOf { it.localSizeBytes },
            reclaimableBytes = data.clips.filter { it.canOffload }.sumOf { it.localSizeBytes },
            cloudTotalBytes = data.clips.sumOf { it.remoteSizeBytes }
        )

        MainUiState(
            storageStatus = data.storageStatus,
            settings = data.settings,
            isDriveSignedIn = tokenManager.isSignedIn(),
            allClips = data.clips,
            filteredClips = filtered,
            activeFilter = controls.filter,
            summary = summary,
            selectedClipIds = controls.selected,
            activeTransfer = data.transfer,
            transferSessions = data.sessions,
            isScanning = controls.scanning,
            snackbarMessage = controls.snack,
            showReloadInsta360Banner = controls.reload
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MainUiState()
    )

    init {
        refreshAll()
    }

    fun refreshAll() {
        viewModelScope.launch {
            isScanning.value = true
            try {
                when (val result = orchestrator.reconcileCatalog()) {
                    is SyncActionResult.Success -> Unit
                    is SyncActionResult.Failure -> snackbarMessage.value = result.reason
                }
            } finally {
                isScanning.value = false
            }
        }
    }

    fun requestShizukuPermission() {
        storageBridge.requestPermission()
    }

    fun setFilter(filter: ClipFilter) {
        activeFilter.value = filter
    }

    fun toggleClipSelection(clipId: String) {
        selectedClipIds.update { current ->
            if (clipId in current) current - clipId else current + clipId
        }
    }

    fun clearSelection() {
        selectedClipIds.value = emptySet()
    }

    fun backupClips(clipIds: List<String>) {
        if (clipIds.isEmpty()) return
        viewModelScope.launch {
            if (!tokenManager.isSignedIn()) {
                snackbarMessage.value = "Connect Google Drive in Settings first."
                return@launch
            }
            workScheduler.enqueueBackup(clipIds)
            clearSelection()
            snackbarMessage.value = "Queued ${clipIds.size} clip(s) for resumable backup to Drive."
        }
    }

    fun offloadClips(clipIds: List<String>) {
        if (clipIds.isEmpty()) return
        viewModelScope.launch {
            workScheduler.enqueueOffload(clipIds)
            clearSelection()
            showReloadBanner.value = true
            snackbarMessage.value = "Verifying MD5 checksums on Drive before offloading ${clipIds.size} clip(s)..."
        }
    }

    fun offloadAllSyncedClips() {
        val syncedIds = uiState.value.allClips.filter { it.canOffload }.map { it.clipId }
        if (syncedIds.isEmpty()) {
            snackbarMessage.value = "No verified synced clips available to offload."
            return
        }
        offloadClips(syncedIds)
    }

    fun restoreClips(clipIds: List<String>) {
        if (clipIds.isEmpty()) return
        viewModelScope.launch {
            workScheduler.enqueueRestore(clipIds)
            clearSelection()
            showReloadBanner.value = true
            snackbarMessage.value = "Queued ${clipIds.size} clip(s) to restore into Insta360 gallery."
        }
    }

    fun cancelTransfers() {
        workScheduler.cancelAllTransfers()
        snackbarMessage.value = "Paused active transfers. Resumable progress is preserved."
    }

    fun reloadInsta360App() {
        viewModelScope.launch {
            val stopped = runCatching { storageBridge.forceStopInsta360() }.getOrDefault(false)
            showReloadBanner.value = false
            snackbarMessage.value = if (stopped) {
                "Insta360 refreshed. Re-open Insta360 to view updated gallery."
            } else {
                "Could not stop Insta360 via Shizuku — restart Insta360 manually to refresh."
            }
        }
    }

    fun dismissReloadBanner() {
        showReloadBanner.value = false
    }

    suspend fun buildGoogleSignInIntent(): Result<Intent> = runCatching {
        tokenManager.createSignInIntent()
    }

    fun handleGoogleSignInResult(intent: Intent?) {
        viewModelScope.launch {
            val res = tokenManager.handleAuthResult(intent)
            res.onSuccess { email ->
                snackbarMessage.value = "Connected Google Drive as $email"
                refreshAll()
            }.onFailure { err ->
                snackbarMessage.value = err.message ?: "Google Drive sign-in failed"
            }
        }
    }

    fun signOutDrive() {
        viewModelScope.launch {
            tokenManager.signOut()
            snackbarMessage.value = "Disconnected Google Drive."
            refreshAll()
        }
    }

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setWifiOnly(enabled) }
    }

    fun setChargingOnly(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setChargingOnly(enabled) }
    }

    fun setAutoBackupEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setAutoBackupEnabled(enabled) }
    }

    fun saveOAuthClientId(clientId: String) {
        viewModelScope.launch {
            prefsRepo.setOAuthClientIdOverride(clientId)
            snackbarMessage.value = "Saved Google OAuth Client ID."
        }
    }

    fun saveCustomGalleryPath(path: String) {
        viewModelScope.launch {
            prefsRepo.setCustomGalleryPath(path)
            snackbarMessage.value = if (path.isBlank()) {
                "Reset to auto-detect Insta360 galleryOriginal."
            } else {
                "Saved custom gallery path."
            }
            refreshAll()
        }
    }

    fun consumeSnackbar() {
        snackbarMessage.value = null
    }

    private data class PrimarySnapshot(
        val storageStatus: StorageBridgeStatus,
        val settings: SyncSettings,
        val clips: List<MediaClip>,
        val transfer: TransferProgress?,
        val sessions: List<TransferSessionEntity>
    )

    private data class UiControlSnapshot(
        val filter: ClipFilter,
        val selected: Set<String>,
        val scanning: Boolean,
        val snack: String?,
        val reload: Boolean
    )
}
