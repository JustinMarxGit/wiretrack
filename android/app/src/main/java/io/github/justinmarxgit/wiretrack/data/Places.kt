package io.github.justinmarxgit.wiretrack.data

import io.github.justinmarxgit.wiretrack.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/**
 * Places shared to WireTrack from Google Maps, Waze or any maps app, and address lookups.
 *
 * Google Maps shares "Name\nAddress\nhttps://maps.app.goo.gl/…"; the short link is followed to the
 * full URL, which holds the coordinates. Waze shares "…drive to Name: https://waze.com/ul/h<geohash>"
 * or a link with ll=lat,lng. Addresses are looked up with OpenStreetMap's Nominatim (free, no account).
 */
object Places {
    data class Place(val name: String = "", val address: String = "", val lat: Double? = null, val lng: Double? = null)

    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }
    private const val UA = "WireTrack/${BuildConfig.VERSION_NAME} (https://github.com/${BuildConfig.REPO})"

    fun urls(text: String): List<String> =
        Regex("""(https?://|geo:)\S+""").findAll(text).map { it.value.trimEnd(')', '.', ',', '"') }.toList()

    /** Coordinates inside a maps URL, most precise pattern first. */
    fun coords(url: String): Pair<Double, Double>? {
        val u = URLDecoder.decode(url, "UTF-8")
        val patterns = listOf(
            Regex("""!3d(-?\d+\.\d+)!4d(-?\d+\.\d+)"""),                               // Google place pin
            Regex("""[?&](?:ll|q|query|center|daddr|destination|sll)=(-?\d+\.\d+),\s*(-?\d+\.\d+)"""),
            Regex("""@(-?\d+\.\d+),(-?\d+\.\d+)"""),                                     // Google map centre
            Regex("""geo:(-?\d+\.\d+),(-?\d+\.\d+)"""),
        )
        for (p in patterns) {
            val m = p.find(u) ?: continue
            val lat = m.groupValues[1].toDouble()
            val lng = m.groupValues[2].toDouble()
            if (lat in -90.0..90.0 && lng in -180.0..180.0 && !(lat == 0.0 && lng == 0.0)) return lat to lng
        }
        Regex("""waze\.com/ul/h([0-9b-hjkmnp-z]+)""").find(u)?.let { return geohash(it.groupValues[1]) }
        return null
    }

    /** Name from a Google /place/Name/ URL, or an address from ?q=… when it isn't coordinates. */
    private fun textFromUrl(url: String): Pair<String, String> {
        val u = URLDecoder.decode(url.replace("+", "%20"), "UTF-8")
        val name = Regex("""/place/([^/@]+)""").find(u)?.groupValues?.get(1)?.trim() ?: ""
        val q = Regex("""[?&](?:q|query|daddr|destination)=([^&]+)""").find(u)?.groupValues?.get(1)?.trim() ?: ""
        return name to (if (Regex("""^-?\d+\.\d+,\s*-?\d+\.\d+$""").matches(q)) "" else q)
    }

    fun geohash(hash: String): Pair<Double, Double> {
        val base32 = "0123456789bcdefghjkmnpqrstuvwxyz"
        var lat = -90.0 to 90.0
        var lng = -180.0 to 180.0
        var even = true
        for (c in hash) {
            val bits = base32.indexOf(c)
            for (i in 4 downTo 0) {
                val bit = (bits shr i) and 1
                if (even) lng = mid(lng, bit) else lat = mid(lat, bit)
                even = !even
            }
        }
        return (lat.first + lat.second) / 2 to (lng.first + lng.second) / 2
    }

    private fun mid(r: Pair<Double, Double>, bit: Int): Pair<Double, Double> {
        val m = (r.first + r.second) / 2
        return if (bit == 1) m to r.second else r.first to m
    }

    /** Follows a short link (maps.app.goo.gl, goo.gl, waze) to the URL that holds the details. */
    private fun resolve(url: String): String {
        var current = url
        repeat(6) {
            if (coords(current) != null) return current
            val r = http.newCall(Request.Builder().url(current).header("User-Agent", UA).build()).execute()
            val next = r.header("Location")
            r.close()
            if (r.code !in 300..399 || next == null) return current
            current = current.toHttpUrl().resolve(next)?.toString() ?: return current
        }
        return current
    }

    /** Everything shared to WireTrack, turned into a place. Network use: following short links only. */
    suspend fun fromShared(text: String): Place = withContext(Dispatchers.IO) { parse(text) }

    /** Separate from the network part so it can be tested; short links are resolved inside. */
    fun parse(text: String): Place {
        val links = urls(text)
        // Waze puts the name and the link on one line, so only the links are taken out
        var rest = text
        links.forEach { rest = rest.replace(it, "") }
        val lines = rest.lines().map { it.trim().trimEnd(':').trim() }.filter { it.isNotEmpty() }
        var name = ""
        var address = ""
        val waze = Regex("""drive to (.+)$""", RegexOption.IGNORE_CASE)
        lines.firstOrNull()?.let { first ->
            name = waze.find(first)?.groupValues?.get(1)?.trim()?.trimEnd(':') ?: first
        }
        if (lines.size > 1) address = lines.drop(1).joinToString(", ")
        var point: Pair<Double, Double>? = null
        for (link in links) {
            val full = runCatching { if (link.startsWith("geo:")) link else resolve(link) }.getOrDefault(link)
            point = point ?: coords(full)
            val (urlName, urlAddress) = textFromUrl(full)
            if (name.isBlank()) name = urlName
            if (address.isBlank()) address = urlAddress
        }
        if (name.isBlank() && address.isNotBlank()) name = address.substringBefore(",")
        return Place(name.take(200), address.take(500), point?.first, point?.second)
    }

    @Serializable
    private data class Hit(val lat: String, val lon: String, val display_name: String = "")

    /** An address → where it is (OpenStreetMap Nominatim). */
    suspend fun lookup(address: String): Place? = withContext(Dispatchers.IO) {
        val url = "https://nominatim.openstreetmap.org/search".toHttpUrl().newBuilder()
            .addQueryParameter("format", "jsonv2").addQueryParameter("limit", "1").addQueryParameter("q", address).build()
        http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("The address lookup answered ${r.code}.")
            json.decodeFromString<List<Hit>>(r.body.string()).firstOrNull()?.let {
                Place(address = it.display_name, lat = it.lat.toDouble(), lng = it.lon.toDouble())
            }
        }
    }

    /** Where it is → its address. */
    suspend fun addressOf(lat: Double, lng: Double): String? = withContext(Dispatchers.IO) {
        val url = "https://nominatim.openstreetmap.org/reverse".toHttpUrl().newBuilder()
            .addQueryParameter("format", "jsonv2").addQueryParameter("lat", lat.toString())
            .addQueryParameter("lon", lng.toString()).build()
        runCatching {
            http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
                if (!r.isSuccessful) null else json.decodeFromString<Hit>(r.body.string()).display_name.ifBlank { null }
            }
        }.getOrNull()
    }
}
