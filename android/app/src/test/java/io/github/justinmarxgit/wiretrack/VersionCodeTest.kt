package io.github.justinmarxgit.wiretrack

import io.github.justinmarxgit.wiretrack.data.AppUpdates
import io.github.justinmarxgit.wiretrack.ui.isPrivate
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

    @Test
    fun onlyLocalAddressesMayGoWithoutHttps() {
        for (local in listOf("10.0.0.5:8000", "192.168.1.9", "172.16.0.2", "localhost", "nas.local"))
            assertTrue(local, isPrivate("http://$local"))
        for (public in listOf("10.example.com", "192.168.example.com", "172.16.evil.net", "172.32.0.1", "8.8.8.8"))
            assertTrue(public, !isPrivate("http://$public"))
    }
}
