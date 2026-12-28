package com.insta360sync

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.insta360sync.ui.MainViewModel
import com.insta360sync.ui.screens.DriveFolderPickerDialog
import com.insta360sync.ui.screens.GalleryScreen
import com.insta360sync.ui.screens.SettingsScreen
import com.insta360sync.ui.screens.TransfersScreen
import com.insta360sync.ui.screens.formatSize
import com.insta360sync.ui.theme.ErrorRed
import com.insta360sync.ui.theme.Insta360SyncTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @javax.inject.Inject
    lateinit var driveAuthManager: com.insta360sync.auth.DriveAuthManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            Insta360SyncTheme {
                Insta360DriveSyncRoot()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        driveAuthManager.setAppForeground(true)
    }

    override fun onPause() {
        driveAuthManager.setAppForeground(false)
        super.onPause()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Insta360DriveSyncRoot(
    viewModel: MainViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by remember { mutableIntStateOf(0) }

    // Request Android 13+ notification permission (needed for inline pairing code reply + upload progress)
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val jsonPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importOAuthClientSecretJson(uri)
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Insta360 Drive Sync",
                        fontWeight = FontWeight.Bold
                    )
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.PhotoLibrary, contentDescription = "Gallery") },
                    label = { Text("Gallery") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.SwapVert, contentDescription = "Transfers") },
                    label = { Text("Transfers") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                    label = { Text("Settings") }
                )
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (selectedTab) {
                0 -> GalleryScreen(
                    state = state,
                    onRefresh = viewModel::refreshAll,
                    onStartBuiltInPairing = {
                        viewModel.startGuidedWirelessPairing()
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    onReconnectDaemon = { viewModel.reconnectBuiltInDaemon(null) },
                    onOpenSettings = { selectedTab = 2 },
                    onOpenDriveFolderPicker = viewModel::openDriveFolderPicker,
                    onFilterSelected = viewModel::setFilter,
                    onToggleSelect = viewModel::toggleClipSelection,
                    onClearSelection = viewModel::clearSelection,
                    onBackup = viewModel::backupClips,
                    onOffload = viewModel::requestOffloadConfirmation,
                    onOffloadAllSynced = viewModel::requestOffloadAllSyncedConfirmation,
                    onRestore = viewModel::restoreClips,
                    onReloadInsta360 = viewModel::reloadInsta360App,
                    onDismissReloadBanner = viewModel::dismissReloadBanner
                )
                1 -> TransfersScreen(
                    state = state,
                    onCancelTransfers = viewModel::cancelTransfers,
                    onRetryClip = { clipId -> viewModel.backupClips(listOf(clipId)) }
                )
                else -> SettingsScreen(
                    state = state,
                    onStartGuidedPairing = viewModel::startGuidedWirelessPairing,
                    onPairManually = viewModel::pairManually,
                    onReconnectDaemon = viewModel::reconnectBuiltInDaemon,
                    onResetPairing = viewModel::resetWirelessPairing,
                    onImportOAuthJson = {
                        jsonPickerLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                    },
                    onSaveOAuthCredentials = viewModel::saveOAuthCredentials,
                    onSignInDrive = {
                        viewModel.startGoogleDriveSignIn { authUrl ->
                            withContext(Dispatchers.Main) {
                                val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(browserIntent)
                            }
                        }
                    },
                    onSignOutDrive = viewModel::signOutDrive,
                    onOpenDriveFolderPicker = viewModel::openDriveFolderPicker,
                    onSetSafeModeReadOnly = viewModel::setSafeModeReadOnly,
                    onSetFullDriveScope = viewModel::setFullDriveScope,
                    onSetPreserveSubfolders = viewModel::setPreserveSubfoldersOnDrive,
                    onSetWifiOnly = viewModel::setWifiOnly,
                    onSetChargingOnly = viewModel::setChargingOnly,
                    onSetAutoBackup = viewModel::setAutoBackupEnabled,
                    onSaveCustomPath = viewModel::saveCustomGalleryPath,
                    onReloadInsta360 = viewModel::reloadInsta360App
                )
            }
        }
    }

    if (state.folderPicker.isVisible) {
        DriveFolderPickerDialog(
            pickerState = state.folderPicker,
            onNavigateUp = viewModel::navigateDriveFolderUp,
            onOpenFolder = viewModel::browseIntoDriveFolder,
            onCreateSubfolder = viewModel::createDriveSubfolder,
            onSelectCurrentFolder = viewModel::selectCurrentDriveFolder,
            onSelectFolderByUrlOrId = viewModel::selectDriveFolderByUrlOrId,
            onDismiss = viewModel::closeDriveFolderPicker
        )
    }

    state.pendingOffload?.let { confirmation ->
        AlertDialog(
            onDismissRequest = viewModel::dismissOffloadConfirmation,
            title = { Text("Confirm Verified Offload") },
            text = {
                Text(
                    "Remove local copies of ${confirmation.clipCount} clip(s) " +
                        "(${confirmation.totalFileCount} files, ${formatSize(confirmation.totalBytes)}) " +
                        "from your phone?\n\n" +
                        "Every file will be re-verified on Google Drive (not trashed, exact size & MD5 match) " +
                        "before any local deletion happens."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = ErrorRed),
                    onClick = viewModel::confirmPendingOffload
                ) {
                    Text("Verify & Offload")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissOffloadConfirmation) {
                    Text("Cancel")
                }
            }
        )
    }
}
