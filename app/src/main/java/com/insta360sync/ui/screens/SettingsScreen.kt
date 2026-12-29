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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.insta360sync.core.model.StorageBridgeStatus
import com.insta360sync.ui.MainUiState
import com.insta360sync.ui.theme.InstaAmber
import com.insta360sync.ui.theme.SyncedGreen

@Composable
fun SettingsScreen(
    state: MainUiState,
    onStartGuidedPairing: () -> Unit,
    onPairManually: (port: String, code: String) -> Unit,
    onReconnectDaemon: (manualPort: String?) -> Unit,
    onResetPairing: () -> Unit,
    onImportOAuthJson: () -> Unit,
    onSaveOAuthCredentials: (String, String) -> Unit,
    onSignInDrive: () -> Unit,
    onSignOutDrive: () -> Unit,
    onOpenDriveFolderPicker: () -> Unit,
    onSetSafeModeReadOnly: (Boolean) -> Unit,
    onSetFullDriveScope: (Boolean) -> Unit,
    onSetPreserveSubfolders: (Boolean) -> Unit,
    onSetWifiOnly: (Boolean) -> Unit,
    onSetChargingOnly: (Boolean) -> Unit,
    onSetAutoBackup: (Boolean) -> Unit,
    onSaveCustomPath: (String) -> Unit,
    onReloadInsta360: () -> Unit
) {
    val context = LocalContext.current
    var showManualPairing by remember { mutableStateOf(false) }
    var manualPairPort by remember { mutableStateOf("") }
    var manualPairCode by remember { mutableStateOf("") }
    var manualConnectPort by remember { mutableStateOf("") }

    var oauthClientIdInput by remember(state.settings.oauthClientIdOverride) {
        mutableStateOf(state.settings.oauthClientIdOverride.orEmpty())
    }
    var oauthClientSecretInput by remember(state.settings.oauthClientSecretOverride) {
        mutableStateOf(state.settings.oauthClientSecretOverride.orEmpty())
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

        // 1. Built-In Wireless Debugging Gallery Access (Zero Shizuku!)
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
                        text = "1. Built-In Gallery Access (No Shizuku App)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )

                    val statusLine = when (val s = state.storageStatus) {
                        StorageBridgeStatus.PairingRequired ->
                            "Status: One-time pairing required"
                        is StorageBridgeStatus.PairingListening ->
                            if (s.detectedPort != null) {
                                "Status: Pairing port ${s.detectedPort} found — enter 6-digit code in notification"
                            } else {
                                "Status: Listening for Wireless Debugging pairing dialog…"
                            }
                        StorageBridgeStatus.DaemonStopped ->
                            "Status: Paired, helper stopped (turn Wireless debugging ON briefly & tap Reconnect)"
                        StorageBridgeStatus.Connecting ->
                            "Status: Starting local helper daemon…"
                        is StorageBridgeStatus.Error ->
                            "Status: Error — ${s.message}"
                        is StorageBridgeStatus.Connected ->
                            "Status: Connected (127.0.0.1:${s.daemonPort}) · ${s.detectedGalleryDirs.size} gallery folder(s) found"
                    }

                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.storageStatus is StorageBridgeStatus.Connected) SyncedGreen else InstaAmber
                    )

                    val usbDebuggingOn = remember(state.storageStatus) {
                        runCatching {
                            Settings.Global.getInt(
                                context.contentResolver,
                                Settings.Global.ADB_ENABLED,
                                0
                            ) == 1
                        }.getOrDefault(false)
                    }

                    if (state.storageStatus is StorageBridgeStatus.Connected) {
                        Text(
                            text = if (usbDebuggingOn) {
                                "USB debugging is ON — you can safely turn Wireless debugging OFF now; the helper stays active off Wi-Fi until your phone reboots."
                            } else {
                                "Wi-Fi mode: USB debugging is OFF, so Android stops the helper when you leave Wi-Fi or turn Wireless debugging OFF (safe for Wi-Fi-only sync). Keep USB debugging ON in Developer options if you want it to stay active off Wi-Fi."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        state.storageStatus.detectedGalleryDirs.forEach { dir ->
                            Text(
                                text = dir,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else if (state.storageStatus is StorageBridgeStatus.DaemonStopped) {
                        Text(
                            text = "Connect to Wi-Fi, toggle Wireless debugging ON, and tap Reconnect. Tip: Add the 'Wireless debugging' Quick Settings tile in Developer options for 1-tap access.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "How one-time pairing works: Tap 'Pair via Notification', turn ON Wireless debugging in Developer options, tap 'Pair device with pairing code', and type the 6-digit code straight into our notification.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (state.storageStatus) {
                            StorageBridgeStatus.DaemonStopped -> {
                                Button(onClick = { onReconnectDaemon(manualConnectPort.ifBlank { null }) }) {
                                    Text("Reconnect")
                                }
                                OutlinedButton(onClick = { openDeveloperOptions(context) }) {
                                    Text("Dev Options")
                                }
                            }
                            is StorageBridgeStatus.Connected -> {
                                OutlinedButton(onClick = { onReconnectDaemon(null) }) {
                                    Text("Re-check")
                                }
                                TextButton(onClick = onResetPairing) {
                                    Text("Reset Pairing")
                                }
                            }
                            else -> {
                                Button(
                                    onClick = {
                                        onStartGuidedPairing()
                                        openDeveloperOptions(context)
                                    }
                                ) {
                                    Text("Pair via Notification")
                                }
                                OutlinedButton(onClick = { openDeveloperOptions(context) }) {
                                    Text("Dev Options")
                                }
                            }
                        }
                    }

                    TextButton(onClick = { showManualPairing = !showManualPairing }) {
                        Text(if (showManualPairing) "Hide manual port / code fallback" else "Manual port / code fallback (split-screen)")
                    }

                    if (showManualPairing) {
                        HorizontalDivider()
                        Text(
                            text = "Manual One-Time Pair (split-screen):",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = manualPairPort,
                                onValueChange = { manualPairPort = it.filter { ch -> ch.isDigit() } },
                                label = { Text("Pairing Port") },
                                placeholder = { Text("37123") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = manualPairCode,
                                onValueChange = { manualPairCode = it.filter { ch -> ch.isDigit() }.take(6) },
                                label = { Text("6-Digit Code") },
                                placeholder = { Text("123456") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                enabled = manualPairCode.length == 6,
                                onClick = { onPairManually(manualPairPort, manualPairCode) }
                            ) {
                                Text("Pair & Connect")
                            }
                            TextButton(onClick = onResetPairing) {
                                Text("Reset Pairing")
                            }
                        }

                        HorizontalDivider()
                        Text(
                            text = "Manual Post-Reboot Reconnect Port (optional — auto-detects if blank):",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = manualConnectPort,
                                onValueChange = { manualConnectPort = it.filter { ch -> ch.isDigit() } },
                                label = { Text("Connect Port") },
                                placeholder = { Text("Auto") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = { onReconnectDaemon(manualConnectPort.ifBlank { null }) }) {
                                Text("Connect")
                            }
                        }
                    }
                }
            }
        }

        // 2. Google Drive Account & Designated Folder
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
                        text = "2. Google Drive Connection & Folder",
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
                            text = "Designated upload directory: ${state.settings.driveRootFolderName}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onOpenDriveFolderPicker) {
                                Icon(Icons.Default.Folder, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Choose Drive Folder")
                            }
                            OutlinedButton(onClick = onSignOutDrive) {
                                Text("Disconnect")
                            }
                        }
                    } else {
                        Text(
                            text = "Use a free Google Cloud \"Desktop app\" OAuth client (works with any pre-built APK, zero SHA-1 or recompile needed). Download client_secret_*.json from Google Cloud Console and import it below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        OutlinedButton(
                            onClick = onImportOAuthJson,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.UploadFile, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Import client_secret_*.json")
                        }

                        OutlinedTextField(
                            value = oauthClientIdInput,
                            onValueChange = { oauthClientIdInput = it },
                            label = { Text("Desktop OAuth Client ID") },
                            placeholder = { Text("xxxx.apps.googleusercontent.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = oauthClientSecretInput,
                            onValueChange = { oauthClientSecretInput = it },
                            label = { Text("Desktop OAuth Client Secret") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        ToggleRow(
                            title = "Browse existing Google Drive folders",
                            subtitle = "Uses full Drive scope so you can pick any existing folder (turn off for app-created folders only)",
                            checked = state.settings.fullDriveScope,
                            onCheckedChange = onSetFullDriveScope
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    onSaveOAuthCredentials(oauthClientIdInput, oauthClientSecretInput)
                                }
                            ) {
                                Text("Save Keys")
                            }
                            Button(
                                enabled = !state.isSigningInDrive,
                                onClick = {
                                    if (oauthClientIdInput != state.settings.oauthClientIdOverride.orEmpty() ||
                                        oauthClientSecretInput != state.settings.oauthClientSecretOverride.orEmpty()
                                    ) {
                                        onSaveOAuthCredentials(oauthClientIdInput, oauthClientSecretInput)
                                    }
                                    onSignInDrive()
                                }
                            ) {
                                if (state.isSigningInDrive) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Waiting for browser…")
                                } else {
                                    Text("Connect Drive")
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Safety & Upload Layout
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
                        text = "Safety & Transfer Rules",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    ToggleRow(
                        title = "Read-Only Safe Mode (recommended first)",
                        subtitle = "Disables all local deletions/offloads so you can safely scan and upload X6 clips",
                        checked = state.settings.safeModeReadOnly,
                        onCheckedChange = onSetSafeModeReadOnly
                    )
                    HorizontalDivider()
                    ToggleRow(
                        title = "Mirror Insta360 subfolder tree on Drive",
                        subtitle = "Off = upload directly into your designated folder (restore path still saved in Drive metadata)",
                        checked = state.settings.preserveSubfoldersOnDrive,
                        onCheckedChange = onSetPreserveSubfolders
                    )
                    HorizontalDivider()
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

        // 4. Advanced & Insta360 Path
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
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun openDeveloperOptions(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }.onFailure {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
