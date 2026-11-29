package io.github.justinmarxgit.wiretrack.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Places
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/** Opens a maps app (Google Maps, Waze, OsmAnd…) searching for a place; the person can pick which one. */
fun openInMaps(context: Context, query: String, lat: Double? = null, lng: Double? = null, title: String) {
    val geo = if (lat != null && lng != null) "geo:$lat,$lng?q=$lat,$lng(${Uri.encode(query)})"
              else "geo:0,0?q=${Uri.encode(query)}"
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(geo)), title))
}

/** A place shared to WireTrack from a maps app: make a new site from it, or put it on an existing one. */
@Composable
fun SharedPlaceScreen(app: WireTrackApp, text: String, open: (Sub) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var place by remember { mutableStateOf<Places.Place?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }

    LaunchedEffect(text) {
        try {
            var p = Places.fromShared(text)
            // Shared as coordinates only: fill in the address
            if (p.address.isBlank() && p.lat != null) p = p.copy(address = Places.addressOf(p.lat!!, p.lng!!) ?: "")
            // Shared as an address only: find where it is
            if (p.lat == null && p.address.isNotBlank()) Places.lookup(p.address)?.let { p = p.copy(lat = it.lat, lng = it.lng) }
            place = p
            name = p.name
            address = p.address
        } catch (e: Exception) {
            error = "Couldn't read that place: ${e.friendly()}"
            place = Places.Place()
        }
    }

    if (picking) SitePicker(app, onDismiss = { picking = false }, onPick = { site ->
        picking = false
        val p = place ?: return@SitePicker
        if (site == null) return@SitePicker
        busy = true
        scope.launch {
            try {
                app.api.updateSite(site.id, buildJsonObject {
                    put("name", site.name); put("customer_name", site.customerName); put("customer_phone", site.customerPhone)
                    put("notes", site.notes); put("radius_m", site.radiusM)
                    put("address", address.ifBlank { site.address })
                    (p.lat ?: site.latitude)?.let { put("latitude", it) }
                    (p.lng ?: site.longitude)?.let { put("longitude", it) }
                })
                open(Sub.Site(site.id))
            } catch (e: Exception) { error = e.friendly() } finally { busy = false }
        }
    })

    Page("Place from maps", onBack = onBack) {
        ErrorBox(error)
        val p = place ?: return@Page Loading()
        Field(name, { name = it }, "Site name")
        Field(address, { address = it }, "Address")
        if (p.lat != null) Muted("Location: %.5f, %.5f".format(p.lat, p.lng))
        else Muted("No exact location came with it. You can set it later on site with \"Use my location\".")
        BigButton("Make a new site", {
            busy = true; error = null
            scope.launch {
                try {
                    val site = app.api.createSite(buildJsonObject {
                        put("id", UUID.randomUUID().toString())
                        put("name", name.trim().ifBlank { address.substringBefore(",").ifBlank { "New site" } })
                        put("address", address.trim())
                        p.lat?.let { put("latitude", it) }; p.lng?.let { put("longitude", it) }
                    })
                    open(Sub.Site(site.id))
                } catch (e: Exception) { error = e.friendly() } finally { busy = false }
            }
        }, busy = busy)
        SecondButton("Put it on an existing site", { picking = true }, enabled = !busy)
        Text("Tip: in Google Maps or Waze, find a place and tap Share → WireTrack.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

