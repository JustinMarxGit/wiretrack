package io.github.justinmarxgit.wiretrack.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Notes
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.MediaItem
import io.github.justinmarxgit.wiretrack.data.Meta
import io.github.justinmarxgit.wiretrack.data.Site
import io.github.justinmarxgit.wiretrack.data.StatusDef
import io.github.justinmarxgit.wiretrack.data.Ticket
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import java.io.File

/** Statuses and priorities from the server, loaded once per session. */
object MetaCache {
    var meta: Meta? = null
    suspend fun get(app: WireTrackApp): Meta = meta ?: app.api.meta().also { meta = it }
    fun label(key: String) = meta?.statuses?.firstOrNull { it.key == key }?.label ?: key.replaceFirstChar { it.uppercase() }
}

@Composable
fun priorityColor(priority: String): Color = when (priority) {
    "urgent" -> MaterialTheme.colorScheme.error
    "high" -> Color(0xFFE8A10F)
    "low" -> MaterialTheme.colorScheme.outline
    else -> MaterialTheme.colorScheme.secondary
}

@Composable
fun StatusPill(text: String, closed: Boolean = false) {
    Surface(
        color = if (closed) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium,
            color = if (closed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

// The Tickets tab -------------------------------------------------------------------------------

private enum class Filter(val label: String) { Open("Open"), Mine("Mine"), Closed("Closed"), All("All") }

@Composable
fun TicketsTab(app: WireTrackApp, canCreate: Boolean, open: (Sub) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.Open) }
    var tickets by remember { mutableStateOf<List<Ticket>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    val look by app.looks.look.collectAsState()
    // At a job site: its tickets first, until "Show all" (which lasts until the next site)
    val here by app.tracker.here.collectAsState()
    var showAllAt by rememberSaveable { mutableStateOf<String?>(null) }
    val atSite = here?.takeIf { it.id != showAllAt }
    val sent by app.offline.sent.collectAsState()

    LaunchedEffect(query, filter, reload, atSite?.id, sent) {
        if (query.isNotEmpty()) kotlinx.coroutines.delay(250) // wait for typing to pause
        try {
            MetaCache.get(app)
            val site = atSite?.id
            tickets = when (filter) {
                Filter.Open -> app.api.tickets(query, open = true, siteId = site)
                Filter.Mine -> app.api.tickets(query, open = true, assignee = "me", siteId = site)
                Filter.Closed -> app.api.tickets(query, open = false, siteId = site)
                Filter.All -> app.api.tickets(query, open = null, siteId = site)
            }
            error = null
        } catch (e: Exception) {
            error = e.friendly()
        }
    }

    Scaffold(
        floatingActionButton = {
            if (canCreate) ExtendedFloatingActionButton(
                onClick = { open(Sub.NewTicket(null)) },
                icon = { Icon(Icons.Outlined.Add, null) },
                text = { Text("New ticket") },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                placeholder = { Text("Search number, title, site") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Filter.entries.forEach { f ->
                    FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.label) })
                }
                IconButton(onClick = { reload++ }) { Icon(Icons.Outlined.Refresh, "Refresh") }
            }
            atSite?.let { h ->
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("At ${h.name}: showing ${tickets?.size ?: 0} ticket${if (tickets?.size == 1) "" else "s"}",
                            Modifier.weight(1f), color = MaterialTheme.colorScheme.onPrimaryContainer)
                        TextButton(onClick = { showAllAt = h.id }) { Text("Show all") }
                    }
                }
            }
            error?.let { Box(Modifier.padding(16.dp)) { ErrorBox(it) } }
            val list = tickets
            when {
                list == null && error == null -> Loading()
                list != null && list.isEmpty() -> Column(Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (query.isBlank()) "No tickets here yet" else "Nothing matches \"$query\"",
                        style = MaterialTheme.typography.titleMedium)
                    if (canCreate && query.isBlank()) Muted("Tap New ticket to start one.")
                }
                list != null -> LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(list, key = { it.id }) { t -> TicketCard(t, look) { open(Sub.Ticket(t.id)) } }
                }
            }
        }
    }
}

@Composable
private fun TicketCard(t: Ticket, look: io.github.justinmarxgit.wiretrack.data.Look, onClick: () -> Unit) {
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.padding(14.dp)) {
            Box(Modifier.width(4.dp).height(56.dp).padding(end = 0.dp)) {
                Surface(color = priorityColor(t.priority), shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxSize()) {}
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t.number, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    StatusPill(MetaCache.label(t.status), closed = t.closedAt != null)
                }
                Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val bits = listOfNotNull(t.site?.name?.takeIf { look.ticketCardSite },
                    t.assignee?.name?.takeIf { look.ticketCardAssignee }, if (t.media > 0) "${t.media} photo/video" else null,
                    if (t.notes > 0) "${t.notes} note${if (t.notes == 1) "" else "s"}" else null)
                if (bits.isNotEmpty()) Muted(bits.joinToString(" · "))
            }
        }
    }
}

