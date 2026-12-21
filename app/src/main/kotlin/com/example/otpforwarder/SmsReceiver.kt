package com.example.otpforwarder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Telephony
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SmsReceiver : BroadcastReceiver() {
    private val TAG = "SmsReceiver"

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        // Group multipart PDUs by sender so long SMS bodies are never split
        val groupedBySender = linkedMapOf<String, StringBuilder>()
        for (sms in messages) {
            val sender = sms.originatingAddress?.trim().orEmpty()
            val body = sms.messageBody.orEmpty()
            if (body.isNotEmpty()) {
                groupedBySender.getOrPut(sender) { StringBuilder() }.append(body)
            }
        }

        if (groupedBySender.isEmpty()) return

        val appContext = context.applicationContext
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "OtpForwarder:SmsReceiverWakeLock"
        )
        try {
            wakeLock?.acquire(25000)
        } catch (e: Exception) {
            Log.e(TAG, "Error acquiring WakeLock in SmsReceiver", e)
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                for ((sender, bodyBuilder) in groupedBySender) {
                    val fullBody = bodyBuilder.toString().trim()
                    if (fullBody.isNotEmpty()) {
                        Log.d(TAG, "SMS received from $sender: $fullBody")
                        OtpDispatcher.dispatch(appContext, sender, fullBody)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error dispatching SMS in SmsReceiver", e)
            } finally {
                try {
                    if (wakeLock?.isHeld == true) {
                        wakeLock.release()
                    }
                } catch (ignored: Exception) {}
                try {
                    pendingResult.finish()
                } catch (ignored: Exception) {}
            }
        }
    }
}
