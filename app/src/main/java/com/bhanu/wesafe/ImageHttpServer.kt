package com.bhanu.wesafe

import android.util.Log
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Receives photos from the board:  POST http://<phone>:8080/upload
 *   Content-Type: image/jpeg      X-Filename: burst_0001.jpg      body = raw JPEG bytes
 */
class ImageHttpServer(
    private val dir: File,
    private val sessionPrefix: () -> String,
    private val onSaved: (File) -> Unit,
    private val onError: (String) -> Unit = {},
    port: Int = PORT
) : NanoHTTPD(port) {

    companion object {
        const val PORT = 8080
        private const val MAX_BYTES = 8 * 1024 * 1024
        private val tempSeq = AtomicLong(0)
    }

    private fun logInfo(msg: String) {
        try { Log.i("WeSafe", msg) } catch (_: Throwable) {}
    }

    private fun logErr(msg: String, t: Throwable) {
        try { Log.e("WeSafe", msg, t) } catch (_: Throwable) {}
    }

    private fun reply(status: Response.Status, text: String): Response =
        newFixedLengthResponse(status, MIME_PLAINTEXT, text)

    override fun serve(session: IHTTPSession): Response {
        if (session.method != Method.POST || session.uri != "/upload") {
            return reply(Response.Status.NOT_FOUND, "WeSafe: POST /upload only")
        }
        val length = session.headers["content-length"]?.toIntOrNull()
        if (length == null) {
            onError("Band photo rejected: missing Content-Length")
            return reply(Response.Status.BAD_REQUEST, "missing Content-Length")
        }
        if (length <= 0 || length > MAX_BYTES) {
            onError("Band photo rejected: invalid size ($length bytes)")
            return reply(Response.Status.BAD_REQUEST, "bad size")
        }

        dir.mkdirs()
        val tmp = File(dir, ".upload_${tempSeq.incrementAndGet()}.tmp")
        return try {
            val input = session.inputStream
            val buf = ByteArray(8192)
            var offset = 0
            var first0 = 0
            var first1 = 0

            FileOutputStream(tmp).use { out ->
                while (offset < length) {
                    val toRead = minOf(buf.size, length - offset)
                    val n = input.read(buf, 0, toRead)
                    if (n < 0) break
                    if (offset == 0 && n >= 2) {
                        first0 = buf[0].toInt() and 0xFF
                        first1 = buf[1].toInt() and 0xFF
                    } else if (offset == 0 && n == 1) {
                        first0 = buf[0].toInt() and 0xFF
                    } else if (offset == 1 && n >= 1) {
                        first1 = buf[0].toInt() and 0xFF
                    }
                    out.write(buf, 0, n)
                    offset += n
                }
            }

            if (offset != length) {
                onError("Band photo incomplete ($offset / $length bytes)")
                return reply(Response.Status.BAD_REQUEST, "incomplete body")
            }
            if (length < 4 || first0 != 0xFF || first1 != 0xD8) {
                onError("Band upload rejected: not a valid JPEG")
                return reply(Response.Status.BAD_REQUEST, "not a jpeg")
            }

            var rawName = (session.headers["x-filename"] ?: "img_${System.currentTimeMillis()}.jpg")
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            if (!rawName.endsWith(".jpg", ignoreCase = true)) rawName += ".jpg"

            val prefix = sessionPrefix()
            val baseName = if (prefix.isNotEmpty()) "${prefix}_$rawName" else rawName
            var dest = File(dir, baseName)
            val uploadedCopy = File(File(dir, "uploaded"), baseName)
            if (dest.exists() || uploadedCopy.exists()) {
                val stem = baseName.removeSuffix(".jpg").removeSuffix(".JPG")
                dest = File(dir, "${stem}_${System.currentTimeMillis()}.jpg")
            }

            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
            }
            logInfo("Saved ${dest.name} ($length bytes)")
            onSaved(dest)
            reply(Response.Status.OK, "ok")
        } catch (e: Exception) {
            logErr("upload failed", e)
            onError("Photo receive failed: ${e.message}")
            reply(Response.Status.INTERNAL_ERROR, "error")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
