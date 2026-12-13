package com.example.otpforwarder

import android.app.Notification
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.os.PowerManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class OtpNotificationListener : NotificationListenerService() {
    private val TAG = "OtpNotificationListener"
    private var serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.d(TAG, "NotificationListener connected and actively listening.")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Log.w(TAG, "NotificationListener disconnected; requesting rebind.")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                requestRebind(ComponentName(this, OtpNotificationListener::class.java))
            } catch (e: Exception) {
                Log.e(TAG, "Failed to request rebind", e)
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return
        if (sbn.packageName == packageName) return // Ignore self-notifications to prevent loop

        val notification = sbn.notification ?: return
        // Skip ongoing background service notifications and group summary headers ("2 new messages")
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: extras.getString(Notification.EXTRA_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: ""

        // Extract latest message from MessagingStyle (Google Messages / WhatsApp / modern Android)
        var latestMessagingText = ""
        var messagingSender = ""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            @Suppress("DEPRECATION")
            val messagesParcelables: Array<Parcelable>? = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (!messagesParcelables.isNullOrEmpty()) {
                val lastBundle = messagesParcelables.lastOrNull() as? Bundle
                if (lastBundle != null) {
                    latestMessagingText = lastBundle.getCharSequence("text")?.toString()?.trim() ?: ""
                    messagingSender = lastBundle.getCharSequence("sender")?.toString()?.trim() ?: ""
                    if (messagingSender.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        @Suppress("DEPRECATION")
                        val person = lastBundle.getParcelable<Person>("sender_person")
                        messagingSender = person?.name?.toString()?.trim() ?: ""
                    }
                }
            }
        }

        if (title.isBlank() || title.equals("Messages", ignoreCase = true)) {
            if (messagingSender.isNotBlank()) {
                title = messagingSender
            }
        }

        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: ""
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
            ?.lastOrNull() ?: ""
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim() ?: ""
        val ticker = notification.tickerText?.toString()?.trim() ?: ""

        val fullContent = when {
            latestMessagingText.isNotBlank() -> latestMessagingText
            bigText.isNotBlank() -> bigText
            text.isNotBlank() -> text
            textLines.isNotBlank() -> textLines
            ticker.isNotBlank() -> ticker
            subText.isNotBlank() -> subText
            else -> ""
        }

        if (fullContent.isBlank()) return
        if (isNoisePlaceholder(fullContent)) {
            Log.d(TAG, "Ignoring noise/placeholder notification: $fullContent")
            return
        }

        Log.d(TAG, "Notification received from pkg: ${sbn.packageName}, Title: $title, Text: $fullContent")

        // Acquire Partial WakeLock to force CPU and network to stay awake in deep sleep
        val powerManager = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "OtpForwarder:NotificationWakeLock"
        )
        try {
            wakeLock?.acquire(25000) // Keep awake for up to 25 seconds (covers retries)
        } catch (e: Exception) {
            Log.e(TAG, "Error acquiring WakeLock in NotificationListener", e)
        }

        // Dispatch via central engine
        serviceScope.launch {
            try {
                val wasForwarded = OtpDispatcher.dispatch(applicationContext, title, fullContent)

                // Feature: Auto-Clear SMS Notification (Removes notification popup from screen upon forwarding)
                if (wasForwarded) {
                    val prefs = PrefsHelper.getPrefs(applicationContext)
                    val autoClear = prefs.getBoolean("auto_clear_sms_notification", false)
                    if (autoClear) {
                        try {
                            cancelNotification(sbn.key)
                            Log.d(TAG, "Successfully auto-cleared notification for ${sbn.packageName} (${sbn.key})")
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to auto-clear notification: ${e.message}")
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in NotificationListener dispatch", e)
            } finally {
                try {
                    if (wakeLock?.isHeld == true) {
                        wakeLock.release()
                    }
                } catch (ignored: Exception) {}
            }
        }
    }

    private fun isNoisePlaceholder(text: String): Boolean {
        val lower = text.trim().lowercase()
        if (Regex("""\b\d{4,8}\b""").containsMatchIn(lower)) return false
        return lower.matches(Regex("""^\d+\s+new\s+messages?$""")) ||
            lower.contains("checking for new messages") ||
            lower.contains("messages is doing work") ||
            lower.contains("waiting for connection") ||
            lower.contains("chat features connected") ||
            lower.contains("sensitive notification content hidden") ||
            lower == "contents hidden" ||
            lower == "new message" ||
            lower == "new messages"
    }

    companion object {
        fun requestRebindIfPermitted(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                    if (flat != null && flat.contains(context.packageName)) {
                        requestRebind(ComponentName(context, OtpNotificationListener::class.java))
                    }
                } catch (e: Exception) {
                    Log.e("OtpNotificationListener", "requestRebindIfPermitted failed", e)
                }
            }
        }
    }
}
