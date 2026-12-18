package com.bhanu.wesafe

import android.content.Context
import android.util.Base64
import android.util.Log
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Uploads saved photos to Google Drive through your Apps Script web app
 * (see apps_script/Code.gs). Uploaded photos are moved into emergency_images/uploaded/.
 */
class CloudUploader(private val ctx: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true) // Apps Script answers with a redirect to the result page
        .build()

    private val executor = Executors.newSingleThreadExecutor()
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun enqueue(file: File) {
        if (Prefs.scriptUrl(ctx).isBlank()) return // Drive upload not configured: photos stay on the phone
        if (!inFlight.add(file.absolutePath)) return
        executor.execute {
            try {
                upload(file)
            } finally {
                inFlight.remove(file.absolutePath)
            }
        }
    }

    /** Re-tries every photo still waiting in [dir] (not yet moved to uploaded/). */
    fun retryPending(dir: File) {
        dir.listFiles { f -> f.isFile && f.name.endsWith(".jpg", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?.forEach { enqueue(it) }
    }

    private fun upload(file: File) {
        val url = Prefs.scriptUrl(ctx)
        if (url.isBlank() || !file.exists()) return

        val encoded = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        val body = FormBody.Builder()
            .add("filename", file.name)
            .add("file", encoded)
            .build()
        val request = try {
            Request.Builder().url(url).post(body).build()
        } catch (e: IllegalArgumentException) {
            AppState.event("Drive URL is not valid - check it in settings")
            return
        }

        for (attempt in 1..3) {
            try {
                client.newCall(request).execute().use { response ->
                    val text = response.body?.string() ?: ""
                    if (response.isSuccessful && text.contains("\"success\"")) {
                        val doneDir = File(file.parentFile, "uploaded").apply { mkdirs() }
                        file.renameTo(File(doneDir, file.name))
                        AppState.photoUploaded()
                        AppState.event("Uploaded ${file.name} to Drive")
                        return
                    }
                    Log.w("WeSafe", "Drive upload answered ${response.code}: ${text.take(200)}")
                    if (response.isSuccessful) {
                        // the script ran but reported an error: retrying will not help
                        AppState.event("Drive script error: ${text.take(80)}")
                        return
                    }
                }
            } catch (e: Exception) {
                Log.w("WeSafe", "Drive upload attempt $attempt failed: ${e.message}")
            }
            try {
                Thread.sleep(2000L * attempt)
            } catch (ignored: InterruptedException) {
                return
            }
        }
        AppState.event("Drive upload failed for ${file.name} (kept on phone)")
    }
}
