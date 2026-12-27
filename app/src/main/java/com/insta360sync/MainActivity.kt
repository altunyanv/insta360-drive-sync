package com.insta360sync

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.insta360sync.ui.MainViewModel
import com.insta360sync.ui.screens.GalleryScreen
import com.insta360sync.ui.screens.SettingsScreen
import com.insta360sync.ui.screens.TransfersScreen
import com.insta360sync.ui.theme.Insta360SyncTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            Insta360SyncTheme {
                Insta360DriveSyncRoot()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Insta360DriveSyncRoot(
    viewModel: MainViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }

    val authLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.handleGoogleSignInResult(result.data)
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
        androidx.compose.foundation.layout.Box(modifier = Modifier.padding(innerPadding)) {
            when (selectedTab) {
                0 -> GalleryScreen(
                    state = state,
                    onRefresh = viewModel::refreshAll,
                    onRequestShizuku = viewModel::requestShizukuPermission,
                    onOpenSettings = { selectedTab = 2 },
                    onFilterSelected = viewModel::setFilter,
                    onToggleSelect = viewModel::toggleClipSelection,
                    onClearSelection = viewModel::clearSelection,
                    onBackup = viewModel::backupClips,
                    onOffload = viewModel::offloadClips,
                    onOffloadAllSynced = viewModel::offloadAllSyncedClips,
                    onRestore = viewModel::restoreClips,
                    onReloadInsta360 = viewModel::reloadInsta360App,
                    onDismissReloadBanner = viewModel::dismissReloadBanner
                )
                1 -> TransfersScreen(
                    state = state,
                    onCancelTransfers = viewModel::cancelTransfers
                )
                else -> SettingsScreen(
                    state = state,
                    onRefreshShizuku = viewModel::refreshAll,
                    onRequestShizuku = viewModel::requestShizukuPermission,
                    onSignInDrive = {
                        scope.launch {
                            viewModel.buildGoogleSignInIntent()
                                .onSuccess { intent -> authLauncher.launch(intent) }
                                .onFailure { err ->
                                    snackbarHostState.showSnackbar(
                                        err.message ?: "Configure Google OAuth Client ID first."
                                    )
                                }
                        }
                    },
                    onSignOutDrive = viewModel::signOutDrive,
                    onSetWifiOnly = viewModel::setWifiOnly,
                    onSetChargingOnly = viewModel::setChargingOnly,
                    onSetAutoBackup = viewModel::setAutoBackupEnabled,
                    onSaveOAuthClientId = viewModel::saveOAuthClientId,
                    onSaveCustomPath = viewModel::saveCustomGalleryPath,
                    onReloadInsta360 = viewModel::reloadInsta360App
                )
            }
        }
    }
}