// New ticket --------------------------------------------------------------------------------------

@Composable
fun NewTicketScreen(app: WireTrackApp, presetSite: Site?, onCreated: (String) -> Unit, onBack: () -> Unit,
                    myId: String?) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var priority by remember { mutableStateOf("normal") }
    var site by remember { mutableStateOf(presetSite) }
    var assignToMe by remember { mutableStateOf(true) }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    if (picking) SitePicker(app, onPick = { site = it; picking = false }, onDismiss = { picking = false })

    Page("New ticket", onBack = onBack) {
        Field(title, { title = it; error = null }, "Title", supporting = "Short, e.g. \"DB board tripping\"")
        OutlinedTextField(description, { description = it }, label = { Text("Description") },
            minLines = 3, modifier = Modifier.fillMaxWidth())
        Text("Site", style = MaterialTheme.typography.titleSmall)
        ListItem(
            headlineContent = { Text(site?.name ?: "No site") },
            supportingContent = { Text(site?.address?.ifBlank { null } ?: "Tap to choose or add a site") },
            leadingContent = { Icon(Icons.Outlined.LocationOn, null) },
            modifier = Modifier.clickable { picking = true },
        )
        Text("Priority", style = MaterialTheme.typography.titleSmall)
        PriorityPicker(priority) { priority = it }
        if (myId != null) {
            FilterChip(selected = assignToMe, onClick = { assignToMe = !assignToMe }, label = { Text("Assign to me") })
        }
        ErrorBox(error)
        BigButton("Create ticket", {
            busy = true; error = null
            scope.launch {
                try {
                    val t = app.api.createTicket(buildJsonObject {
                        put("id", java.util.UUID.randomUUID().toString())
                        put("title", title.trim()); put("description", description.trim()); put("priority", priority)
                        site?.let { put("site_id", it.id) }
                        if (assignToMe && myId != null) put("assignee_id", myId)
                    })
                    onCreated(t.id)
                } catch (e: Exception) {
                    error = e.friendly()
                } finally {
                    busy = false
                }
            }
        }, busy = busy, enabled = title.isNotBlank())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PriorityPicker(selected: String, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("low" to "Low", "normal" to "Normal", "high" to "High", "urgent" to "Urgent").forEach { (k, label) ->
            FilterChip(selected = selected == k, onClick = { onSelect(k) }, label = { Text(label) })
        }
    }
}

/** Choose a site, or add a new one right here without leaving the ticket. */
@Composable
fun SitePicker(app: WireTrackApp, onPick: (Site?) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var sites by remember { mutableStateOf<List<Site>>(emptyList()) }
    var adding by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newAddress by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(query) {
        try { sites = app.api.sites(query) } catch (e: Exception) { error = e.friendly() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (adding) "New site" else "Choose a site") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (adding) {
                    Field(newName, { newName = it }, "Site name")
                    Field(newAddress, { newAddress = it }, "Address (optional)")
                    Muted("You can add the customer and location later under Sites.")
                } else {
                    OutlinedTextField(query, { query = it }, placeholder = { Text("Search sites") }, singleLine = true,
                        leadingIcon = { Icon(Icons.Outlined.Search, null) }, modifier = Modifier.fillMaxWidth())
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        item {
                            ListItem(headlineContent = { Text("+ New site", color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold) },
                                modifier = Modifier.clickable { adding = true; newName = query })
                        }
                        items(sites, key = { it.id }) { s ->
                            ListItem(headlineContent = { Text(s.name) },
                                supportingContent = s.address.takeIf { it.isNotBlank() }?.let { { Text(it, maxLines = 1) } },
                                modifier = Modifier.clickable { onPick(s) })
                        }
                        item { ListItem(headlineContent = { Text("No site") }, modifier = Modifier.clickable { onPick(null) }) }
                    }
                }
                ErrorBox(error)
            }
        },
        confirmButton = {
            if (adding) TextButton(enabled = newName.isNotBlank(), onClick = {
                scope.launch {
                    try {
                        onPick(app.api.createSite(buildJsonObject {
                            put("id", java.util.UUID.randomUUID().toString())
                            put("name", newName.trim()); put("address", newAddress.trim())
                        }))
                    } catch (e: Exception) { error = e.friendly() }
                }
            }) { Text("Add site") }
        },
        dismissButton = { TextButton(onClick = { if (adding) adding = false else onDismiss() }) { Text(if (adding) "Back" else "Cancel") } },
    )
}

