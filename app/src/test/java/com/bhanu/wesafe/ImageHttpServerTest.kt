package com.bhanu.wesafe

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class ImageHttpServerTest {

    private lateinit var tempDir: File
    private lateinit var server: ImageHttpServer
    private val savedFiles = CopyOnWriteArrayList<File>()
    private val errors = CopyOnWriteArrayList<String>()
    private val client = OkHttpClient()

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("wesafe_http_test").toFile()
        server = ImageHttpServer(
            dir = tempDir,
            sessionPrefix = { "20261218_143000" },
            onSaved = { savedFiles.add(it) },
            onError = { errors.add(it) },
            port = 0
        )
        server.start(5_000, false)
    }

    @After
    fun tearDown() {
        server.stop()
        tempDir.deleteRecursively()
    }

    private fun baseUrl(): String = "http://127.0.0.1:${server.listeningPort}"

    @Test
    fun uploadsValidJpegAndSanitizesFilename() {
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        val req = Request.Builder()
            .url("${baseUrl()}/upload")
            .addHeader("X-Filename", "../evil/burst_0001.jpg")
            .post(jpegBytes.toRequestBody("image/jpeg".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("ok", resp.body?.string())
        }

        assertEquals(1, savedFiles.size)
        val saved = savedFiles[0]
        assertEquals(tempDir.canonicalPath, saved.parentFile?.canonicalPath)
        assertTrue(saved.name.startsWith("20261218_143000_"))
        assertTrue(saved.name.endsWith("burst_0001.jpg"))
        assertArrayEquals(jpegBytes, saved.readBytes())
        assertTrue(errors.isEmpty())
    }

    @Test
    fun rejectsNonJpegPayloadAndCleansTempFiles() {
        val badBytes = "not-a-jpeg".toByteArray()
        val req = Request.Builder()
            .url("${baseUrl()}/upload")
            .addHeader("X-Filename", "burst_0001.jpg")
            .post(badBytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            assertEquals(400, resp.code)
        }

        assertTrue(savedFiles.isEmpty())
        assertEquals(1, errors.size)
        assertEquals(0, tempDir.listFiles()?.size ?: 0)
    }

    @Test
    fun avoidsOverwritingDuplicateFilenamesInSameSession() {
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        repeat(2) {
            val req = Request.Builder()
                .url("${baseUrl()}/upload")
                .addHeader("X-Filename", "burst_0001.jpg")
                .post(jpegBytes.toRequestBody("image/jpeg".toMediaType()))
                .build()
            client.newCall(req).execute().use { assertEquals(200, it.code) }
        }
        assertEquals(2, savedFiles.size)
        assertTrue(savedFiles[0].name != savedFiles[1].name)
    }

    @Test
    fun rejectsWrongRouteWith404() {
        val req = Request.Builder().url("${baseUrl()}/other").get().build()
        client.newCall(req).execute().use { resp ->
            assertEquals(404, resp.code)
        }
    }
}
