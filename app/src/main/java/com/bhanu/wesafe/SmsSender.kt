package com.bhanu.wesafe

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("MissingPermission")
object SmsSender {
    private const val ACTION_SMS_SENT = "com.bhanu.wesafe.SMS_SENT"
    private const val EXTRA_NUMBER = "number"
    private const val EXTRA_LAST_PART = "last_part"

    private val reqIds = AtomicInteger(1000)
    @Volatile private var receiverRegistered = false

    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val number = intent.getStringExtra(EXTRA_NUMBER) ?: "contact"
            val lastPart = intent.getBooleanExtra(EXTRA_LAST_PART, true)
            val code = resultCode
            if (code == Activity.RESULT_OK) {
                if (lastPart) {
                    AppState.event("SMS delivered to carrier ($number)")
                }
            } else {
                val reason = when (code) {
                    SmsManager.RESULT_ERROR_RADIO_OFF -> "airplane mode / radio off"
                    SmsManager.RESULT_ERROR_NO_SERVICE -> "no cellular service"
                    SmsManager.RESULT_ERROR_NULL_PDU -> "bad SMS PDU"
                    SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "carrier/SIM error"
                    else -> "error code $code"
                }
                AppState.event("SMS failed for $number ($reason)")
            }
        }
    }

    @Synchronized
    private fun ensureReceiver(ctx: Context) {
        if (receiverRegistered) return
        val appCtx = ctx.applicationContext
        val filter = IntentFilter(ACTION_SMS_SENT)
        if (Build.VERSION.SDK_INT >= 33) {
            appCtx.registerReceiver(sentReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            appCtx.registerReceiver(sentReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun sentIntent(ctx: Context, number: String, lastPart: Boolean): PendingIntent {
        val intent = Intent(ACTION_SMS_SENT)
            .setPackage(ctx.packageName)
            .putExtra(EXTRA_NUMBER, number)
            .putExtra(EXTRA_LAST_PART, lastPart)
        return PendingIntent.getBroadcast(
            ctx.applicationContext,
            reqIds.incrementAndGet(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    /** Sends [text] to every number. Returns how many numbers were handed to the phone's SMS system. */
    fun send(ctx: Context, numbers: List<String>, text: String): Int {
        ensureReceiver(ctx)
        @Suppress("DEPRECATION")
        val sms: SmsManager? =
            if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
            else SmsManager.getDefault()
        if (sms == null) {
            AppState.event("SMS service unavailable on this device")
            return 0
        }

        var sent = 0
        for (number in numbers) {
            try {
                val parts = sms.divideMessage(text)
                if (parts.size > 1) {
                    val sentIntents = ArrayList<PendingIntent>(parts.size)
                    for (i in parts.indices) {
                        sentIntents.add(sentIntent(ctx, number, i == parts.lastIndex))
                    }
                    sms.sendMultipartTextMessage(number, null, parts, sentIntents, null)
                } else {
                    sms.sendTextMessage(number, null, text, sentIntent(ctx, number, true), null)
                }
                sent++
            } catch (e: Exception) {
                Log.e("WeSafe", "SMS to $number failed", e)
                AppState.event("SMS to $number failed: ${e.message}")
            }
        }
        return sent
    }
}
