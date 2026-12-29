package io.github.justinmarxgit.wiretrack.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Typeface
import android.view.MotionEvent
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.TilesOverlay
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.util.UUID
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln

private const val AMBER = 0xFFE8A10F.toInt()
private const val INK = 0xFF1D1D1B.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()

/**
 * The plain look: OpenStreetMap's tiles in grey, faded on light, dimmed and inverted on dark, so the sites stand out
 * and nothing else does.
 */
private fun plainTiles(dark: Boolean): ColorMatrixColorFilter {
    val (r, g, b) = Triple(0.299f, 0.587f, 0.114f)
    val m = if (dark) {
        val k = -0.55f
        floatArrayOf(r * k, g * k, b * k, 0f, 172f, r * k, g * k, b * k, 0f, 175f, r * k, g * k, b * k, 0f, 181f, 0f, 0f, 0f, 1f, 0f)
    } else {
        val k = 0.5f
        floatArrayOf(r * k, g * k, b * k, 0f, 125f, r * k, g * k, b * k, 0f, 125f, r * k, g * k, b * k, 0f, 128f, 0f, 0f, 0f, 1f, 0f)
    }
    return ColorMatrixColorFilter(ColorMatrix(m))
}

/**
 * Every site as a small dot, drawn in one go (no view or picture per site, so it stays quick with many sites).
 * Dots that would overlap become one bigger dot with a count; tap it to zoom in. Names show when zoomed in.
 */
private class SitesOverlay(private val density: Float) : Overlay() {
    var sites: List<Site> = emptyList()
    var selected: String? = null
    var route: List<String> = emptyList()
    var dark = false
    var onTap: (Site?) -> Unit = {}
    var onLongPress: (GeoPoint) -> Unit = {}

    private class Spot(val x: Float, val y: Float, val r: Float, val sites: List<Site>)
    private var spots: List<Spot> = emptyList()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD; style = Paint.Style.STROKE }
    private val pt = Point()

    override fun draw(c: Canvas, map: MapView, shadow: Boolean) {
        if (shadow) return
        val proj = map.projection
        val d = density
        val cell = 40 * d
        val zoom = map.zoomLevelDouble
        val edge = if (dark) INK else WHITE
        // Selected sites and route stops are always on their own; the rest join up when they'd overlap
        val alone = route.toSet() + listOfNotNull(selected)
        val groups = LinkedHashMap<Long, MutableList<Pair<Site, PointF>>>()
        val single = mutableListOf<Pair<Site, PointF>>()
        for (s in sites) {
            proj.toPixels(GeoPoint(s.latitude!!, s.longitude!!), pt)
            if (pt.x < -cell || pt.y < -cell || pt.x > c.width + cell || pt.y > c.height + cell) continue
            val p = PointF(pt.x.toFloat(), pt.y.toFloat())
            if (s.id in alone || zoom >= 17) single += s to p
            else groups.getOrPut((floor(p.x / cell).toLong() shl 32) or (floor(p.y / cell).toLong() and 0xffffffffL)) { mutableListOf() } += s to p
        }
        val out = mutableListOf<Spot>()
        ring.color = edge
        for (g in groups.values) {
            if (g.size == 1) { single += g[0]; continue }
            val x = g.map { it.second.x }.average().toFloat(); val y = g.map { it.second.y }.average().toFloat()
            val r = (11 + 3 * ln(g.size.toFloat())) * d
            fill.color = AMBER; ring.strokeWidth = 2.5f * d
            c.drawCircle(x, y, r, fill); c.drawCircle(x, y, r, ring)
            text.color = INK; text.textSize = 12 * d
            c.drawText("${g.size}", x, y + text.textSize / 3, text)
            out += Spot(x, y, r, g.map { it.first })
        }
        val names = zoom >= 15
        label.textSize = 12 * d; halo.textSize = 12 * d; halo.strokeWidth = 3 * d
        label.color = if (dark) 0xFFEDEDED.toInt() else INK; halo.color = if (dark) INK else WHITE
        // Plain dots first, then the selection and route on top
        for ((s, p) in single.sortedBy { (it.first.id in alone) }) {
            val stop = route.indexOf(s.id)
            val chosen = s.id == selected
            val r = when { stop >= 0 -> 11 * d; chosen -> 9 * d; else -> 6 * d }
            fill.color = if (stop >= 0 || chosen) (if (dark) AMBER else INK) else AMBER
            ring.strokeWidth = (if (chosen || stop >= 0) 3f else 2f) * d
            ring.color = if (chosen && !dark) AMBER else edge
            c.drawCircle(p.x, p.y, r, fill); c.drawCircle(p.x, p.y, r, ring)
            if (stop >= 0) {
                text.color = if (dark) INK else WHITE; text.textSize = 12 * d
                c.drawText("${stop + 1}", p.x, p.y + text.textSize / 3, text)
            }
            if (names || chosen) {
                c.drawText(s.name, p.x + r + 5 * d, p.y + label.textSize / 3, halo)
                c.drawText(s.name, p.x + r + 5 * d, p.y + label.textSize / 3, label)
            }
            out += Spot(p.x, p.y, r, listOf(s))
        }
        spots = out
    }

    override fun onSingleTapConfirmed(e: MotionEvent, map: MapView): Boolean {
        val reach = 18 * density
        val hit = spots.filter { hypot(it.x - e.x, it.y - e.y) <= it.r + reach }.minByOrNull { hypot(it.x - e.x, it.y - e.y) }
        when {
            hit == null -> onTap(null)
            hit.sites.size == 1 -> onTap(hit.sites[0])
            else -> {
                // A group: zoom in until it comes apart
                val points = hit.sites.map { GeoPoint(it.latitude!!, it.longitude!!) }
                val box = BoundingBox.fromGeoPoints(points)
                if (box.latitudeSpan < 1e-5 && box.longitudeSpanWithDateLine < 1e-5)
                    map.controller.animateTo(points[0], 18.0, 400L)
                else map.zoomToBoundingBox(box.increaseByScale(1.6f), true, (48 * density).toInt(), 18.0, 400L)
            }
        }
        return true
    }

    override fun onLongPress(e: MotionEvent, map: MapView): Boolean {
        onLongPress(map.projection.fromPixels(e.x.toInt(), e.y.toInt()) as GeoPoint)
        return true
    }
}

