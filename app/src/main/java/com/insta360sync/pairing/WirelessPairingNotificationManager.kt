package com.insta360sync.pairing

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.insta360sync.MainActivity
import com.insta360sync.core.storage.InstaStorageBridge

/**
 * Manages the interactive notification with inline 6-digit pairing code input so users can
 * pair Wireless Debugging directly from Android's notification shade without leaving Settings.
 */
class WirelessPairingNotificationManager(
    private val context: Context,
    private val storageBridge: InstaStorageBridge
) {
    private val nm: NotificationManager
        get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun startGuidedPairing() {
        ensureChannel()
        showWaitingNotification()
        storageBridge.startPairingDiscovery { port ->
            showCodeEntryNotification(port)
        }
    }

    fun stopGuidedPairing() {
        storageBridge.stopPairingDiscovery()
        nm.cancel(NOTIFICATION_ID)
    }

    fun showPairingInProgress() {
        ensureChannel()
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Pairing & starting helper…")
            .setContentText("Connecting to Wireless Debugging and starting local gallery helper.")
            .setOngoing(true)
            .setProgress(0, 0, true)
            .build()
        nm.notify(NOTIFICATION_ID, notif)
    }

    fun showConnectedSuccess() {
        ensureChannel()
        val openAppIntent = PendingIntent.getActivity(
            context,
            101,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Insta360 Gallery Access Ready!")
            .setContentText("Connected! You can turn Wireless Debugging OFF now. Tap to open app.")
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)
            .build()
        nm.notify(NOTIFICATION_ID, notif)
    }

    fun showPairingError(message: String) {
        ensureChannel()
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Pairing failed — try again")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID, notif)
    }

    private fun showWaitingNotification() {
        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Searching for Wireless Debugging…")
            .setContentText("Turn ON Wireless debugging, then tap 'Pair device with pairing code'.")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "In Developer options: turn ON Wireless debugging, then tap 'Pair device with pairing code'. " +
                        "This notification will switch to a code input box automatically."
                )
            )
            .setOngoing(true)
            .build()
        nm.notify(NOTIFICATION_ID, notif)
    }

    private fun showCodeEntryNotification(port: Int) {
        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel("Enter 6-digit pairing code")
            .build()

        val replyIntent = Intent(context, PairingReplyReceiver::class.java).apply {
            action = ACTION_SUBMIT_PAIRING_CODE
            putExtra(EXTRA_PAIRING_PORT, port)
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            context,
            202,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )

        val replyAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "Enter pairing code",
            replyPendingIntent
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Pairing service found (port $port)")
            .setContentText("Tap 'Enter pairing code' below and type the 6-digit code.")
            .addAction(replyAction)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        nm.notify(NOTIFICATION_ID, notif)
    }

    private fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Wireless Debugging Pairing",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "One-time Wireless Debugging pairing code input for Insta360 gallery access."
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "insta360_wireless_pairing"
        const val NOTIFICATION_ID = 3605
        const val ACTION_SUBMIT_PAIRING_CODE = "com.insta360sync.action.SUBMIT_PAIRING_CODE"
        const val KEY_PAIRING_CODE = "key_pairing_code"
        const val EXTRA_PAIRING_PORT = "extra_pairing_port"
    }
}
