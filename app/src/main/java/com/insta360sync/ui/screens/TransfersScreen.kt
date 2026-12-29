package com.insta360sync.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.insta360sync.core.model.SyncState
import com.insta360sync.core.model.TransferDirection
import com.insta360sync.ui.MainUiState
import com.insta360sync.ui.theme.CloudBlue
import com.insta360sync.ui.theme.ErrorRed
import com.insta360sync.ui.theme.InstaAmber

@Composable
fun TransfersScreen(
    state: MainUiState,
    onCancelTransfers: () -> Unit,
    onRetryClip: (String) -> Unit
) {
    val failedClips = state.allClips.filter { it.syncState == SyncState.ERROR }

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Text(
                text = "Transfer Queue",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
        }

        val active = state.activeTransfer
        if (active != null) {
            item {
                val isIndeterminate = active.phaseLabel.contains("MD5", ignoreCase = true) ||
                    active.phaseLabel.contains("Preparing", ignoreCase = true)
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = if (active.direction == TransferDirection.UPLOAD) {
                                        Icons.Default.CloudUpload
                                    } else {
                                        Icons.Default.CloudDownload
                                    },
                                    contentDescription = null,
                                    tint = if (active.direction == TransferDirection.UPLOAD) InstaAmber else CloudBlue
                                )
                                Column {
                                    Text(
                                        text = active.fileName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (active.phaseLabel.isNotBlank()) {
                                        Text(
                                            text = active.phaseLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = InstaAmber
                                        )
                                    }
                                }
                            }
                            Text(
                                text = when {
                                    active.phaseLabel.contains("MD5", ignoreCase = true) -> "MD5…"
                                    isIndeterminate -> "…"
                                    else -> "${(active.fraction * 100).toInt()}%"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (isIndeterminate) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(
                                progress = { active.fraction },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val detailText = when {
                                active.phaseLabel.contains("MD5", ignoreCase = true) ->
                                    "Computing MD5 checksum (${formatSize(active.totalBytes)})..."
                                isIndeterminate ->
                                    "Starting upload (${formatSize(active.totalBytes)})..."
                                else ->
                                    "${formatSize(active.bytesTransferred)} / ${formatSize(active.totalBytes)} · ${formatSize(active.bytesPerSecond)}/s"
                            }
                            Text(
                                text = detailText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = onCancelTransfers) {
                                Icon(Icons.Default.PauseCircle, null)
                                Spacer(Modifier.width(4.dp))
                                Text("Pause")
                            }
                        }
                    }
                }
            }
        } else if (state.queueSummary.hasPendingWork) {
            item {
                val waitReason = buildList {
                    if (state.settings.wifiOnly) add("Unmetered Wi-Fi (turn off in Settings to allow LTE)")
                    if (state.settings.chargingOnly) add("Charger connected (turn off in Settings)")
                }.joinToString(" & ")
                val pendingCount = state.queueSummary.runningCount +
                    state.queueSummary.enqueuedCount +
                    state.queueSummary.blockedCount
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Schedule, contentDescription = null, tint = InstaAmber)
                            Text(
                                text = if (state.queueSummary.runningCount > 0) {
                                    "Starting transfer…"
                                } else {
                                    "Queued ($pendingCount job${if (pendingCount == 1) "" else "s"} waiting)"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = if (waitReason.isNotBlank() && state.queueSummary.runningCount == 0) {
                                "Waiting for: $waitReason"
                            } else {
                                "Background worker is starting up…"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(onClick = onCancelTransfers) {
                            Icon(Icons.Default.PauseCircle, null)
                            Spacer(Modifier.width(4.dp))
                            Text("Cancel Queue")
                        }
                    }
                }
            }
        } else {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "No active transfers",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Multi-GB Insta360 X6 uploads and restores run as resumable 8 MB chunked transfers in the background.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        if (failedClips.isNotEmpty() || !state.queueSummary.lastWorkerError.isNullOrBlank()) {
            item {
                Text(
                    text = "Failed Transfers",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ErrorRed,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            if (failedClips.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = ErrorRed)
                            Text(
                                text = state.queueSummary.lastWorkerError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = ErrorRed
                            )
                        }
                    }
                }
            } else {
                items(failedClips, key = { "err_${it.clipId}" }) { clip ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = ErrorRed)
                                Text(
                                    text = clip.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(onClick = { onRetryClip(clip.clipId) }) {
                                    Icon(Icons.Default.Refresh, contentDescription = null)
                                    Spacer(Modifier.width(4.dp))
                                    Text("Retry")
                                }
                            }
                            Text(
                                text = clip.lastError ?: state.queueSummary.lastWorkerError ?: "Upload failed",
                                style = MaterialTheme.typography.bodySmall,
                                color = ErrorRed
                            )
                        }
                    }
                }
            }
        }

        if (state.transferSessions.isNotEmpty()) {
            item {
                Text(
                    text = "Saved Resumable Sessions",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            items(state.transferSessions, key = { it.clipFileId }) { session ->
                val pct = if (session.totalBytes > 0L) {
                    ((session.bytesTransferred.toFloat() / session.totalBytes) * 100).toInt()
                } else 0
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = session.fileName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "${session.direction} · ${session.status} · ${formatSize(session.bytesTransferred)} / ${formatSize(session.totalBytes)} ($pct%)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
