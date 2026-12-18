package com.bhanu.wesafe

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.URLDecoder
import java.nio.file.Files
import java.util.Base64

class CloudUploaderTest {

    private lateinit var tempDir: File
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        AppState.resetForTest()
        tempDir = Files.createTempDirectory("wesafe_upload_test").toFile()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun validatesScriptUrls() {
        assertTrue(CloudUploader.isValidScriptUrl("https://script.google.com/macros/s/abc/exec"))
        assertFalse(CloudUploader.isValidScriptUrl("http://script.google.com/macros/s/abc/exec"))
        assertFalse(CloudUploader.isValidScriptUrl("https://"))
        assertFalse(CloudUploader.isValidScriptUrl("not-a-url"))
    }

    @Test
    fun uploadsAfterRedirectAndMovesFileToUploadedDir() {
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/done"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"success"}"""))

        val prefix = "20261218_143000"
        AppState.startSession(prefix, isEmergency = true)
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 10, 20, 0xFF.toByte(), 0xD9.toByte())
        val img = File(tempDir, "${prefix}_burst_0001.jpg").apply { writeBytes(jpegBytes) }

        val uploader = CloudUploader(urlProvider = { server.url("/exec").toString() })
        uploader.uploadBlockingForTest(img)
        uploader.shutdown()

        assertFalse(img.exists())
        val moved = File(File(tempDir, "uploaded"), img.name)
        assertTrue(moved.exists())
        assertEquals(1, AppState.photosUploaded)

        val firstReq = server.takeRequest()
        val form = firstReq.body.readUtf8()
        val pairs = form.split("&").associate {
            val idx = it.indexOf('=')
            URLDecoder.decode(it.substring(0, idx), "UTF-8") to
                URLDecoder.decode(it.substring(idx + 1), "UTF-8")
        }
        assertEquals(img.name, pairs["filename"])
        assertEquals(Base64.getEncoder().encodeToString(jpegBytes), pairs["file"])
    }

    @Test
    fun detectsHtmlLoginRedirectWithoutMovingFile() {
        server.enqueue(MockResponse().setResponseCode(200).setBody("<!doctype html><html>Sign in</html>"))

        val img = File(tempDir, "20261218_143000_burst_0001.jpg").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2))
        }
        val uploader = CloudUploader(urlProvider = { server.url("/exec").toString() })
        uploader.uploadBlockingForTest(img)
        uploader.shutdown()

        assertTrue(img.exists())
        assertFalse(File(File(tempDir, "uploaded"), img.name).exists())
        assertTrue(AppState.recentText(5).contains("Anyone"))
    }
}
