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
    @Volatile var testTransfer: Boolean = false
    @Volatile var photosReceived: Int = 0
    @Volatile var photosUploaded: Int = 0
    @Volatile var photosPending: Int = 0
    @Volatile var listener: (() -> Unit)? = null

    private var activeSessionPrefix: String = ""
    private val recent = ArrayList<String>()
    private val main: Handler? by lazy {
        try {
            Looper.getMainLooper()?.let { Handler(it) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun changed() {
        val l = listener ?: return
        val h = main
        if (h != null) h.post { listener?.invoke() } else l.invoke()
    }

    fun showConnection(text: String) {
        connection = text
        changed()
    }

    fun markBand(connected: Boolean) {
        bandConnected = connected
        changed()
    }

    @Synchronized
    fun startSession(prefix: String, isEmergency: Boolean) {
        activeSessionPrefix = prefix
        emergency = isEmergency
        testTransfer = !isEmergency
        photosReceived = 0
        photosUploaded = 0
        changed()
    }

    @Synchronized
    fun clearSession() {
        emergency = false
        testTransfer = false
        changed()
    }

    fun markEmergency(active: Boolean) {
        if (active) {
            startSession("", isEmergency = true)
        } else {
            clearSession()
        }
    }

    @Synchronized
    fun event(text: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        recent.add(0, "$time   $text")
        while (recent.size > 40) recent.removeAt(recent.size - 1)
        try {
            Log.i("WeSafe", text)
        } catch (_: Throwable) {
        }
        changed()
    }

    @Synchronized
    fun recentText(count: Int): String {
        if (recent.isEmpty()) return "Nothing yet. Events from your band will show up here."
        return recent.take(count).joinToString("\n")
    }

    @Synchronized
    fun photoReceived(fileName: String = "") {
        if (activeSessionPrefix.isEmpty() || fileName.isEmpty() || fileName.startsWith(activeSessionPrefix)) {
            photosReceived++
        }
        changed()
    }

    @Synchronized
    fun photoUploaded(fileName: String = "") {
        if (activeSessionPrefix.isEmpty() || fileName.isEmpty() || fileName.startsWith(activeSessionPrefix)) {
            photosUploaded++
        }
        changed()
    }

    fun setPendingCount(count: Int) {
        photosPending = count.coerceAtLeast(0)
        changed()
    }

    @Synchronized
    fun resetForTest() {
        connection = "Protection is off"
        bandConnected = false
        emergency = false
        testTransfer = false
        photosReceived = 0
        photosUploaded = 0
        photosPending = 0
        activeSessionPrefix = ""
        recent.clear()
        listener = null
    }
}
