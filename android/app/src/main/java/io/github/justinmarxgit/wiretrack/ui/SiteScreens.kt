package io.github.justinmarxgit.wiretrack.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Directions
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Site
import io.github.justinmarxgit.wiretrack.data.Ticket
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.coroutines.resume

@Composable
fun SitesTab(app: WireTrackApp, canEdit: Boolean, open: (Sub) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var showMap by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var sites by rememberCached<List<Site>>("sites")
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(query, reload) {
        if (query.isNotEmpty()) kotlinx.coroutines.delay(250)
        try { sites = app.api.sites(query); error = null } catch (e: Exception) { error = e.friendly() }
    }
    Scaffold(floatingActionButton = {
        // On the map, a long-press adds a site where it's needed instead
        if (canEdit && !showMap) ExtendedFloatingActionButton(onClick = { open(Sub.Site(null)) },
            icon = { Icon(Icons.Outlined.Add, "New site") }, text = { Text("New site") })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !showMap, onClick = { showMap = false }, label = { Text("List") },
                    leadingIcon = { Icon(Icons.Outlined.List, null) })
                FilterChip(selected = showMap, onClick = { showMap = true }, label = { Text("Map") },
                    leadingIcon = { Icon(Icons.Outlined.Map, null) })
            }
            if (showMap) {
                val list = sites
                if (list == null) Loading() else SitesMap(app, list, canEdit, open) { reload++ }
                return@Column
            }
            OutlinedTextField(query, { query = it }, placeholder = { Text("Search sites or customers") }, singleLine = true,
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
            error?.let { Box(Modifier.padding(16.dp)) { ErrorBox(it) } }
            val list = sites
            when {
                list == null && error == null -> Loading()
                list != null && list.isEmpty() -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(if (query.isBlank()) "No sites yet. Add the places you work at." else "Nothing matches \"$query\"")
                }
                list != null -> LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(list, key = { it.id }) { s ->
                        Card(onClick = { open(Sub.Site(s.id)) }, modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                            Column(Modifier.padding(14.dp)) {
                                Text(s.name, style = MaterialTheme.typography.titleMedium)
                                val bits = listOfNotNull(s.customerName.ifBlank { null }, s.address.ifBlank { null },
                                    if (s.ticketsOpen > 0) "${s.ticketsOpen} open" else null)
                                if (bits.isNotEmpty()) Muted(bits.joinToString(" · "))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One fresh GPS/network fix, or the last known one if a fix can't be had quickly. */
@SuppressLint("MissingPermission")
suspend fun currentLocation(context: Context): Location? {
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).firstOrNull { lm.isProviderEnabled(it) }
        ?: return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        return suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            lm.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(context)) { loc ->
                cont.resume(loc ?: lm.getLastKnownLocation(provider))
            }
        }
    }
    @Suppress("DEPRECATION")
    return lm.getLastKnownLocation(provider)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SiteScreen(app: WireTrackApp, id: String?, canEdit: Boolean, canDelete: Boolean, open: (Sub) -> Unit,
               onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // What was shown last time: back on this page it's there straight away, at the same scroll position
    val seen = remember(id) { id?.let { ScreenCache.get<Site>("site:$it") } }
    var loaded by remember { mutableStateOf(id == null || seen != null) }
    var name by remember { mutableStateOf(seen?.name ?: "") }
    var address by remember { mutableStateOf(seen?.address ?: "") }
    var customer by remember { mutableStateOf(seen?.customerName ?: "") }
    var phone by remember { mutableStateOf(seen?.customerPhone ?: "") }
    var notes by remember { mutableStateOf(seen?.notes ?: "") }
    var lat by remember { mutableStateOf(seen?.latitude) }
    var lng by remember { mutableStateOf(seen?.longitude) }
    var radius by remember { mutableStateOf(seen?.radiusM?.toFloat() ?: 100f) }
    var tickets by remember { mutableStateOf(id?.let { ScreenCache.get<List<Ticket>>("site-tickets:$it") } ?: emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var locating by remember { mutableStateOf(false) }
    var looking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var savedNote by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    // A site opens to read; the pencil changes it (a new one starts in the form)
    var editing by remember { mutableStateOf(id == null) }
    var menu by remember { mutableStateOf(false) }

    var saved by remember { mutableStateOf(seen) }
    fun fill(s: Site) {
        name = s.name; address = s.address; customer = s.customerName; phone = s.customerPhone; notes = s.notes
        lat = s.latitude; lng = s.longitude; radius = s.radiusM.toFloat()
    }

    LaunchedEffect(id) {
        if (id == null) return@LaunchedEffect
        try {
            val s = app.api.sites().firstOrNull { it.id == id } ?: throw IllegalStateException("That site doesn't exist.")
            saved = s
            if (!editing || !loaded) fill(s)  // not over what's being typed
            tickets = app.api.tickets(open = null, siteId = id)
            ScreenCache.put("site:$id", s); ScreenCache.put("site-tickets:$id", tickets)
            loaded = true
        } catch (e: Exception) { error = e.friendly() }
    }

    fun locate() {
        locating = true; error = null
        scope.launch {
            try {
                val loc = currentLocation(context)
                if (loc == null) error = "Couldn't get your location. Is location turned on?"
                else { lat = loc.latitude; lng = loc.longitude }
            } catch (e: Exception) { error = e.friendly() } finally { locating = false }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.any { it }) locate() else error = "WireTrack needs location permission to save where the site is."
    }

    // Leaving the form shows the site as it is again, not what was typed
    val toReading = { saved?.let { fill(it) }; editing = false }
    androidx.activity.compose.BackHandler(enabled = editing && id != null) { toReading() }
    val leave = guardedBack(ready = editing && loaded, now = listOf(name, address, customer, phone, notes, lat, lng, radius),
        onBack = if (id != null && editing) toReading else onBack)
    fun directions() {
        try { openInMaps(context, address.ifBlank { name }, lat, lng, "Directions with") }
        catch (e: Exception) { error = "No maps app is installed." }
    }
    fun call() = context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${phone.filter { it.isDigit() || it == '+' }}")))

    Page(if (id == null) "New site" else name.ifBlank { "Site" }, onBack = leave,
        actions = {
            if (id != null && !editing) {
                if (canEdit) IconButton(onClick = { editing = true; savedNote = null }) { Icon(Icons.Outlined.Edit, "Edit") }
                if (canDelete) Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; deleting = true })
                    }
                }
            }
        }) {
        ErrorBox(error)
        if (!loaded) return@Page Loading()
        savedNote?.let { NoteBox(it) }
        if (!editing && id != null) {
            HeaderCard {
                Text(name, style = MaterialTheme.typography.headlineSmall)
                if (address.isNotBlank()) Text(address)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (customer.isNotBlank()) InfoChip(Icons.Outlined.PersonOutline, customer)
                    if (phone.isNotBlank()) InfoChip(Icons.Outlined.Phone, phone) { call() }
                    if (lat == null) InfoChip(Icons.Outlined.LocationOff, "No location yet", onClick = if (canEdit) { { editing = true } } else null)
                }
                if (notes.isNotBlank()) Text(notes, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ActionRow {
                if (lat != null || address.isNotBlank()) ActionIcon("Directions", Icons.Outlined.Directions) { directions() }
                if (phone.isNotBlank()) ActionIcon("Call ${customer.ifBlank { "the customer" }}", Icons.Outlined.Phone) { call() }
                ActionIcon("New ticket here", Icons.Outlined.Add) { open(Sub.NewTicket(Site(id, name, address))) }
            }
            val (openOnes, closedOnes) = tickets.partition { it.closedAt == null }
            Text("Tickets here" + if (tickets.isNotEmpty()) " (${openOnes.size} open)" else "", style = MaterialTheme.typography.titleSmall)
            if (tickets.isEmpty()) Muted("No tickets at this site yet.")
            (openOnes + closedOnes).forEach { t ->
                ListItem(headlineContent = { Text(t.title) },
                    supportingContent = { Text(t.number) },
                    trailingContent = { StatusPill(MetaCache.label(t.status), closed = t.closedAt != null, color = statusColor(t.status)) },
                    modifier = Modifier.clickable { open(Sub.Ticket(t.id)) })
            }
            return@Page
        }
        Field(name, { name = it }, "Site name")
        Field(address, { address = it }, "Address")
        Field(customer, { customer = it }, "Customer")
        Field(phone, { phone = it }, "Customer phone", keyboard = KeyboardType.Phone)
        LongTextField(notes, { notes = it }, label = "Notes (gate code, where the DB board is…)", minLines = 2)

        // Picking the place in Google Maps or Waze: they share it back to WireTrack
        SecondButton("Find in Google Maps or Waze", {
            try { openInMaps(context, address.ifBlank { name }.ifBlank { "" }, null, null, "Find the site with") }
            catch (e: Exception) { error = "No maps app is installed." }
        })
        Muted("Find the place there, then Share it to WireTrack.")
        if (address.isNotBlank()) SecondButton(if (looking) "Looking up the address…" else "Look up this address", {
            looking = true; error = null
            scope.launch {
                try {
                    val hit = io.github.justinmarxgit.wiretrack.data.Places.lookup(address)
                    if (hit == null) error = "That address wasn't found. Try adding the town, or use your maps app."
                    else { lat = hit.lat; lng = hit.lng; savedNote = "Found it. Save the site to keep the location." }
                } catch (e: Exception) { error = e.friendly() } finally { looking = false }
            }
        }, enabled = !looking)

        Text("Location", style = MaterialTheme.typography.titleSmall)
        Muted(if (lat != null) "%.5f, %.5f".format(lat, lng) + " · tickets filter to this site when you're within ${radius.toInt()} m"
              else "Stand on site and tap below, so WireTrack knows when you're here.")
        SecondButton(if (locating) "Getting your location…" else if (lat == null) "Use my location" else "Update to my location", {
            val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            if (fine || coarse) locate()
            else permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }, enabled = !locating)
        if (lat != null) {
            Text("On-site distance: ${radius.toInt()} m")
            Slider(value = radius, onValueChange = { radius = (it / 10).toInt() * 10f }, valueRange = 30f..1000f)
        }

        if (canEdit) BigButton(if (id == null) "Add site" else "Save site", {
            busy = true; error = null; savedNote = null
            scope.launch {
                try {
                    val body = buildJsonObject {
                        put("name", name.trim()); put("address", address.trim()); put("customer_name", customer.trim())
                        put("customer_phone", phone.trim()); put("notes", notes.trim()); put("radius_m", radius.toInt())
                        lat?.let { put("latitude", it) }; lng?.let { put("longitude", it) }
                        if (id == null) put("id", UUID.randomUUID().toString())
                    }
                    if (id == null) { app.api.createSite(body); onBack() } else { saved = app.api.updateSite(id, body); editing = false }
                } catch (e: Exception) { error = e.friendly() } finally { busy = false }
            }
        }, busy = busy, enabled = name.isNotBlank())

    }
    if (deleting && id != null) DeleteSiteDialog(app, id, name, onDismiss = { deleting = false }, onDeleted = onBack)
}

/** Deleting a site needs its name typed again. Tickets, time and installed parts stay, without the site. */
@Composable
private fun DeleteSiteDialog(app: WireTrackApp, id: String, name: String, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var usage by remember { mutableStateOf<io.github.justinmarxgit.wiretrack.data.SiteUsage?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(id) { usage = runCatching { app.api.siteUsage(id) }.getOrNull() }
    val matches = typed.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").equals(
        name.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" "), ignoreCase = true)
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text("Delete $name?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("The site is removed for everyone, with its own photos and visits. This can't be undone.")
                usage?.let { u ->
                    val kept = listOfNotNull(
                        u.tickets.takeIf { it > 0 }?.let { "$it ticket${if (it == 1) "" else "s"}" },
                        u.items.takeIf { it > 0 }?.let { "$it part${if (it == 1) "" else "s"} installed here" },
                        u.timeEntries.takeIf { it > 0 }?.let { "$it time entr${if (it == 1) "y" else "ies"}" })
                    if (kept.isNotEmpty()) NoteBox("${kept.joinToString(", ")} stay, but no longer belong to a site. " +
                        "If the site may come back, edit it instead.")
                    if (u.photos > 0) Muted("${u.photos} photo${if (u.photos == 1) "" else "s"} of the site will be deleted.")
                }
                Text("Type the site's name to confirm:", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(typed, { typed = it; error = null }, singleLine = true, placeholder = { Text(name) },
                    modifier = Modifier.fillMaxWidth())
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = matches && !busy, onClick = {
                busy = true
                scope.launch {
                    try { app.api.deleteSite(id, typed.trim()); onDeleted() }
                    catch (e: Exception) { error = e.friendly() } finally { busy = false }
                }
            }) { Text("Delete", color = if (matches) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
