package com.insta360sync.ui.screens

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.insta360sync.core.model.StorageBridgeStatus
import com.insta360sync.ui.MainUiState
import com.insta360sync.ui.theme.InstaAmber
import com.insta360sync.ui.theme.SyncedGreen

@Composable
fun SettingsScreen(
    state: MainUiState,
    onRefreshShizuku: () -> Unit,
    onRequestShizuku: () -> Unit,
    onSignInDrive: () -> Unit,
    onSignOutDrive: () -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetChargingOnly: (Boolean) -> Unit,
    onSetAutoBackup: (Boolean) -> Unit,
    onSaveOAuthClientId: (String) -> Unit,
    onSaveCustomPath: (String) -> Unit,
    onReloadInsta360: () -> Unit
) {
    val context = LocalContext.current
    var oauthClientIdInput by remember(state.settings.oauthClientIdOverride) {
        mutableStateOf(state.settings.oauthClientIdOverride.orEmpty())
    }
    var customPathInput by remember(state.settings.customGalleryPath) {
        mutableStateOf(state.settings.customGalleryPath.orEmpty())
    }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Text(
                text = "Setup & Settings",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        }

        // 1. Shizuku Non-Root Storage Bridge
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "1. Shizuku Storage Bridge (No Root)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    val statusLine = when (val s = state.storageStatus) {
                        StorageBridgeStatus.ShizukuNotInstalled -> "Status: Shizuku not installed"
                        StorageBridgeStatus.ShizukuNotRunning -> "Status: Shizuku not running (start via Wireless Debugging)"
                        StorageBridgeStatus.PermissionRequired -> "Status: Shizuku running — permission required"
                        StorageBridgeStatus.Connecting -> "Status: Binding AIDL file service..."
                        is StorageBridgeStatus.Error -> "Status: Error — ${s.message}"
                        is StorageBridgeStatus.Connected ->
                            "Status: Connected · ${s.detectedGalleryDirs.size} gallery folder(s) detected"
                    }
                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.storageStatus is StorageBridgeStatus.Connected) SyncedGreen else InstaAmber
                    )

                    if (state.storageStatus is StorageBridgeStatus.Connected) {
                        state.storageStatus.detectedGalleryDirs.forEach { dir ->
                            Text(
                                text = dir,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onRequestShizuku) {
                            Text("Grant / Reconnect")
                        }
                        OutlinedButton(onClick = { launchShizukuOrSettings(context) }) {
                            Text("Open Shizuku")
                        }
                        OutlinedButton(onClick = onRefreshShizuku) {
                            Text("Check")
                        }
                    }
                }
            }
        }

        // 2. Google Drive Account & OAuth
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "2. Google Drive Sync (drive.file scope)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (state.isDriveSignedIn) {
                        Text(
                            text = "Connected: ${state.settings.driveAccountEmail ?: "Signed In"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = SyncedGreen
                        )
                        Text(
                            text = "Target folder: Google Drive / ${state.settings.driveRootFolderName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(onClick = onSignOutDrive) {
                            Text("Disconnect Google Drive")
                        }
                    } else {
                        Text(
                            text = "Uses narrow app-owned folder permissions (drive.file) for personal/open-source builds.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = oauthClientIdInput,
                            onValueChange = { oauthClientIdInput = it },
                            label = { Text("Google Android OAuth Client ID") },
                            placeholder = { Text("xxxx.apps.googleusercontent.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onSaveOAuthClientId(oauthClientIdInput) }) {
                                Text("Save Client ID")
                            }
                            Button(onClick = onSignInDrive) {
                                Text("Connect Drive")
                            }
                        }
                    }
                }
            }
        }

        // 3. Transfer Rules
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Transfer & Power Rules",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    ToggleRow(
                        title = "Unmetered Wi-Fi only",
                        subtitle = "Recommended for Insta360 X6 8K clips (~0.94 GB/min)",
                        checked = state.settings.wifiOnly,
                        onCheckedChange = onSetWifiOnly
                    )
                    HorizontalDivider()
                    ToggleRow(
                        title = "Upload while charging only",
                        subtitle = "Preserves battery during long multi-GB backups",
                        checked = state.settings.chargingOnly,
                        onCheckedChange = onSetChargingOnly
                    )
                    HorizontalDivider()
                    ToggleRow(
                        title = "Auto-backup new clips",
                        subtitle = "Offload always stays manual & MD5-verified",
                        checked = state.settings.autoBackupEnabled,
                        onCheckedChange = onSetAutoBackup
                    )
                }
            }
        }

        // 4. Advanced & Insta360 Utility
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Advanced & Insta360 Path",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    OutlinedTextField(
                        value = customPathInput,
                        onValueChange = { customPathInput = it },
                        label = { Text("Custom galleryOriginal Path (optional)") },
                        placeholder = { Text("Leave blank for auto-discovery") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onSaveCustomPath(customPathInput) }) {
                            Text("Save Path")
                        }
                        OutlinedButton(onClick = onReloadInsta360) {
                            Text("Reload Insta360 App")
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun launchShizukuOrSettings(context: Context) {
    val pm = context.packageManager
    val shizukuIntent = pm.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        ?: pm.getLaunchIntentForPackage("moe.shizuku.privileged.api.plus")
    val intent = shizukuIntent ?: Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
