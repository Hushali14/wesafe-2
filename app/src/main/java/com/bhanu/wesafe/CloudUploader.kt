package com.bhanu.wesafe

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Uploads saved photos to Google Drive through your Apps Script web app
 * (see apps_script/Code.gs). Uploaded photos are moved into emergency_images/uploaded/.
 */
class CloudUploader private constructor(
    private val appCtx: Context?,
    private val urlProvider: () -> String,
    private val client: OkHttpClient
) {
    constructor(ctx: Context) : this(
        ctx.applicationContext,
        { Prefs.scriptUrl(ctx.applicationContext) },
        defaultClient()
    )

    internal constructor(
        urlProvider: () -> String,
        client: OkHttpClient = defaultClient()
    ) : this(null, urlProvider, client)

    companion object {
        private const val MAX_LOCAL_UPLOADED_BYTES = 150L * 1024L * 1024L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true) // Apps Script answers with a redirect to the result page
            .build()

        fun isValidScriptUrl(url: String): Boolean {
            val parsed = url.trim().toHttpUrlOrNull() ?: return false
            return parsed.scheme == "https"
        }

        private fun mainHandler(): Handler? = try {
            Looper.getMainLooper()?.let { Handler(it) }
        } catch (_: Throwable) {
            null
        }

        fun testConnection(url: String, onResult: (ok: Boolean, message: String) -> Unit) {
            val trimmed = url.trim()
            if (!isValidScriptUrl(trimmed)) {
                onResult(false, "Enter a valid https:// Apps Script link")
                return
            }
            val executor = Executors.newSingleThreadExecutor()
            val main = mainHandler()
            fun deliver(ok: Boolean, msg: String) {
                if (main != null) main.post { onResult(ok, msg) } else onResult(ok, msg)
            }
            executor.execute {
                try {
                    val body = FormBody.Builder().add("action", "test").build()
                    val req = Request.Builder().url(trimmed).post(body).build()
                    defaultClient().newCall(req).execute().use { resp ->
                        val text = resp.body?.string() ?: ""
                        if (text.trimStart().startsWith("<")) {
                            deliver(false, "Script returned HTML login page — set Apps Script access to 'Anyone'")
                            return@execute
                        }
                        if (resp.isSuccessful && text.contains("\"success\"")) {
                            val folder = Regex("\"folderName\"\\s*:\\s*\"([^\"]+)\"")
                                .find(text)?.groupValues?.getOrNull(1)
                            val label = if (folder != null) "Drive connected (folder: $folder)" else "Drive link verified"
                            deliver(true, label)
                        } else {
                            deliver(false, "Drive script error (${resp.code}): ${text.take(100)}")
                        }
                    }
                } catch (e: Exception) {
                    deliver(false, "Drive test failed: ${e.message}")
                } finally {
                    executor.shutdown()
                }
            }
        }
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val isShutdown = AtomicBoolean(false)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var watchDir: File? = null

    private fun logWarn(msg: String) {
        try { Log.w("WeSafe", msg) } catch (_: Throwable) {}
    }

    @Synchronized
    fun watchNetwork(dir: File) {
        watchDir = dir
        if (appCtx == null || networkCallback != null) return
        val cm = appCtx.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!isShutdown.get()) {
                    watchDir?.let { retryPending(it) }
                }
            }
        }
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        } catch (e: Exception) {
            logWarn("Could not watch network: ${e.message}")
        }
    }

    @Synchronized
    fun shutdown() {
        isShutdown.set(true)
        val cb = networkCallback
        networkCallback = null
        if (cb != null && appCtx != null) {
            try {
                appCtx.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        executor.shutdown()
    }

    fun pendingFiles(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".jpg", ignoreCase = true) }
            ?.sortedBy { it.name }
            ?: emptyList()

    fun refreshPendingCount(dir: File) {
        AppState.setPendingCount(pendingFiles(dir).size)
    }

    fun enqueue(file: File) {
        if (isShutdown.get()) return
        if (urlProvider().isBlank()) {
            file.parentFile?.let { refreshPendingCount(it) }
            return
        }
        if (!file.exists()) return
        if (!inFlight.add(file.absolutePath)) return
        file.parentFile?.let { refreshPendingCount(it) }
        try {
            executor.execute {
                try {
                    upload(file)
                } finally {
                    inFlight.remove(file.absolutePath)
                    file.parentFile?.let { refreshPendingCount(it) }
                }
            }
        } catch (_: Exception) {
            inFlight.remove(file.absolutePath)
        }
    }

    /** Re-tries every photo still waiting in [dir] (not yet moved to uploaded/). */
    fun retryPending(dir: File) {
        val pending = pendingFiles(dir)
        AppState.setPendingCount(pending.size)
        pending.forEach { enqueue(it) }
    }

    internal fun uploadBlockingForTest(file: File) = upload(file)

    private fun upload(file: File) {
        val url = urlProvider().trim()
        if (url.isBlank() || !file.exists()) return

        val encoded = Base64.getEncoder().encodeToString(file.readBytes())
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
            if (isShutdown.get()) return
            try {
                client.newCall(request).execute().use { response ->
                    val text = response.body?.string() ?: ""
                    if (text.trimStart().startsWith("<")) {
                        AppState.event("Drive link needs 'Anyone' access in Apps Script")
                        return
                    }
                    if (response.isSuccessful && text.contains("\"success\"")) {
                        val doneDir = File(file.parentFile, "uploaded").apply { mkdirs() }
                        if (moveFileSafely(file, File(doneDir, file.name))) {
                            AppState.photoUploaded(file.name)
                            AppState.event("Uploaded ${file.name} to Drive")
                            pruneLocalUploaded(doneDir)
                        } else {
                            AppState.event("Uploaded ${file.name} but could not move local file")
                        }
                        return
                    }
                    logWarn("Drive upload answered ${response.code}: ${text.take(200)}")
                    if (response.isSuccessful) {
                        // the script ran but reported an error: retrying will not help
                        AppState.event("Drive script error: ${text.take(80)}")
                        return
                    }
                }
            } catch (e: Exception) {
                logWarn("Drive upload attempt $attempt failed: ${e.message}")
            }
            if (attempt < 3) {
                try {
                    Thread.sleep(2000L * attempt)
                } catch (ignored: InterruptedException) {
                    return
                }
            }
        }
        AppState.event("Drive upload paused for ${file.name} (will retry when online)")
    }

    private fun moveFileSafely(src: File, dst: File): Boolean {
        if (src.renameTo(dst)) return true
        return try {
            src.copyTo(dst, overwrite = true)
            if (dst.exists() && dst.length() == src.length()) {
                src.delete()
                true
            } else {
                false
            }
        } catch (e: Exception) {
            logWarn("Failed moving ${src.name} to uploaded/: ${e.message}")
            false
        }
    }

    private fun pruneLocalUploaded(doneDir: File) {
        val files = doneDir.listFiles { f -> f.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= MAX_LOCAL_UPLOADED_BYTES) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }
}