// One ticket ----------------------------------------------------------------------------------------

internal fun cameraUri(context: Context, ext: String): Uri {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    val file = File(dir, "${System.currentTimeMillis()}.$ext")
    return FileProvider.getUriForFile(context, context.packageName + ".files", file)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TicketScreen(app: WireTrackApp, id: String, canEdit: Boolean, canDelete: Boolean, open: (Sub) -> Unit,
                 onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ticket by remember { mutableStateOf<Ticket?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var noteText by remember { mutableStateOf("") }
    var addingNote by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var pendingCamera by remember { mutableStateOf<Uri?>(null) }
    var deleting by remember { mutableStateOf(false) }
    val uploads by app.uploads.items.collectAsState()
    val finished by app.uploads.finished.collectAsState()

    LaunchedEffect(reload, finished) {
        try { MetaCache.get(app); ticket = app.api.ticket(id); error = null } catch (e: Exception) { error = e.friendly() }
    }

    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        pendingCamera?.let { if (ok) app.uploads.add(id, it, video = false) }
    }
    val takeVideo = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { ok ->
        pendingCamera?.let { if (ok) app.uploads.add(id, it, video = true) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(20)) { uris ->
        uris.forEach { uri ->
            val video = context.contentResolver.getType(uri)?.startsWith("video") == true
            app.uploads.add(id, uri, video)
        }
    }

    fun change(body: kotlinx.serialization.json.JsonObject) {
        scope.launch {
            try { ticket = app.api.updateTicket(id, body).let { t -> t.copy(notesList = ticket?.notesList ?: emptyList(),
                mediaList = ticket?.mediaList ?: emptyList()) } } catch (e: Exception) { error = e.friendly() }
        }
    }

    val t = ticket
    if (deleting && t != null) DeleteTicketDialog(app, t, onDismiss = { deleting = false }, onDeleted = onBack)
    if (editing && t != null) {
        EditTicketDialog(app, t, onDismiss = { editing = false }) { editing = false; reload++ }
    }
    if (addingNote) {
        AlertDialog(
            onDismissRequest = { addingNote = false },
            title = { Text("Internal note") },
            text = {
                Column {
                    OutlinedTextField(noteText, { noteText = it }, minLines = 4, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("What was found, done or needed") })
                    Muted("Only people using WireTrack see internal notes.")
                }
            },
            confirmButton = {
                TextButton(enabled = noteText.isNotBlank(), onClick = {
                    scope.launch {
                        try { app.api.addNote(id, noteText.trim()); noteText = ""; addingNote = false; reload++ }
                        catch (e: Exception) { error = e.friendly() }
                    }
                }) { Text("Add note") }
            },
            dismissButton = { TextButton(onClick = { addingNote = false }) { Text("Cancel") } },
        )
    }

    Page(t?.number ?: "Ticket", onBack = onBack, actions = {
        if (canEdit && t != null) IconButton(onClick = { editing = true }) { Icon(Icons.Outlined.Edit, "Edit") }
    }) {
        ErrorBox(error)
        if (t == null) return@Page Loading()
        Text(t.title, style = MaterialTheme.typography.headlineSmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(MetaCache.label(t.status), closed = t.closedAt != null)
            Text(t.priority.replaceFirstChar { it.uppercase() } + " priority", color = priorityColor(t.priority),
                style = MaterialTheme.typography.labelLarge)
        }
        if (t.description.isNotBlank()) Text(t.description)
        t.site?.let { s ->
            ListItem(headlineContent = { Text(s.name) }, leadingContent = { Icon(Icons.Outlined.LocationOn, null) },
                modifier = Modifier.clickable { open(Sub.Site(s.id)) })
        }
        ListItem(headlineContent = { Text(t.assignee?.name ?: "Not assigned") },
            supportingContent = { Text("Opened by ${t.createdBy} · ${shortTime(t.createdAt)}") },
            leadingContent = { Icon(Icons.Outlined.PersonOutline, null) })

        if (canEdit) {
            // The things done most on site, big and within thumb reach
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                QuickAction("Photo", Icons.Outlined.PhotoCamera, Modifier.weight(1f)) {
                    cameraUri(context, "jpg").also { pendingCamera = it; takePhoto.launch(it) }
                }
                QuickAction("Video", Icons.Outlined.Videocam, Modifier.weight(1f)) {
                    cameraUri(context, "mp4").also { pendingCamera = it; takeVideo.launch(it) }
                }
                QuickAction("Gallery", Icons.Outlined.Image, Modifier.weight(1f)) {
                    pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                }
                QuickAction("Note", Icons.Outlined.Notes, Modifier.weight(1f)) { addingNote = true }
            }
            Text("Status", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (MetaCache.meta?.statuses ?: emptyList<StatusDef>()).forEach { st ->
                    FilterChip(selected = t.status == st.key, onClick = { change(buildJsonObject { put("status", st.key) }) },
                        label = { Text(st.label) })
                }
            }
        }

        val mine = uploads.filter { it.ticketId == id }
        if (mine.isNotEmpty()) {
            Text("Uploading", style = MaterialTheme.typography.titleSmall)
            mine.forEach { u ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(if (u.video) "Video" else "Photo")
                        if (u.error != null) {
                            Text(u.error, color = MaterialTheme.colorScheme.error)
                            Row {
                                TextButton(onClick = { app.uploads.retry(u.id) }) { Text("Try again") }
                                TextButton(onClick = { app.uploads.dismiss(u.id) }) { Text("Remove") }
                            }
                        } else {
                            LinearProgressIndicator(progress = { u.progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                        }
                    }
                }
            }
        }

        TicketTime(app, t)

        TicketParts(app, t, canEdit, open)

        if (t.mediaList.isNotEmpty()) {
            Text("Photos and videos (${t.mediaList.size})", style = MaterialTheme.typography.titleSmall)
            MediaGrid(app, t.mediaList) { m -> open(Sub.Media(m.id, m.kind, t.number)) }
        }

        Text("Notes", style = MaterialTheme.typography.titleSmall)
        if (t.notesList.isEmpty()) Muted("No notes yet.")
        t.notesList.forEach { n ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Muted("${n.author} · ${shortTime(n.createdAt)}${if (n.editedAt != null) " · edited" else ""}")
                    Text(n.body, Modifier.padding(top = 4.dp))
                }
            }
        }
        if (canDelete) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            TextButton(onClick = { deleting = true }) {
                Text("Delete ticket", color = MaterialTheme.colorScheme.error)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Parts on this ticket, and Add part from the inventory. */
@Composable
private fun TicketParts(app: WireTrackApp, t: Ticket, canEdit: Boolean, open: (Sub) -> Unit) {
    var parts by remember { mutableStateOf<List<io.github.justinmarxgit.wiretrack.data.Item>?>(null) }
    var picking by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<io.github.justinmarxgit.wiretrack.data.Item?>(null) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(t.id, reload) { parts = runCatching { app.api.ticketParts(t.id) }.getOrNull() }
    val list = parts ?: return  // no inventory permission: no parts section
    if (picking) PartPicker(app, onDismiss = { picking = false }) { picking = false; chosen = it }
    chosen?.let { item ->
        ItemActionDialog(app, item, "allocate", presetTicket = t, onDismiss = { chosen = null }) { chosen = null; reload++ }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Parts (${list.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (canEdit) TextButton(onClick = { picking = true }) { Text("+ Add part") }
    }
    list.forEach { p ->
        ListItem(
            headlineContent = { Text(p.name) },
            supportingContent = { Text(listOfNotNull(p.amount, if (p.status == "installed") "installed" else "not installed yet",
                p.installLocation.ifBlank { null }, p.serial?.let { "SN $it" }).joinToString(" · ")) },
            modifier = Modifier.clickable { open(Sub.Item(p.id)) },
        )
    }
}

/** Search stock to put on a ticket. */
@Composable
private fun PartPicker(app: WireTrackApp, onDismiss: () -> Unit, onPick: (io.github.justinmarxgit.wiretrack.data.Item) -> Unit) {
    var query by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<io.github.justinmarxgit.wiretrack.data.Item>>(emptyList()) }
    LaunchedEffect(query) {
        if (query.isNotEmpty()) kotlinx.coroutines.delay(200)
        items = runCatching { app.api.items(mapOf("q" to query, "status" to "in_stock", "sort" to "name")) }.getOrDefault(emptyList())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a part from stock") },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, placeholder = { Text("Search name, serial, part no.") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) }, modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(items, key = { it.id }) { i ->
                        ListItem(headlineContent = { Text(i.name) },
                            supportingContent = { Text(listOfNotNull(i.amount, i.stockPlace?.name, i.serial?.let { "SN $it" }).joinToString(" · ")) },
                            leadingContent = { ItemThumb(i, 44.dp) },
                            modifier = Modifier.clickable { onPick(i) })
                    }
                    if (items.isEmpty()) item { Muted(if (query.isBlank()) "Nothing in stock yet." else "Nothing in stock matches.") }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Deleting can't be undone, so the ticket number has to be typed again. */
@Composable
private fun DeleteTicketDialog(app: WireTrackApp, t: Ticket, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val matches = typed.trim() == t.number
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete ${t.number}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("\"${t.title}\" and all its notes, photos and videos are removed for everyone. This can't be undone.")
                Text("Type the ticket number to confirm:", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(typed, { typed = it; error = null }, singleLine = true, placeholder = { Text(t.number) },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Ascii, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth())
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = matches && !busy, onClick = {
                busy = true
                scope.launch {
                    try { app.api.deleteTicket(t.id, typed.trim()); onDeleted() }
                    catch (e: Exception) { error = e.friendly() } finally { busy = false }
                }
            }) { Text("Delete", color = if (matches) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun QuickAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier,
                        onClick: () -> Unit) {
    Surface(onClick = onClick, color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium,
        modifier = modifier.heightIn(min = 72.dp)) {
        Column(Modifier.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Icon(icon, null)
            Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
internal fun MediaGrid(app: WireTrackApp, items: List<MediaItem>, onOpen: (MediaItem) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { m ->
                    Box(Modifier.weight(1f).aspectRatio(1f).clickable { onOpen(m) }) {
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxSize()) {
                            if (m.hasThumb) AsyncImage(app.api.thumbUrl(m.id), contentDescription = m.caption.ifBlank { m.kind },
                                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                        if (m.kind == "video") Icon(Icons.Outlined.PlayCircle, "Video", tint = Color.White,
                            modifier = Modifier.align(Alignment.Center).size(40.dp))
                    }
                }
                // Keep the last row's tiles the same size
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun EditTicketDialog(app: WireTrackApp, t: Ticket, onDismiss: () -> Unit, onSaved: () -> Unit) {
    var title by remember { mutableStateOf(t.title) }
    var description by remember { mutableStateOf(t.description) }
    var priority by remember { mutableStateOf(t.priority) }
    var site by remember { mutableStateOf(t.site?.let { Site(it.id, it.name) }) }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    if (picking) SitePicker(app, onPick = { site = it; picking = false }, onDismiss = { picking = false })
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit ${t.number}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(title, { title = it }, "Title")
                OutlinedTextField(description, { description = it }, label = { Text("Description") }, minLines = 3,
                    modifier = Modifier.fillMaxWidth())
                PriorityPicker(priority) { priority = it }
                TextButton(onClick = { picking = true }) { Text("Site: ${site?.name ?: "none"}") }
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank(), onClick = {
                scope.launch {
                    try {
                        app.api.updateTicket(t.id, buildJsonObject {
                            put("title", title.trim()); put("description", description.trim()); put("priority", priority)
                            if (site == null) put("clear_site", true) else put("site_id", site!!.id)
                        })
                        onSaved()
                    } catch (e: Exception) { error = e.friendly() }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// Viewing a photo or video ------------------------------------------------------------------------------

@Composable
fun MediaScreen(app: WireTrackApp, id: String, kind: String, number: String, onBack: () -> Unit) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var full by remember { mutableStateOf(false) }
    if (full) {
        androidx.activity.compose.BackHandler { full = false }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            VideoPlayer(app, id, Modifier.fillMaxSize(), fullscreen = true, onFullscreen = { full = it })
        }
        return
    }
    Page("$number · ${if (kind == "video") "Video" else "Photo"}", onBack = onBack) {
        ErrorBox(error)
        if (kind == "photo") {
            AsyncImage(app.api.fileUrl(id), contentDescription = "Photo", contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth())
        } else {
            VideoPlayer(app, id, Modifier.fillMaxWidth().aspectRatio(16f / 9f), onFullscreen = { full = it })
            // Still possible to open it in another app, e.g. to share it
            SecondButton(if (busy) "Getting the video…" else "Open in another app", {
                busy = true; error = null
                scope.launch {
                    try {
                        val file = withContext(Dispatchers.IO) {
                            val dir = File(context.cacheDir, "media").apply { mkdirs() }
                            val out = File(dir, "$id.mp4")
                            if (!out.exists()) {
                                app.api.client.newCall(Request.Builder().url(app.api.fileUrl(id)).build()).execute().use { r ->
                                    if (!r.isSuccessful) throw IllegalStateException("The video couldn't be loaded (${r.code}).")
                                    out.outputStream().use { r.body.byteStream().copyTo(it) }
                                }
                            }
                            out
                        }
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } catch (e: Exception) {
                        error = e.friendly()
                    } finally {
                        busy = false
                    }
                }
            }, enabled = !busy)
        }
    }
}
