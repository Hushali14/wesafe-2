package com.bhanu.wesafe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppStateTest {

    @Before
    fun setUp() {
        AppState.resetForTest()
    }

    @Test
    fun startSessionSeparatesEmergencyAndTestTransfer() {
        AppState.startSession("20261218_143000", isEmergency = true)
        assertTrue(AppState.emergency)
        assertFalse(AppState.testTransfer)

        AppState.photoReceived("20261218_143000_burst_0001.jpg")
        AppState.photoUploaded("20261218_143000_burst_0001.jpg")
        // Backlog file from an older session must not inflate active session counts
        AppState.photoUploaded("20261217_090000_burst_0005.jpg")

        assertEquals(1, AppState.photosReceived)
        assertEquals(1, AppState.photosUploaded)

        AppState.startSession("test_20261218_143500", isEmergency = false)
        assertFalse(AppState.emergency)
        assertTrue(AppState.testTransfer)
        assertEquals(0, AppState.photosReceived)
        assertEquals(0, AppState.photosUploaded)

        AppState.clearSession()
        assertFalse(AppState.emergency)
        assertFalse(AppState.testTransfer)
    }

    @Test
    fun eventKeepsLatestFirstAndCapsAt40() {
        for (i in 1..45) {
            AppState.event("evt_$i")
        }
        val lines = AppState.recentText(50).lines()
        assertEquals(40, lines.size)
        assertTrue(lines.first().endsWith("evt_45"))
        assertTrue(lines.last().endsWith("evt_6"))
    }
}
