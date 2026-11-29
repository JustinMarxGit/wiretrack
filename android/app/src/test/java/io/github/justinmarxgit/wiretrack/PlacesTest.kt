package io.github.justinmarxgit.wiretrack

import io.github.justinmarxgit.wiretrack.data.Places
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PlacesTest {
    private fun near(expected: Double, actual: Double) = assertEquals(expected, actual, 0.0001)

    @Test
    fun googlePlacePinBeatsMapCentre() {
        val url = "https://www.google.com/maps/place/Smith+House/@-26.2000,28.0400,17z/data=!3m1!4b1!4m6!3m5!1s0x0!8m2!3d-26.2041!4d28.0473"
        val (lat, lng) = Places.coords(url)!!
        near(-26.2041, lat); near(28.0473, lng)
    }

    @Test
    fun queryCoordinatesAndGeoLinks() {
        near(-33.9249, Places.coords("https://maps.google.com/?q=-33.9249,18.4241")!!.first)
        near(18.4241, Places.coords("geo:-33.9249,18.4241?q=Cape+Town")!!.second)
        near(-29.8587, Places.coords("https://waze.com/ul?ll=-29.8587%2C31.0218&navigate=yes")!!.first)
    }

    @Test
    fun wazeGeohash() {
        val (lat, lng) = Places.geohash("u4pruydqqvj")
        assertEquals(57.64911, lat, 0.0005); assertEquals(10.40744, lng, 0.0005)
        assertNotNull(Places.coords("https://waze.com/ul/hu4pruydqq"))
    }

    @Test
    fun noCoordinates() {
        assertNull(Places.coords("https://maps.app.goo.gl/AbCdEf"))
        assertNull(Places.coords("https://www.google.com/maps/search/?api=1&query=0.0,0.0"))
    }

    @Test
    fun findsLinksInSharedText() {
        val text = "Smith House\n12 Volt Street, Johannesburg\nhttps://maps.app.goo.gl/AbCdEf"
        assertEquals(listOf("https://maps.app.goo.gl/AbCdEf"), Places.urls(text))
    }

    @Test
    fun wazeShareKeepsTheName() {
        val p = Places.parse("Use Waze to drive to Sandton City: https://waze.com/ul?ll=-26.1076,28.0567&navigate=yes")
        assertEquals("Sandton City", p.name)
        assertEquals(-26.1076, p.lat!!, 0.0001)
    }

    @Test
    fun googleShareNameAndAddress() {
        val p = Places.parse("Joburg Mall\n1 Main Road, Johannesburg\nhttps://www.google.com/maps/place/x/@1.0,2.0,17z/data=!3d-26.1!4d28.05")
        assertEquals("Joburg Mall", p.name)
        assertEquals("1 Main Road, Johannesburg", p.address)
        assertEquals(-26.1, p.lat!!, 0.0001)
    }
}
