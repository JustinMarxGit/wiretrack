package io.github.justinmarxgit.wiretrack.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import io.github.justinmarxgit.wiretrack.BuildConfig
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Places
import io.github.justinmarxgit.wiretrack.data.Site
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.util.UUID

private const val AMBER = 0xFFE8A10F.toInt()
private const val INK = 0xFF1D1D1B.toInt()
private const val SELECTED = 0xFF8A5A00.toInt()

/** A map pin drawn in code: amber teardrop, darker when selected, numbered in route mode. */
private fun pin(context: Context, color: Int, label: String?): BitmapDrawable {
    val d = context.resources.displayMetrics.density
    val w = (34 * d).toInt()
    val h = (44 * d).toInt()
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val r = w / 2f - 2 * d
    val cx = w / 2f
    val cy = r + 2 * d
    // A teardrop: the circle plus a point below it, joined into one outline
    val shape = Path().apply {
        addCircle(cx, cy, r, Path.Direction.CW)
        op(Path().apply {
            moveTo(cx - r * 0.72f, cy + r * 0.69f)
            lineTo(cx, h - 2 * d)
            lineTo(cx + r * 0.72f, cy + r * 0.69f)
            close()
        }, Path.Op.UNION)
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = color }
    c.drawPath(shape, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 2 * d
    paint.color = 0xFFFFFFFF.toInt()
    c.drawPath(shape, paint)
    paint.style = Paint.Style.FILL
    if (label != null) {
        paint.color = 0xFFFFFFFF.toInt()
        paint.textSize = 15 * d
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textAlign = Paint.Align.CENTER
        c.drawText(label, cx, cy + paint.textSize / 3, paint)
    } else {
        paint.color = INK
        c.drawCircle(cx, cy, r * 0.35f, paint)
    }
    return BitmapDrawable(context.resources, bmp)
}

private fun hasLocationPermission(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** Google Maps directions through up to 9 stops, starting from where the phone is. */
fun openRoute(context: Context, stops: List<Site>) {
    val dest = stops.last()
    val via = stops.dropLast(1).joinToString("|") { "${it.latitude},${it.longitude}" }
    val url = Uri.parse("https://www.google.com/maps/dir/").buildUpon()
        .appendQueryParameter("api", "1")
        .appendQueryParameter("destination", "${dest.latitude},${dest.longitude}")
        .apply { if (via.isNotEmpty()) appendQueryParameter("waypoints", via) }
        .appendQueryParameter("travelmode", "driving")
        .build()
    context.startActivity(Intent(Intent.ACTION_VIEW, url))
}

/**
 * Job sites as waypoints on an OpenStreetMap map. Tap a pin to select it, long-press the map to add
 * a site there, or plan a route: pick stops in order and hand them to Google Maps.
 */
@Composable
fun SitesMap(app: WireTrackApp, sites: List<Site>, canEdit: Boolean, open: (Sub) -> Unit, reload: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<Site?>(null) }
    var routing by remember { mutableStateOf(false) }
    val route = remember { mutableStateListOf<Site>() }
    var adding by remember { mutableStateOf<GeoPoint?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val placed = sites.filter { it.latitude != null && it.longitude != null }

    val map = remember {
        Configuration.getInstance().apply {
            userAgentValue = "WireTrack/${BuildConfig.VERSION_NAME} (https://github.com/${BuildConfig.REPO})"
            // Tiles are cached in the app's own cache, no storage permission needed
            osmdroidBasePath = File(context.cacheDir, "osmdroid")
            osmdroidTileCache = File(context.cacheDir, "osmdroid/tiles")
        }
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            minZoomLevel = 3.0
            maxZoomLevel = 19.0
        }
    }
    val myLocation = remember { MyLocationNewOverlay(GpsMyLocationProvider(context), map) }

    DisposableEffect(Unit) {
        map.onResume()
        onDispose {
            myLocation.disableMyLocation()
            map.onPause()
            map.onDetach()
        }
    }

    fun showMe() {
        myLocation.enableMyLocation()
        if (!map.overlays.contains(myLocation)) map.overlays.add(myLocation)
        scope.launch {
            val loc = runCatching { currentLocation(context) }.getOrNull()
            if (loc == null) error = "Couldn't get your location. Is location turned on?"
            else map.controller.animateTo(GeoPoint(loc.latitude, loc.longitude), 15.0, 600L)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) showMe() else error = "WireTrack needs location permission to show where you are."
    }

    // First view: all sites in sight, or where the phone is
    LaunchedEffect(Unit) {
        when {
            placed.size > 1 -> map.post {
                map.zoomToBoundingBox(BoundingBox.fromGeoPoints(placed.map { GeoPoint(it.latitude!!, it.longitude!!) })
                    .increaseByScale(1.3f), false)
            }
            placed.size == 1 -> { map.controller.setZoom(15.0); map.controller.setCenter(GeoPoint(placed[0].latitude!!, placed[0].longitude!!)) }
            hasLocationPermission(context) -> showMe()
            else -> map.controller.setZoom(4.0)
        }
        if (hasLocationPermission(context)) {
            myLocation.enableMyLocation()
            map.overlays.add(myLocation)
        }
    }

    // Pins follow the sites, the selection and the route
    LaunchedEffect(placed, selected, routing, route.toList()) {
        map.overlays.removeAll { it is Marker || it is MapEventsOverlay }
        map.overlays.add(0, MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean { selected = null; return true }
            override fun longPressHelper(p: GeoPoint): Boolean {
                if (canEdit && !routing) adding = p
                return true
            }
        }))
        placed.forEach { site ->
            val stop = route.indexOfFirst { it.id == site.id }
            map.overlays.add(Marker(map).apply {
                position = GeoPoint(site.latitude!!, site.longitude!!)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = site.name
                icon = when {
                    routing && stop >= 0 -> pin(context, SELECTED, "${stop + 1}")
                    selected?.id == site.id -> pin(context, SELECTED, null)
                    else -> pin(context, AMBER, null)
                }
                setOnMarkerClickListener { _, _ ->
                    if (routing) {
                        if (stop >= 0) route.removeAt(stop) else if (route.size < 10) route.add(site)
                    } else {
                        selected = site
                        // Keep the pin in view above the card that opens at the bottom
                        map.controller.animateTo(position)
                    }
                    true
                }
            })
        }
        map.invalidate()
    }

    adding?.let { point ->
        AddSiteHereDialog(app, point, onDismiss = { adding = null }, onAdded = { site ->
            adding = null
            selected = site
            reload()
        })
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ map }, Modifier.fillMaxSize())

        Column(Modifier.align(Alignment.TopStart).padding(12.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = routing, onClick = { routing = !routing; route.clear(); selected = null },
                    label = { Text(if (routing) "Planning a route" else "Plan a route") })
            }
            error?.let { Box(Modifier.padding(top = 8.dp)) { ErrorBox(it) } }
            if (placed.isEmpty()) Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.padding(top = 8.dp)) {
                Text("No sites have a location yet. Long-press the map to add one, or use \"Use my location\" on a site.",
                    Modifier.padding(12.dp))
            }
        }

        SmallFloatingActionButton(
            onClick = { if (hasLocationPermission(context)) showMe() else permission.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) },
            modifier = Modifier.align(Alignment.CenterEnd).padding(12.dp),
        ) { Icon(Icons.Outlined.MyLocation, "Where I am") }

        Text("© OpenStreetMap contributors", style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 4.dp))

        val card = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 24.dp)
        if (routing) {
            Card(card, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (route.isEmpty()) Text("Tap the sites in the order you'll visit them.")
                    else Text(route.mapIndexed { i, s -> "${i + 1}. ${s.name}" }.joinToString("\n"))
                    BigButton("Navigate in Google Maps", {
                        try { openRoute(context, route) } catch (e: Exception) { error = "No maps app or browser is installed." }
                    }, enabled = route.isNotEmpty())
                    Muted("Waze takes one stop at a time: open a site and use Directions instead.")
                }
            }
        } else selected?.let { s ->
            Card(card, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(s.name, style = MaterialTheme.typography.titleLarge)
                    val bits = listOfNotNull(s.address.ifBlank { null }, s.customerName.ifBlank { null },
                        if (s.ticketsOpen > 0) "${s.ticketsOpen} open ticket${if (s.ticketsOpen == 1) "" else "s"}" else "No open tickets")
                    Muted(bits.joinToString(" · "))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondButton("Open", { open(Sub.Site(s.id)) }, modifier = Modifier.weight(1f))
                        SecondButton("Directions", {
                            try { openInMaps(context, s.address.ifBlank { s.name }, s.latitude, s.longitude, "Directions with") }
                            catch (e: Exception) { error = "No maps app is installed." }
                        }, modifier = Modifier.weight(1f))
                    }
                    SecondButton("New ticket here", { open(Sub.NewTicket(s)) })
                }
            }
        }
    }
}

@Composable
private fun AddSiteHereDialog(app: WireTrackApp, point: GeoPoint, onDismiss: () -> Unit, onAdded: (Site) -> Unit) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(point) {
        Places.addressOf(point.latitude, point.longitude)?.let { if (address.isBlank()) address = it }
    }
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text("New site here") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(name, { name = it }, "Site name")
                Field(address, { address = it }, "Address")
                Muted("%.5f, %.5f".format(point.latitude, point.longitude))
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        onAdded(app.api.createSite(buildJsonObject {
                            put("id", UUID.randomUUID().toString())
                            put("name", name.trim()); put("address", address.trim())
                            put("latitude", point.latitude); put("longitude", point.longitude)
                        }))
                    } catch (e: Exception) { error = e.friendly() } finally { busy = false }
                }
            }) { Text("Add site") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