/** Where the phone is: a plain blue dot. */
private fun meDot(density: Float): Bitmap {
    val size = (22 * density).toInt()
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.color = 0x332F80ED; c.drawCircle(size / 2f, size / 2f, size / 2f, p)
    p.color = WHITE; c.drawCircle(size / 2f, size / 2f, 7 * density, p)
    p.color = 0xFF2F80ED.toInt(); c.drawCircle(size / 2f, size / 2f, 5 * density, p)
    return bmp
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
 * Job sites on a plain map: a dot per site, nothing else in the way. Tap a dot to see the site, long-press the map
 * to add a site there, or plan a route: pick stops in order and hand them to Google Maps.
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
    val placed = remember(sites) { sites.filter { it.latitude != null && it.longitude != null } }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val prefs = remember { context.getSharedPreferences("map", Context.MODE_PRIVATE) }
    var detailed by remember { mutableStateOf(prefs.getBoolean("detailed", false)) }

    val map = remember {
        Configuration.getInstance().apply {
            userAgentValue = "WireTrack/${BuildConfig.VERSION_NAME} (https://github.com/${BuildConfig.REPO})"
            // Tiles are cached in the app's own cache, no storage permission needed
            osmdroidBasePath = File(context.cacheDir, "osmdroid")
            osmdroidTileCache = File(context.cacheDir, "osmdroid/tiles")
            tileFileSystemCacheMaxBytes = 300L * 1024 * 1024
            tileFileSystemCacheTrimBytes = 250L * 1024 * 1024
            tileDownloadThreads = 4
            tileFileSystemThreads = 4
            cacheMapTileCount = 30
        }
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            isHorizontalMapRepetitionEnabled = false
            isVerticalMapRepetitionEnabled = false
            setScrollableAreaLimitLatitude(MapView.getTileSystem().maxLatitude, MapView.getTileSystem().minLatitude, 0)
            minZoomLevel = 3.0
            maxZoomLevel = 19.0
        }
    }
    val density = context.resources.displayMetrics.density
    val dots = remember { SitesOverlay(density).also { map.overlays.add(it) } }
    val myLocation = remember {
        MyLocationNewOverlay(GpsMyLocationProvider(context), map).apply {
            val dot = meDot(density)
            setPersonIcon(dot); setDirectionIcon(dot)
            setPersonAnchor(0.5f, 0.5f); setDirectionAnchor(0.5f, 0.5f)
            isDrawAccuracyEnabled = false
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            myLocation.disableMyLocation()
            map.onDetach()
        }
    }
    // GPS and map downloads only while the map is on screen
    androidx.lifecycle.compose.LifecycleStartEffect(map) {
        map.onResume()
        if (map.overlays.contains(myLocation)) myLocation.enableMyLocation()
        onStopOrDispose {
            myLocation.disableMyLocation()
            map.onPause()
        }
    }

    // The look: plain (grey) or the full-colour map
    LaunchedEffect(detailed, dark) {
        map.overlayManager.tilesOverlay.setColorFilter(if (detailed) (if (dark) TilesOverlay.INVERT_COLORS else null) else plainTiles(dark))
        map.overlayManager.tilesOverlay.loadingBackgroundColor = if (dark) 0xFF202124.toInt() else 0xFFEDEDED.toInt()
        map.overlayManager.tilesOverlay.loadingLineColor = if (dark) 0xFF2A2B2E.toInt() else 0xFFE3E3E3.toInt()
        map.invalidate()
    }

    fun showMe() {
        myLocation.enableMyLocation()
        if (!map.overlays.contains(myLocation)) map.overlays.add(0, myLocation)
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
                    .increaseByScale(1.8f), false)
            }
            placed.size == 1 -> { map.controller.setZoom(15.0); map.controller.setCenter(GeoPoint(placed[0].latitude!!, placed[0].longitude!!)) }
            hasLocationPermission(context) -> showMe()
            else -> map.controller.setZoom(4.0)
        }
        if (hasLocationPermission(context)) {
            myLocation.enableMyLocation()
            map.overlays.add(0, myLocation)
        }
    }

    // The dots follow the sites, the selection and the route (just a redraw, nothing is rebuilt)
    SideEffect {
        dots.sites = placed
        dots.selected = selected?.id
        dots.route = route.map { it.id }
        dots.dark = dark
        dots.onTap = { site ->
            if (routing) {
                if (site != null) {
                    val stop = route.indexOfFirst { it.id == site.id }
                    if (stop >= 0) route.removeAt(stop) else if (route.size < 10) route.add(site)
                }
            } else {
                selected = site
                // Keep the dot in view above the card that opens at the bottom
                site?.let { map.controller.animateTo(GeoPoint(it.latitude!!, it.longitude!!)) }
            }
        }
        dots.onLongPress = { p -> if (canEdit && !routing) adding = p }
        map.invalidate()
    }

    adding?.let { point ->
        AddSiteHereDialog(app, point, onDismiss = { adding = null }, onAdded = { site ->
            adding = null
            selected = site
            reload()
        })
    }

    // Clipped: the map would draw over the List and Map tabs above it
    Box(Modifier.fillMaxSize().clipToBounds()) {
        AndroidView({ map }, Modifier.fillMaxSize())

        Column(Modifier.align(Alignment.TopStart).padding(12.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val chip = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surface)
                FilterChip(selected = routing, onClick = { routing = !routing; route.clear(); selected = null }, colors = chip,
                    label = { Text(if (routing) "Planning a route" else "Plan a route") })
                FilterChip(selected = detailed, onClick = { detailed = !detailed; prefs.edit().putBoolean("detailed", detailed).apply() },
                    colors = chip, label = { Text("Detailed map") })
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
            containerColor = MaterialTheme.colorScheme.surface,
            modifier = Modifier.align(Alignment.CenterEnd).padding(12.dp),
        ) { Icon(Icons.Outlined.MyLocation, "Where I am") }

        Text("© OpenStreetMap contributors", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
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
            MainButton(enabled = name.isNotBlank() && !busy, onClick = {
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
