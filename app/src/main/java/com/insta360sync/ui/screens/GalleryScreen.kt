package com.insta360sync.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.insta360sync.core.model.MediaClip
import com.insta360sync.core.model.MediaType
import com.insta360sync.core.model.StorageBridgeStatus
import com.insta360sync.core.model.SyncState
import com.insta360sync.ui.ClipFilter
import com.insta360sync.ui.MainUiState
import com.insta360sync.ui.theme.CloudBlue
import com.insta360sync.ui.theme.ErrorRed
import com.insta360sync.ui.theme.InstaAmber
import com.insta360sync.ui.theme.SyncedGreen
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    state: MainUiState,
    onRefresh: () -> Unit,
    onStartBuiltInPairing: () -> Unit,
    onReconnectDaemon: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDriveFolderPicker: () -> Unit,
    onFilterSelected: (ClipFilter) -> Unit,
    onToggleSelect: (String) -> Unit,
    onClearSelection: () -> Unit,
    onBackup: (List<String>) -> Unit,
    onOffload: (List<String>) -> Unit,
    onOffloadAllSynced: () -> Unit,
    onRestore: (List<String>) -> Unit,
    onReloadInsta360: () -> Unit,
    onDismissReloadBanner: () -> Unit
) {
    var detailClip by remember { mutableStateOf<MediaClip?>(null) }
    val safeMode = state.settings.safeModeReadOnly

    Box(modifier = Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = if (state.selectedClipIds.isNotEmpty()) 96.dp else 24.dp
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (state.isScanning) {
                item(span = { GridItemSpan(2) }) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                    )
                }
            }

            if (state.storageStatus !is StorageBridgeStatus.Connected || !state.isDriveSignedIn) {
                item(span = { GridItemSpan(2) }) {
                    SetupHealthBanner(
                        storageStatus = state.storageStatus,
                        isDriveSignedIn = state.isDriveSignedIn,
                        onStartBuiltInPairing = onStartBuiltInPairing,
                        onReconnectDaemon = onReconnectDaemon,
                        onOpenSettings = onOpenSettings
                    )
                }
            }

            if (state.showReloadInsta360Banner) {
                item(span = { GridItemSpan(2) }) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, tint = InstaAmber)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Reload Insta360 App?",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = InstaAmber
                                )
                                Text(
                                    text = "Restart Insta360 so restored or offloaded X6 clips update in its album.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            TextButton(onClick = onDismissReloadBanner) { Text("Later") }
                            Button(onClick = onReloadInsta360) { Text("Reload") }
                        }
                    }
                }
            }

            item(span = { GridItemSpan(2) }) {
                StorageDashboardCard(
                    state = state,
                    onRefresh = onRefresh,
                    onOpenDriveFolderPicker = onOpenDriveFolderPicker,
                    onOffloadAllSynced = onOffloadAllSynced
                )
            }

            item(span = { GridItemSpan(2) }) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ClipFilter.entries) { filter ->
                        FilterChip(
                            selected = state.activeFilter == filter,
                            onClick = { onFilterSelected(filter) },
                            label = { Text(filter.label) }
                        )
                    }
                }
            }

            if (state.filteredClips.isEmpty()) {
                item(span = { GridItemSpan(2) }) {
                    EmptyGalleryPlaceholder(
                        storageStatus = state.storageStatus,
                        onRefresh = onRefresh
                    )
                }
            } else {
                items(state.filteredClips, key = { it.clipId }) { clip ->
                    val isSelected = clip.clipId in state.selectedClipIds
                    ClipGridCard(
                        clip = clip,
                        isSelected = isSelected,
                        selectionActive = state.selectedClipIds.isNotEmpty(),
                        onClick = {
                            if (state.selectedClipIds.isNotEmpty()) {
                                onToggleSelect(clip.clipId)
                            } else {
                                detailClip = clip
                            }
                        },
                        onLongClick = { onToggleSelect(clip.clipId) }
                    )
                }
            }
        }

        if (state.selectedClipIds.isNotEmpty()) {
            val selectedClips = state.allClips.filter { it.clipId in state.selectedClipIds }
            Surface(
                tonalElevation = 8.dp,
                shadowElevation = 12.dp,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(onClick = onClearSelection) {
                        Text("${selectedClips.size} selected")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (selectedClips.any { it.canBackup }) {
                            Button(onClick = { onBackup(selectedClips.filter { it.canBackup }.map { it.clipId }) }) {
                                Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Upload")
                            }
                        }
                        if (!safeMode && selectedClips.any { it.canOffload }) {
                            OutlinedButton(onClick = { onOffload(selectedClips.filter { it.canOffload }.map { it.clipId }) }) {
                                Icon(Icons.Default.CleaningServices, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Offload")
                            }
                        }
                        if (selectedClips.any { it.canRestore }) {
                            Button(
                                colors = ButtonDefaults.buttonColors(containerColor = CloudBlue),
                                onClick = { onRestore(selectedClips.filter { it.canRestore }.map { it.clipId }) }
                            ) {
                                Icon(Icons.Default.CloudDownload, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Restore")
                            }
                        }
                    }
                }
            }
        }
    }

    detailClip?.let { clip ->
        val liveClip = state.allClips.firstOrNull { it.clipId == clip.clipId } ?: clip
        ModalBottomSheet(onDismissRequest = { detailClip = null }) {
            ClipDetailSheetContent(
                clip = liveClip,
                safeModeReadOnly = safeMode,
                driveFolderName = state.settings.driveRootFolderName,
                onBackup = {
                    onBackup(listOf(liveClip.clipId))
                    detailClip = null
                },
                onOffload = {
                    onOffload(listOf(liveClip.clipId))
                    detailClip = null
                },
                onRestore = {
                    onRestore(listOf(liveClip.clipId))
                    detailClip = null
                }
            )
        }
    }
}

