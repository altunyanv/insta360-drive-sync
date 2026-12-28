package com.insta360sync.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.insta360sync.auth.DriveAuthManager
import com.insta360sync.core.database.SyncCatalogDao
import com.insta360sync.core.database.SyncPreferencesRepository
import com.insta360sync.core.database.SyncSettings
import com.insta360sync.core.database.TransferSessionEntity
import com.insta360sync.core.drive.DriveFolderItem
import com.insta360sync.core.model.MediaClip
import com.insta360sync.core.model.StorageBridgeStatus
import com.insta360sync.core.model.StorageSummary
import com.insta360sync.core.model.SyncState
import com.insta360sync.core.model.TransferProgress
import com.insta360sync.core.storage.InstaStorageBridge
import com.insta360sync.core.sync.SyncActionResult
import com.insta360sync.core.sync.SyncOrchestrator
import com.insta360sync.core.sync.SyncWorkScheduler
import com.insta360sync.core.sync.TransferQueueSummary
import com.insta360sync.pairing.WirelessPairingNotificationManager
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

data class DriveFolderPickerState(
    val isVisible: Boolean = false,
    val isLoading: Boolean = false,
    val pathStack: List<DriveFolderItem> = listOf(DriveFolderItem(id = "root", name = "My Drive")),
    val children: List<DriveFolderItem> = emptyList(),
    val error: String? = null
) {
    val currentFolder: DriveFolderItem
        get() = pathStack.last()
}

data class PendingOffloadConfirmation(
    val clips: List<MediaClip>
) {
    val clipCount: Int get() = clips.size
    val totalFileCount: Int get() = clips.sumOf { it.files.size }
    val totalBytes: Long get() = clips.sumOf { it.localSizeBytes }
}

data class MainUiState(
    val storageStatus: StorageBridgeStatus = StorageBridgeStatus.PairingRequired,
    val settings: SyncSettings = SyncSettings(),
    val isDriveSignedIn: Boolean = false,
    val isSigningInDrive: Boolean = false,
    val allClips: List<MediaClip> = emptyList(),
    val filteredClips: List<MediaClip> = emptyList(),
    val activeFilter: ClipFilter = ClipFilter.ALL,
    val summary: StorageSummary = StorageSummary(),
    val selectedClipIds: Set<String> = emptySet(),
    val activeTransfer: TransferProgress? = null,
    val queueSummary: TransferQueueSummary = TransferQueueSummary(),
    val transferSessions: List<TransferSessionEntity> = emptyList(),
    val isScanning: Boolean = false,
    val snackbarMessage: String? = null,
    val showReloadInsta360Banner: Boolean = false,
    val folderPicker: DriveFolderPickerState = DriveFolderPickerState(),
    val pendingOffload: PendingOffloadConfirmation? = null
)

