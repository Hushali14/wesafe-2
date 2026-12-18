package com.bhanu.wesafe

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Tiny shared state so the background service can tell the screen what is happening. */
object AppState {
    @Volatile var connection: String = "Protection is off"
    @Volatile var bandConnected: Boolean = false
    @Volatile var emergency: Boolean = false
    @Volatile var photosReceived: Int = 0
    @Volatile var photosUploaded: Int = 0
    @Volatile var listener: (() -> Unit)? = null

    private val recent = ArrayList<String>()
    private val main = Handler(Looper.getMainLooper())

    private fun changed() {
        main.post { listener?.invoke() }
    }

    fun showConnection(text: String) {
        connection = text
        changed()
    }

    fun markBand(connected: Boolean) {
        bandConnected = connected
        changed()
    }

    fun markEmergency(active: Boolean) {
        emergency = active
        if (active) {
            photosReceived = 0
            photosUploaded = 0
        }
        changed()
    }

    @Synchronized
    fun event(text: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        recent.add(0, "$time   $text")
        while (recent.size > 40) recent.removeAt(recent.size - 1)
        Log.i("WeSafe", text)
        changed()
    }

    @Synchronized
    fun recentText(count: Int): String {
        if (recent.isEmpty()) return "Nothing yet. Events from your band will show up here."
        return recent.take(count).joinToString("\n")
    }

    @Synchronized
    fun photoReceived() {
        photosReceived++
        changed()
    }

    @Synchronized
    fun photoUploaded() {
        photosUploaded++
        changed()
    }
}