@Composable
private fun SetupHealthBanner(
    storageStatus: StorageBridgeStatus,
    isDriveSignedIn: Boolean,
    onStartBuiltInPairing: () -> Unit,
    onReconnectDaemon: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, InstaAmber.copy(alpha = 0.5f)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.WarningAmber, contentDescription = null, tint = InstaAmber)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Setup Checklist (No External Apps Needed)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            val accessText = when (storageStatus) {
                StorageBridgeStatus.PairingRequired ->
                    "1. Tap 'Pair This Phone' below (one-time Wireless Debugging setup built right into this app)."
                is StorageBridgeStatus.PairingListening ->
                    if (storageStatus.detectedPort != null) {
                        "1. Pairing port ${storageStatus.detectedPort} detected! Type the 6-digit code in our notification."
                    } else {
                        "1. Open Wireless debugging → Pair device with pairing code, then enter the code in our notification."
                    }
                StorageBridgeStatus.DaemonStopped ->
                    "1. Helper stopped (phone rebooted). Turn Wireless debugging ON briefly and tap Reconnect."
                StorageBridgeStatus.Connecting -> "1. Starting local gallery helper…"
                is StorageBridgeStatus.Error -> "1. Helper error: ${storageStatus.message}"
                is StorageBridgeStatus.Connected -> "1. Built-in gallery helper connected (Wireless Debugging can be OFF)."
            }
            Text(accessText, style = MaterialTheme.typography.bodySmall)

            if (!isDriveSignedIn) {
                Text(
                    "2. Import your Google Cloud Desktop client_secret.json in Settings and connect Drive.",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (storageStatus) {
                    StorageBridgeStatus.PairingRequired,
                    is StorageBridgeStatus.Error -> {
                        Button(onClick = onStartBuiltInPairing) {
                            Text("Pair This Phone")
                        }
                    }
                    StorageBridgeStatus.DaemonStopped -> {
                        Button(onClick = onReconnectDaemon) {
                            Text("Reconnect")
                        }
                    }
                    else -> Unit
                }
                OutlinedButton(onClick = onOpenSettings) {
                    Text("Setup & Settings")
                }
            }
        }
    }
}

@Composable
private fun StorageDashboardCard(
    state: MainUiState,
    onRefresh: () -> Unit,
    onOpenDriveFolderPicker: () -> Unit,
    onOffloadAllSynced: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Insta360 X6 Gallery",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (state.settings.safeModeReadOnly) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                color = SyncedGreen.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Shield,
                                        contentDescription = null,
                                        tint = SyncedGreen,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        text = "Safe Mode",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SyncedGreen
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        text = "${state.summary.totalClips} clips · Long-press cards to multi-select",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Scan")
                }
            }

            if (state.isDriveSignedIn) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.Default.Folder,
                                contentDescription = null,
                                tint = InstaAmber,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Drive target: ${state.settings.driveRootFolderName}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(onClick = onOpenDriveFolderPicker) {
                            Text("Change")
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MetricStat("On Phone", formatSize(state.summary.localUsedBytes), InstaAmber)
                MetricStat("Synced", formatSize(state.summary.reclaimableBytes), SyncedGreen)
                MetricStat("In Drive", formatSize(state.summary.cloudTotalBytes), CloudBlue)
            }

            if (!state.settings.safeModeReadOnly && state.summary.reclaimableBytes > 0L) {
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onOffloadAllSynced,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Free Up ${formatSize(state.summary.reclaimableBytes)} (Verified Offload)")
                }
            }
        }
    }
}

