package com.bhanu.wesafe

import android.util.Log
import fi.iki.elonen.NanoHTTPD
import java.io.File

/**
 * Receives photos from the board:  POST http://<phone>:8080/upload
 *   Content-Type: image/jpeg      X-Filename: burst_0001.jpg      body = raw JPEG bytes
 */
class ImageHttpServer(
    private val dir: File,
    private val sessionPrefix: () -> String,
    private val onSaved: (File) -> Unit
) : NanoHTTPD(PORT) {

    companion object {
        const val PORT = 8080
        private const val MAX_BYTES = 8 * 1024 * 1024
    }

    private fun reply(status: NanoHTTPD.Response.Status, text: String): NanoHTTPD.Response =
        NanoHTTPD.newFixedLengthResponse(status, NanoHTTPD.MIME_PLAINTEXT, text)

    override fun serve(session: NanoHTTPD.IHTTPSession): NanoHTTPD.Response {
        if (session.method != NanoHTTPD.Method.POST || session.uri != "/upload") {
            return reply(NanoHTTPD.Response.Status.NOT_FOUND, "WeSafe: POST /upload only")
        }
        val length = session.headers["content-length"]?.toIntOrNull()
            ?: return reply(NanoHTTPD.Response.Status.BAD_REQUEST, "missing Content-Length")
        if (length <= 0 || length > MAX_BYTES) {
            return reply(NanoHTTPD.Response.Status.BAD_REQUEST, "bad size")
        }

        return try {
            val data = ByteArray(length)
            val input = session.inputStream
            var offset = 0
            while (offset < length) {
                val n = input.read(data, offset, length - offset)
                if (n < 0) break
                offset += n
            }
            if (offset != length) {
                return reply(NanoHTTPD.Response.Status.BAD_REQUEST, "incomplete body")
            }

            // keep only safe characters from the filename the board sent
            var name = (session.headers["x-filename"] ?: "img_${System.currentTimeMillis()}.jpg")
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            if (!name.endsWith(".jpg", ignoreCase = true)) name += ".jpg"

            // prefix with the emergency's start time: the board restarts at burst_0001 every emergency
            val file = File(dir, "${sessionPrefix()}_$name")
            file.writeBytes(data)
            Log.i("WeSafe", "Saved ${file.name} ($length bytes)")
            onSaved(file)
            reply(NanoHTTPD.Response.Status.OK, "ok")
        } catch (e: Exception) {
            Log.e("WeSafe", "upload failed", e)
            reply(NanoHTTPD.Response.Status.INTERNAL_ERROR, "error")
        }
    }
}
