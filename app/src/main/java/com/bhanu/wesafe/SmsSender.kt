package com.bhanu.wesafe

import android.content.Context
import android.os.Build
import android.telephony.SmsManager
import android.util.Log

object SmsSender {
    /** Sends [text] to every number. Returns how many numbers were handed to the phone's SMS system. */
    fun send(ctx: Context, numbers: List<String>, text: String): Int {
        @Suppress("DEPRECATION")
        val sms: SmsManager =
            if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
            else SmsManager.getDefault()

        var sent = 0
        for (number in numbers) {
            try {
                val parts = sms.divideMessage(text)
                if (parts.size > 1) {
                    sms.sendMultipartTextMessage(number, null, parts, null, null)
                } else {
                    sms.sendTextMessage(number, null, text, null, null)
                }
                sent++
            } catch (e: Exception) {
                Log.e("WeSafe", "SMS to $number failed", e)
            }
        }
        return sent
    }
}
