package com.insta360sync.core.sync

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.insta360sync.core.database.SyncPreferencesRepository
import com.insta360sync.core.model.TransferDirection
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

data class TransferQueueSummary(
    val runningCount: Int = 0,
    val enqueuedCount: Int = 0,
    val blockedCount: Int = 0,
    val lastWorkerError: String? = null
) {
    val hasPendingWork: Boolean
        get() = runningCount > 0 || enqueuedCount > 0 || blockedCount > 0
}

@HiltWorker
class ClipTransferWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val orchestrator: SyncOrchestrator
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureNotificationChannel()
        return createForegroundInfo("Preparing Insta360 sync…", 0, 100, true)
    }

    override suspend fun doWork(): Result {
        val action = inputData.getString(KEY_ACTION) ?: return Result.failure()
        val clipIds = inputData.getStringArray(KEY_CLIP_IDS)?.toList().orEmpty()

        ensureNotificationChannel()
        safeSetForeground(createForegroundInfo("Preparing Insta360 sync…", 0, 100, true))

        var anyFailure = false
        var lastError: String? = null

        try {
            when (action) {
                ACTION_RECONCILE -> {
                    val res = orchestrator.reconcileCatalog()
                    if (res is SyncActionResult.Failure) {
                        anyFailure = true
                        lastError = res.reason
                    }
                }
                ACTION_BACKUP -> {
                    for (clipId in clipIds) {
                        val res = orchestrator.backupClip(clipId) { progress ->
                            val isIndeterminate = progress.phaseLabel.contains("MD5", ignoreCase = true) ||
                                progress.phaseLabel.contains("Preparing", ignoreCase = true)
                            val pct = (progress.fraction * 100).toInt()
                            val label = if (isIndeterminate) {
                                "${progress.phaseLabel}: ${progress.fileName}"
                            } else {
                                "Uploading ${progress.fileName} ($pct%)"
                            }
                            safeSetForeground(createForegroundInfo(label, pct, 100, isIndeterminate))
                        }
                        if (res is SyncActionResult.Failure) {
                            anyFailure = true
                            lastError = res.reason
                        }
                    }
                }
                ACTION_OFFLOAD -> {
                    for (clipId in clipIds) {
                        safeSetForeground(createForegroundInfo("Verifying MD5 & offloading clip…", 0, 100, true))
                        val res = orchestrator.offloadClip(clipId) { progress ->
                            safeSetForeground(
                                createForegroundInfo("${progress.phaseLabel}: ${progress.fileName}", 0, 100, true)
                            )
                        }
                        if (res is SyncActionResult.Failure) {
                            anyFailure = true
                            lastError = res.reason
                        }
                    }
                }
                ACTION_RESTORE -> {
                    for (clipId in clipIds) {
                        val res = orchestrator.restoreClip(clipId) { progress ->
                            val isVerifying = progress.phaseLabel.contains("MD5", ignoreCase = true)
                            val pct = (progress.fraction * 100).toInt()
                            val label = if (isVerifying) {
                                "${progress.phaseLabel}: ${progress.fileName}"
                            } else {
                                val verb = if (progress.direction == TransferDirection.DOWNLOAD) "Restoring" else "Syncing"
                                "$verb ${progress.fileName} ($pct%)"
                            }
                            safeSetForeground(createForegroundInfo(label, pct, 100, isVerifying))
                        }
                        if (res is SyncActionResult.Failure) {
                            anyFailure = true
                            lastError = res.reason
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            anyFailure = true
            lastError = t.message ?: t.javaClass.simpleName
        }

        return if (anyFailure) {
            Result.failure(
                Data.Builder()
                    .putString(KEY_ERROR, lastError ?: "Sync encountered an error")
                    .build()
            )
        } else {
            Result.success()
        }
    }

    private suspend fun safeSetForeground(info: ForegroundInfo) {
        // Guard against Android 14+ background FGS restrictions so transfers never crash the process
        runCatching { setForeground(info) }
    }

    private fun createForegroundInfo(
        contentText: String,
        progress: Int,
        max: Int,
        indeterminate: Boolean
    ): ForegroundInfo {
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Insta360 Drive Sync")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(max, progress, indeterminate)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Insta360 Cloud Transfers",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows progress for resumable Insta360 X6 uploads and restores."
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val KEY_ACTION = "action"
        const val KEY_CLIP_IDS = "clip_ids"
        const val KEY_ERROR = "error"

        const val ACTION_RECONCILE = "reconcile"
        const val ACTION_BACKUP = "backup"
        const val ACTION_OFFLOAD = "offload"
        const val ACTION_RESTORE = "restore"

        private const val CHANNEL_ID = "insta360_sync_transfers"
        private const val NOTIFICATION_ID = 3602
    }
}

class SyncWorkScheduler(
    private val context: Context,
    private val prefsRepo: SyncPreferencesRepository
) {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    fun observeQueueSummary(): Flow<TransferQueueSummary> =
        workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_TRANSFER_WORK).map { infos ->
            val running = infos.count { it.state == WorkInfo.State.RUNNING }
            val enqueued = infos.count { it.state == WorkInfo.State.ENQUEUED }
            val blocked = infos.count { it.state == WorkInfo.State.BLOCKED }
            val lastErr = infos.lastOrNull { it.state == WorkInfo.State.FAILED }
                ?.outputData
                ?.getString(ClipTransferWorker.KEY_ERROR)
            TransferQueueSummary(
                runningCount = running,
                enqueuedCount = enqueued,
                blockedCount = blocked,
                lastWorkerError = lastErr
            )
        }

    suspend fun enqueueBackup(clipIds: List<String>) {
        if (clipIds.isEmpty()) return
        val settings = prefsRepo.getCurrentSettings()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(settings.chargingOnly)
            .build()

        val req = OneTimeWorkRequestBuilder<ClipTransferWorker>()
            .setConstraints(constraints)
            .setInputData(
                Data.Builder()
                    .putString(ClipTransferWorker.KEY_ACTION, ClipTransferWorker.ACTION_BACKUP)
                    .putStringArray(ClipTransferWorker.KEY_CLIP_IDS, clipIds.toTypedArray())
                    .build()
            )
            .build()

        val policy = chooseEnqueuePolicy()
        workManager.enqueueUniqueWork(UNIQUE_TRANSFER_WORK, policy, req)
    }

    suspend fun enqueueRestore(clipIds: List<String>) {
        if (clipIds.isEmpty()) return
        val settings = prefsRepo.getCurrentSettings()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()

        val req = OneTimeWorkRequestBuilder<ClipTransferWorker>()
            .setConstraints(constraints)
            .setInputData(
                Data.Builder()
                    .putString(ClipTransferWorker.KEY_ACTION, ClipTransferWorker.ACTION_RESTORE)
                    .putStringArray(ClipTransferWorker.KEY_CLIP_IDS, clipIds.toTypedArray())
                    .build()
            )
            .build()

        val policy = chooseEnqueuePolicy()
        workManager.enqueueUniqueWork(UNIQUE_TRANSFER_WORK, policy, req)
    }

    fun enqueueOffload(clipIds: List<String>) {
        if (clipIds.isEmpty()) return
        val req = OneTimeWorkRequestBuilder<ClipTransferWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setInputData(
                Data.Builder()
                    .putString(ClipTransferWorker.KEY_ACTION, ClipTransferWorker.ACTION_OFFLOAD)
                    .putStringArray(ClipTransferWorker.KEY_CLIP_IDS, clipIds.toTypedArray())
                    .build()
            )
            .build()

        workManager.enqueueUniqueWork(UNIQUE_TRANSFER_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    fun cancelAllTransfers() {
        workManager.cancelUniqueWork(UNIQUE_TRANSFER_WORK)
    }

    /**
     * If a transfer is actively running, append the new request behind it.
     * If no worker is currently running (e.g. a previous job is stuck ENQUEUED waiting for old
     * Wi-Fi-only constraints), REPLACE so the new manual request runs immediately under current settings.
     */
    private suspend fun chooseEnqueuePolicy(): ExistingWorkPolicy = withContext(Dispatchers.IO) {
        val hasRunning = runCatching {
            workManager.getWorkInfosForUniqueWork(UNIQUE_TRANSFER_WORK)
                .get()
                .any { it.state == WorkInfo.State.RUNNING }
        }.getOrDefault(false)
        if (hasRunning) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
    }

    companion object {
        private const val UNIQUE_TRANSFER_WORK = "insta360_drive_sync_queue"
    }
}