@Composable
private fun MetricStat(label: String, value: String, accent: Color) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = accent
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClipGridCard(
    clip: MediaClip,
    isSelected: Boolean,
    selectionActive: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        border = if (isSelected) BorderStroke(2.dp, InstaAmber) else null,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                if (clip.thumbnailPath != null && File(clip.thumbnailPath!!).exists()) {
                    AsyncImage(
                        model = File(clip.thumbnailPath!!),
                        contentDescription = clip.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Videocam,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(40.dp)
                            .align(Alignment.Center)
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f)))
                        )
                )

                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    Text(
                        text = when (clip.mediaType) {
                            MediaType.VIDEO_360 -> "360°"
                            MediaType.VIDEO_FREEFRAME -> "FreeFrame"
                            MediaType.PHOTO_360 -> "360° Photo"
                            MediaType.VIDEO_FLAT -> "Video"
                            MediaType.PHOTO_FLAT -> "Photo"
                            MediaType.OTHER -> "File"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                if (selectionActive) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = if (isSelected) InstaAmber else Color.White.copy(alpha = 0.4f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(22.dp)
                    )
                } else {
                    SyncStatusBadge(
                        state = clip.syncState,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                    )
                }

                Text(
                    text = "${formatSize(clip.totalSizeBytes)} · ${clip.files.size} files",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                )
            }

            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = clip.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = formatDate(clip.captureTimeMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SyncStatusBadge(state: SyncState, modifier: Modifier = Modifier) {
    val (icon, tint) = when (state) {
        SyncState.LOCAL_ONLY -> Icons.Default.PhoneAndroid to InstaAmber
        SyncState.SYNCED -> Icons.Default.CloudDone to SyncedGreen
        SyncState.CLOUD_ONLY -> Icons.Default.Cloud to CloudBlue
        SyncState.UPLOADING -> Icons.Default.CloudUpload to InstaAmber
        SyncState.DOWNLOADING -> Icons.Default.CloudDownload to CloudBlue
        SyncState.ERROR -> Icons.Default.ErrorOutline to ErrorRed
    }
    Surface(
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.72f),
        modifier = modifier
    ) {
        Icon(
            imageVector = icon,
            contentDescription = state.name,
            tint = tint,
            modifier = Modifier
                .padding(5.dp)
                .size(16.dp)
        )
    }
}

@Composable
private fun ClipDetailSheetContent(
    clip: MediaClip,
    safeModeReadOnly: Boolean,
    driveFolderName: String,
    onBackup: () -> Unit,
    onOffload: () -> Unit,
    onRestore: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = clip.displayName,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "${formatDate(clip.captureTimeMs)} · ${formatSize(clip.totalSizeBytes)} · ${clip.syncState.name}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = "Upload destination: Google Drive / $driveFolderName",
            style = MaterialTheme.typography.labelSmall,
            color = InstaAmber
        )

        if (!clip.lastError.isNullOrBlank()) {
            Text(
                text = "Last error: ${clip.lastError}",
                style = MaterialTheme.typography.bodySmall,
                color = ErrorRed
            )
        }

        HorizontalDivider()

        Text(
            text = "Clip Bundle Files (${clip.files.size})",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )

        clip.files.forEach { file ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = file.fileName,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${file.role.name} · ${formatSize(file.effectiveSizeBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (file.isVerifiedOnDrive) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = "MD5 Verified",
                        tint = SyncedGreen,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        HorizontalDivider()

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (clip.canBackup) {
                Button(onClick = onBackup, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.CloudUpload, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Upload to Drive")
                }
            }
            if (clip.canOffload) {
                val needsFreshMd5 = !clip.files.all { it.isVerifiedOnDrive }
                OutlinedButton(
                    enabled = !safeModeReadOnly,
                    onClick = onOffload,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CleaningServices, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            safeModeReadOnly -> "Offload (Safe Mode)"
                            needsFreshMd5 -> "Verify & Offload"
                            else -> "Offload"
                        }
                    )
                }
            }
            if (clip.canRestore) {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = CloudBlue),
                    onClick = onRestore,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.CloudDownload, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Restore to Insta360")
                }
            }
        }
    }
}

@Composable
private fun EmptyGalleryPlaceholder(
    storageStatus: StorageBridgeStatus,
    onRefresh: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Videocam,
                contentDescription = null,
                tint = InstaAmber,
                modifier = Modifier.size(44.dp)
            )
            Text(
                text = "No Insta360 clips found yet",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            val hint = if (storageStatus is StorageBridgeStatus.Connected) {
                "Download footage from your Insta360 X6 into the Insta360 app, or connect Google Drive to view cloud clips."
            } else {
                "Complete the built-in Wireless Debugging setup in Settings so this app can inspect Android/data/com.arashivision.insta360akiko/."
            }
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(onClick = onRefresh) {
                Text("Scan Now")
            }
        }
    }
}

internal fun formatSize(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    if (gb >= 1.0) return String.format(Locale.US, "%.2f GB", gb)
    val mb = bytes / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}

private fun formatDate(epochMs: Long): String {
    if (epochMs <= 0L) return "Unknown date"
    val fmt = SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}