@HiltViewModel
class MainViewModel @Inject constructor(
    private val storageBridge: InstaStorageBridge,
    private val pairingNotifications: WirelessPairingNotificationManager,
    private val orchestrator: SyncOrchestrator,
    private val workScheduler: SyncWorkScheduler,
    private val catalogDao: SyncCatalogDao,
    private val prefsRepo: SyncPreferencesRepository,
    private val authManager: DriveAuthManager
) : ViewModel() {

    private val activeFilter = MutableStateFlow(ClipFilter.ALL)
    private val selectedClipIds = MutableStateFlow<Set<String>>(emptySet())
    private val isScanning = MutableStateFlow(false)
    private val isSigningInDrive = MutableStateFlow(false)
    private val snackbarMessage = MutableStateFlow<String?>(null)
    private val showReloadBanner = MutableStateFlow(false)
    private val folderPickerState = MutableStateFlow(DriveFolderPickerState())
    private val pendingOffload = MutableStateFlow<PendingOffloadConfirmation?>(null)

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
        isSigningInDrive,
        snackbarMessage
    ) { filter, selected, scanning, signingIn, snack ->
        UiControlSnapshot(filter, selected, scanning, signingIn, snack)
    }

    private val modalControls = combine(
        showReloadBanner,
        folderPickerState,
        pendingOffload,
        workScheduler.observeQueueSummary()
    ) { reload, picker, offload, queueSummary ->
        ModalSnapshot(reload, picker, offload, queueSummary)
    }

    val uiState: StateFlow<MainUiState> =
        combine(primaryData, uiControls, modalControls) { data, controls, modals ->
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
                isDriveSignedIn = authManager.isSignedIn(),
                isSigningInDrive = controls.signingIn,
                allClips = data.clips,
                filteredClips = filtered,
                activeFilter = controls.filter,
                summary = summary,
                selectedClipIds = controls.selected,
                activeTransfer = data.transfer,
                queueSummary = modals.queueSummary,
                transferSessions = data.sessions,
                isScanning = controls.scanning,
                snackbarMessage = controls.snack,
                showReloadInsta360Banner = modals.reload,
                folderPicker = modals.picker,
                pendingOffload = modals.offload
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

    // --- Built-in Wireless Debugging Pairing & Daemon Lifecycle (No Shizuku App Needed) ---

    fun startGuidedWirelessPairing() {
        pairingNotifications.startGuidedPairing()
        snackbarMessage.value = "Pairing listener active — open Wireless debugging → Pair with code, then type the 6-digit code in our notification."
    }

    fun stopGuidedWirelessPairing() {
        pairingNotifications.stopGuidedPairing()
    }

    fun pairManually(portStr: String, codeStr: String) {
        val manualPort = portStr.trim().toIntOrNull()
        viewModelScope.launch {
            isScanning.value = true
            try {
                storageBridge.pairAndConnect(pairingCode = codeStr.trim(), manualPort = manualPort)
                    .onSuccess {
                        pairingNotifications.showConnectedSuccess()
                        snackbarMessage.value = "Paired & connected! You can turn Wireless Debugging OFF now."
                        orchestrator.reconcileCatalog()
                    }
                    .onFailure { err ->
                        snackbarMessage.value = err.message ?: "Wireless pairing failed."
                    }
            } finally {
                isScanning.value = false
            }
        }
    }

    fun reconnectBuiltInDaemon(manualPortStr: String? = null) {
        val manualPort = manualPortStr?.trim()?.toIntOrNull()
        viewModelScope.launch {
            isScanning.value = true
            try {
                storageBridge.reconnectAndStartDaemon(manualConnectPort = manualPort)
                    .onSuccess {
                        snackbarMessage.value = "Helper connected! You can turn Wireless Debugging OFF now."
                        orchestrator.reconcileCatalog()
                    }
                    .onFailure { err ->
                        snackbarMessage.value = err.message
                            ?: "Turn ON Wireless debugging briefly, then tap Reconnect."
                    }
            } finally {
                isScanning.value = false
            }
        }
    }

    fun resetWirelessPairing() {
        pairingNotifications.stopGuidedPairing()
        storageBridge.resetPairing()
        snackbarMessage.value = "Reset pairing state. You can pair again whenever ready."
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
            if (!authManager.isSignedIn()) {
                snackbarMessage.value = "Connect Google Drive in Settings first."
                return@launch
            }
            if (storageBridge.status.value !is StorageBridgeStatus.Connected) {
                storageBridge.refreshConnection()
                if (storageBridge.status.value !is StorageBridgeStatus.Connected) {
                    snackbarMessage.value = "Gallery helper is stopped. Connect to Wi-Fi, turn Wireless debugging ON, and tap Reconnect in Settings."
                    return@launch
                }
            }
            val folderName = uiState.value.settings.driveRootFolderName
            workScheduler.enqueueBackup(clipIds)
            clearSelection()
            snackbarMessage.value = "Uploading ${clipIds.size} clip(s) to Drive / $folderName"
        }
    }

    fun requestOffloadConfirmation(clipIds: List<String>) {
        if (clipIds.isEmpty()) return
        if (uiState.value.settings.safeModeReadOnly) {
            snackbarMessage.value = "Safe Mode (Read-Only) is ON. Disable it in Settings to allow offloading."
            return
        }
        val targets = uiState.value.allClips.filter { it.clipId in clipIds && it.canOffload }
        if (targets.isEmpty()) {
            snackbarMessage.value = "Only MD5-verified Synced clips can be offloaded."
            return
        }
        pendingOffload.value = PendingOffloadConfirmation(targets)
    }

    fun requestOffloadAllSyncedConfirmation() {
        val syncedIds = uiState.value.allClips.filter { it.canOffload }.map { it.clipId }
        requestOffloadConfirmation(syncedIds)
    }

    fun confirmPendingOffload() {
        val pending = pendingOffload.value ?: return
        pendingOffload.value = null
        val ids = pending.clips.map { it.clipId }
        workScheduler.enqueueOffload(ids)
        clearSelection()
        showReloadBanner.value = true
        snackbarMessage.value = "Verifying remote Drive MD5 before offloading ${ids.size} clip(s)..."
    }

    fun dismissOffloadConfirmation() {
        pendingOffload.value = null
    }

    fun restoreClips(clipIds: List<String>) {
        if (clipIds.isEmpty()) return
        viewModelScope.launch {
            if (storageBridge.status.value !is StorageBridgeStatus.Connected) {
                storageBridge.refreshConnection()
                if (storageBridge.status.value !is StorageBridgeStatus.Connected) {
                    snackbarMessage.value = "Gallery helper is stopped. Connect to Wi-Fi, turn Wireless debugging ON, and tap Reconnect in Settings."
                    return@launch
                }
            }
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
                "Could not stop Insta360 — restart Insta360 manually to refresh."
            }
        }
    }

    fun dismissReloadBanner() {
        showReloadBanner.value = false
    }

    // --- Loopback Google Drive OAuth ---

    fun importOAuthClientSecretJson(uri: Uri) {
        viewModelScope.launch {
            authManager.importClientSecretJson(uri)
                .onSuccess {
                    snackbarMessage.value = "Imported Google Desktop OAuth JSON. Tap 'Connect Drive' now!"
                }
                .onFailure { err ->
                    snackbarMessage.value = err.message ?: "Failed to parse client_secret.json"
                }
        }
    }

    fun saveOAuthCredentials(clientId: String, clientSecret: String) {
        viewModelScope.launch {
            prefsRepo.setOAuthCredentials(clientId, clientSecret)
            snackbarMessage.value = "Saved Google OAuth credentials."
        }
    }

    fun startGoogleDriveSignIn(openBrowserUrl: suspend (String) -> Unit) {
        if (isSigningInDrive.value) return
        viewModelScope.launch {
            isSigningInDrive.value = true
            try {
                authManager.signInViaBrowser(openBrowserUrl)
                    .onSuccess { email ->
                        snackbarMessage.value = "Connected Google Drive as $email"
                        refreshAll()
                    }
                    .onFailure { err ->
                        snackbarMessage.value = err.message ?: "Google Drive sign-in failed"
                    }
            } finally {
                isSigningInDrive.value = false
            }
        }
    }

    fun signOutDrive() {
        viewModelScope.launch {
            authManager.signOut()
            snackbarMessage.value = "Disconnected Google Drive."
            refreshAll()
        }
    }

    // --- Designated Google Drive Folder Picker ---

    fun openDriveFolderPicker() {
        if (!authManager.isSignedIn()) {
            snackbarMessage.value = "Connect Google Drive first to pick a target folder."
            return
        }
        val root = DriveFolderItem(id = "root", name = "My Drive")
        folderPickerState.value = DriveFolderPickerState(
            isVisible = true,
            isLoading = true,
            pathStack = listOf(root)
        )
        loadDriveFolderChildren(root.id)
    }

    fun browseIntoDriveFolder(folder: DriveFolderItem) {
        folderPickerState.update { state ->
            state.copy(
                isLoading = true,
                pathStack = state.pathStack + folder,
                error = null
            )
        }
        loadDriveFolderChildren(folder.id)
    }

    fun navigateDriveFolderUp() {
        val currentStack = folderPickerState.value.pathStack
        if (currentStack.size <= 1) return
        val newStack = currentStack.dropLast(1)
        folderPickerState.update { state ->
            state.copy(isLoading = true, pathStack = newStack, error = null)
        }
        loadDriveFolderChildren(newStack.last().id)
    }

    fun createDriveSubfolder(name: String) {
        val parent = folderPickerState.value.currentFolder
        viewModelScope.launch {
            folderPickerState.update { it.copy(isLoading = true, error = null) }
            orchestrator.createDriveFolder(name, parent.id)
                .onSuccess { created ->
                    browseIntoDriveFolder(created)
                }
                .onFailure { err ->
                    folderPickerState.update {
                        it.copy(isLoading = false, error = err.message ?: "Failed to create folder")
                    }
                }
        }
    }

    fun selectCurrentDriveFolder() {
        val chosen = folderPickerState.value.currentFolder
        val displayPath = folderPickerState.value.pathStack.joinToString(" / ") { it.name }
        viewModelScope.launch {
            prefsRepo.setDriveRootFolder(folderId = chosen.id, folderName = displayPath)
            folderPickerState.value = DriveFolderPickerState(isVisible = false)
            snackbarMessage.value = "Designated upload directory: $displayPath"
            refreshAll()
        }
    }

    fun selectDriveFolderByUrlOrId(rawInput: String) {
        viewModelScope.launch {
            folderPickerState.update { it.copy(isLoading = true, error = null) }
            orchestrator.resolveDriveFolderFromInput(rawInput)
                .onSuccess { folder ->
                    prefsRepo.setDriveRootFolder(folderId = folder.id, folderName = folder.name)
                    folderPickerState.value = DriveFolderPickerState(isVisible = false)
                    snackbarMessage.value = "Designated upload directory: ${folder.name}"
                    refreshAll()
                }
                .onFailure { err ->
                    folderPickerState.update {
                        it.copy(isLoading = false, error = err.message ?: "Could not open folder ID")
                    }
                }
        }
    }

    fun closeDriveFolderPicker() {
        folderPickerState.value = DriveFolderPickerState(isVisible = false)
    }

    private fun loadDriveFolderChildren(parentId: String) {
        viewModelScope.launch {
            orchestrator.listDriveFolders(parentId)
                .onSuccess { folders ->
                    folderPickerState.update { it.copy(isLoading = false, children = folders, error = null) }
                }
                .onFailure { err ->
                    folderPickerState.update {
                        it.copy(isLoading = false, error = err.message ?: "Failed to load Drive folders")
                    }
                }
        }
    }

    // --- Settings Toggles ---

    fun setWifiOnly(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setWifiOnly(enabled) }
    }

    fun setChargingOnly(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setChargingOnly(enabled) }
    }

    fun setAutoBackupEnabled(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setAutoBackupEnabled(enabled) }
    }

    fun setSafeModeReadOnly(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.setSafeModeReadOnly(enabled)
            snackbarMessage.value = if (enabled) {
                "Safe Mode ON: local Insta360 deletions are disabled."
            } else {
                "Safe Mode OFF: verified offload is now enabled (with confirmation)."
            }
        }
    }

    fun setFullDriveScope(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setFullDriveScope(enabled) }
    }

    fun setPreserveSubfoldersOnDrive(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setPreserveSubfoldersOnDrive(enabled) }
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
        val signingIn: Boolean,
        val snack: String?
    )

    private data class ModalSnapshot(
        val reload: Boolean,
        val picker: DriveFolderPickerState,
        val offload: PendingOffloadConfirmation?,
        val queueSummary: TransferQueueSummary
    )
}
