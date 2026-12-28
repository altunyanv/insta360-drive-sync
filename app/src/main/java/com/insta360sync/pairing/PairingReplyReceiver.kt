package com.insta360sync.pairing

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.insta360sync.core.storage.InstaStorageBridge
import com.insta360sync.core.sync.SyncOrchestrator
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Receives the 6-digit Wireless Debugging pairing code typed directly into our notification,
 * completes pairing + starts our local helper daemon, and refreshes the Insta360 X6 gallery.
 */
@AndroidEntryPoint
class PairingReplyReceiver : BroadcastReceiver() {

    @Inject
    lateinit var storageBridge: InstaStorageBridge

    @Inject
    lateinit var pairingNotifications: WirelessPairingNotificationManager

    @Inject
    lateinit var orchestrator: SyncOrchestrator

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != WirelessPairingNotificationManager.ACTION_SUBMIT_PAIRING_CODE) return

        val results = RemoteInput.getResultsFromIntent(intent) ?: return
        val code = results.getCharSequence(WirelessPairingNotificationManager.KEY_PAIRING_CODE)
            ?.toString()
            ?.trim()
            .orEmpty()
        val port = intent.getIntExtra(WirelessPairingNotificationManager.EXTRA_PAIRING_PORT, -1)
            .takeIf { it > 0 }

        val pendingResult = goAsync()
        pairingNotifications.showPairingInProgress()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                storageBridge.pairAndConnect(pairingCode = code, manualPort = port)
                    .onSuccess {
                        pairingNotifications.showConnectedSuccess()
                        runCatching { orchestrator.reconcileCatalog() }
                    }
                    .onFailure { err ->
                        pairingNotifications.showPairingError(
                            err.message ?: "Pairing failed. Open Wireless debugging and retry."
                        )
                    }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
