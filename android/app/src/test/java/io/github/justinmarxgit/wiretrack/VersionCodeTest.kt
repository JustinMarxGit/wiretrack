package io.github.justinmarxgit.wiretrack

import io.github.justinmarxgit.wiretrack.data.AppUpdates
import io.github.justinmarxgit.wiretrack.ui.normaliseServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionCodeTest {
    @Test
    fun releaseTagsMapToVersionCodes() {
        assertEquals(200001, AppUpdates.versionCodeOf("v0.2.0-alpha1"))
        assertEquals(200099, AppUpdates.versionCodeOf("v0.2.0"))
        assertTrue(AppUpdates.versionCodeOf("v0.2.0") > AppUpdates.versionCodeOf("v0.2.0-alpha9"))
        assertTrue(AppUpdates.versionCodeOf("v0.10.0") > AppUpdates.versionCodeOf("v0.9.9"))
        assertEquals(0, AppUpdates.versionCodeOf("nonsense"))
    }

    @Test
    fun serverAddressesAreTidied() {
        assertEquals("https://ticket.example.com", normaliseServer("ticket.example.com"))
        assertEquals("https://ticket.example.com", normaliseServer(" https://ticket.example.com/api/docs "))
        assertEquals("http://10.0.0.5:8000", normaliseServer("http://10.0.0.5:8000/"))
        assertEquals(null, normaliseServer(""))
    }
}
