package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.border
import androidx.compose.material.icons.automirrored.outlined.EventNote
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.SecondaryScrollableTabRow
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Notes
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.AddBox
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.MoreTime
import androidx.compose.material.icons.outlined.MoveToInbox
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Tab
import androidx.compose.runtime.Stable
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import io.github.justinmarxgit.wiretrack.data.Drafts
import io.github.justinmarxgit.wiretrack.data.hadDraft
import io.github.justinmarxgit.wiretrack.data.rememberDraft
import io.github.justinmarxgit.wiretrack.data.MediaItem
import io.github.justinmarxgit.wiretrack.data.Meta
import io.github.justinmarxgit.wiretrack.data.Site
import io.github.justinmarxgit.wiretrack.data.StatusDef
import io.github.justinmarxgit.wiretrack.data.Ticket
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/** Statuses and priorities from the server; refreshed when the app opens, on refresh, and after an admin changes them. */
object MetaCache {
    var meta: Meta? = null
    suspend fun get(app: WireTrackApp): Meta = meta ?: app.api.meta().also { meta = it }
    suspend fun refresh(app: WireTrackApp) { runCatching { app.api.meta() }.onSuccess { meta = it } }
    fun label(key: String) = meta?.statuses?.firstOrNull { it.key == key }?.label ?: key.replaceFirstChar { it.uppercase() }
}

@Composable
fun priorityColor(priority: String): Color = when (priority) {
    "urgent" -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

// New ticket --------------------------------------------------------------------------------------

@Composable
fun NewTicketScreen(app: WireTrackApp, presetSite: Site?, onCreated: (String) -> Unit, onBack: () -> Unit,
                    myId: String?) {
    val restored = hadDraft("ticket:new:title", "ticket:new:description")
    var title by rememberDraft("ticket:new:title")
    var description by rememberDraft("ticket:new:description")
    var priority by remember { mutableStateOf("normal") }
    var site by remember { mutableStateOf(presetSite) }
    var assignToMe by remember { mutableStateOf(true) }
    var dueDate by remember { mutableStateOf<java.time.LocalDate?>(null) }
    var dueTime by remember { mutableStateOf<java.time.LocalTime?>(null) }
    var tags by remember { mutableStateOf<List<String>>(emptyList()) }
    var templates by remember { mutableStateOf<List<io.github.justinmarxgit.wiretrack.data.TicketTemplate>>(emptyList()) }
    LaunchedEffect(Unit) { templates = runCatching { app.api.ticketTemplates() }.getOrDefault(emptyList()) }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    if (picking) SitePicker(app, onPick = { site = it; picking = false }, onDismiss = { picking = false })

    fun create() {
        busy = true; error = null
        scope.launch {
            try {
                val t = app.api.createTicket(buildJsonObject {
                    put("id", java.util.UUID.randomUUID().toString())
                    put("title", title.trim()); put("description", description.trim()); put("priority", priority)
                    site?.let { put("site_id", it.id) }
                    if (assignToMe && myId != null) put("assignee_id", myId)
                    dueDate?.let { put("due_date", it.toString()) }
                    if (dueDate != null) dueTime?.let { put("due_time", it.toString()) }
                    if (tags.isNotEmpty()) put("tags", kotlinx.serialization.json.JsonArray(tags.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                })
                Drafts.clear("ticket:new:title", "ticket:new:description")
                onCreated(t.id)
            } catch (e: Exception) {
                error = e.friendly()
            } finally {
                busy = false
            }
        }
    }

    Page("New ticket", onBack = onBack, bottomBar = { SaveBar("Create ticket", busy, enabled = title.isNotBlank()) { create() } }) {
        if (templates.isNotEmpty()) {
            Text("Start from a template", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                templates.forEach { tp ->
                    androidx.compose.material3.AssistChip({
                        title = tp.title; description = tp.description; priority = tp.priority; tags = tp.tags
                    }, { Text(tp.name) })
                }
            }
        }
        DraftHint(restored) { title = ""; description = ""; Drafts.clear("ticket:new:title", "ticket:new:description") }
        Field(title, { title = it; error = null }, "Title", supporting = "Short, e.g. \"DB board tripping\"")
        LongTextField(description, { description = it }, label = "Description")
        FactRow("Site", site?.name ?: "Choose or add one", Icons.Outlined.LocationOn, muted = site == null) { picking = true }
        Text("Priority", style = MaterialTheme.typography.titleSmall)
        PriorityPicker(priority) { priority = it }
        if (myId != null) {
            FilterChip(selected = assignToMe, onClick = { assignToMe = !assignToMe }, label = { Text("Assign to me") })
        }
        Text("Due (optional)", style = MaterialTheme.typography.titleSmall)
        DueRow(dueDate, dueTime) { d, tm -> dueDate = d; dueTime = tm }
        Text("Tags (optional)", style = MaterialTheme.typography.titleSmall)
        TagsField(app, tags) { tags = it }
        ErrorBox(error)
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
    AlertDialog(properties = keepOpen, 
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
            if (adding) MainButton(enabled = newName.isNotBlank(), onClick = {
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TicketScreen(app: WireTrackApp, id: String, canEdit: Boolean, canDelete: Boolean, myId: String?, open: (Sub) -> Unit,
                 onBack: () -> Unit, myRoleId: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ticket by rememberCached<Ticket>("ticket:$id")
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var noteText by remember { mutableStateOf("") }
    var addingNote by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var pendingCamera by rememberSaveable { mutableStateOf<Uri?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var absorbing by remember { mutableStateOf(false) }
    var linking by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf(false) }
    var mergingInto by remember { mutableStateOf(false) }
    var planning by remember { mutableStateOf(false) }
    var statusMenu by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var attach by remember { mutableStateOf(false) }
    var tab by rememberSaveable(id) { mutableStateOf("activity") }
    var queueing by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<StatusDef?>(null) }  // a status that asks for something first
    val uploads by app.uploads.items.collectAsState()
    val finished by app.uploads.finished.collectAsState()

    LaunchedEffect(reload, finished) {
        try { MetaCache.get(app); ticket = app.api.ticket(id); error = null } catch (e: Exception) { error = e.friendly() }
        // Opening a ticket reads its inbox lines
        runCatching { app.api.markRead(ticketId = id) }; app.alerts.refresh()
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
            try { app.api.updateTicket(id, body); reload++ } catch (e: Exception) { error = e.friendly() }
        }
    }

    val t = ticket
    if (deleting && t != null) DeleteTicketDialog(app, t, onDismiss = { deleting = false }, onDeleted = onBack)
    if (editing && t != null) {
        EditTicketDialog(app, t, onDismiss = { editing = false }) { editing = false; reload++ }
    }
    if (addingNote) NoteDialog(app, id, onDismiss = { addingNote = false }, onAdded = { addingNote = false; reload++ })
    if (sending && t != null) SendDialog(app, listOf(t.id), "Send ${t.number} to…", onDismiss = { sending = false }) {
        sending = false; reload++
    }
    if (absorbing && t != null) AbsorbDialog(app, t, onDismiss = { absorbing = false }) { absorbing = false; reload++ }
    if (linking && t != null) LinkDialog(app, t, onDismiss = { linking = false }) { linking = false; reload++ }
    if (summary) SummaryDialog(app, id, onDismiss = { summary = false })
    if (mergingInto && t != null) MergeIntoDialog(app, t, onDismiss = { mergingInto = false }) { main ->
        mergingInto = false; open(Sub.Ticket(main.id))
    }
    if (planning && t != null) TodoDialog(app, null, t, onDismiss = { planning = false }) { planning = false; reload++ }

    if (info && t != null) TicketInfoDialog(t, onDismiss = { info = false })
    if (queueing && t != null) QueueDialog(t, myId, onDismiss = { queueing = false }) { body -> queueing = false; change(body) }
    moving?.let { st ->
        if (t != null) StatusChangeDialog(t, st, statusNeeds(st), onDismiss = { moving = null }) { note ->
            moving = null
            change(buildJsonObject { put("status", st.key); note?.let { put("note", it) } })
        }
    }

    val time = t?.let { rememberTicketTime(app, it) }
    val parts = t?.let { rememberTicketParts(app, it) }
    val runningHere = runningTimer()?.ticketId == id

    if (statusMenu && t != null) Sheet("Status", { statusMenu = false }) {
        MetaCache.meta?.statuses.orEmpty().forEach { st ->
            // The team's workflow may not allow every status from here, or for everyone
            val blocked = statusBlocked(t, st, myRoleId)
            PickRow({
                Column(Modifier.padding(vertical = 8.dp)) {
                    StatusPill(st.label, closed = st.closed, color = statusColor(st.key))
                    blocked?.let { Muted(it) }
                }
            }, chosen = t.status == st.key, enabled = blocked == null) {
                statusMenu = false
                if (st.key != t.status) {
                    if (statusNeeds(st).isNotEmpty()) moving = st else change(buildJsonObject { put("status", st.key) })
                }
            }
        }
    }
    if (attach) ActSheet("Add to the ticket", listOf(
        Act("Take a photo", Icons.Outlined.PhotoCamera) { cameraUri(context, "jpg").also { pendingCamera = it; takePhoto.launch(it) } },
        Act("Record a video", Icons.Outlined.Videocam) { cameraUri(context, "mp4").also { pendingCamera = it; takeVideo.launch(it) } },
        Act("From the gallery", Icons.Outlined.Image) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
    ), onDismiss = { attach = false })
    if (menu && t != null) ActSheet(null, buildList {
        if (canEdit) {
            if (time?.allowed == true) add(Act("Log time", Icons.Outlined.MoreTime) { time.adding = true })
            if (parts?.list != null) add(Act("Add a part", Icons.Outlined.AddBox) { parts.picking = true })
            add(Act("Send to someone", Icons.AutoMirrored.Outlined.Send) { sending = true })
            add(Act("Edit the ticket", Icons.Outlined.Edit) { editing = true })
        }
        add(Act("Add to my plan", Icons.AutoMirrored.Outlined.EventNote) { planning = true })
        add(Act(if (t.following) "Stop following" else "Follow", if (t.following) Icons.Filled.Notifications else Icons.Outlined.NotificationsNone) {
            scope.launch { try { app.api.follow(id, !t.following); reload++ } catch (e: Exception) { error = e.friendly() } }
        })
        add(Act("Summary", Icons.Outlined.Checklist) { summary = true })
        add(Act("Job report (PDF)", Icons.Outlined.Description) { open(Sub.JobCard(t.id, t.number)) })
        if (canEdit) {
            if (t.queue == null && !MetaCache.meta?.queues.isNullOrEmpty()) add(Act("Put in a queue", Icons.Outlined.MoveToInbox) { queueing = true })
            add(Act("Link a ticket", Icons.Outlined.Link) { linking = true })
            if (t.absorbedInto == null) {
                add(Act("Absorb tickets", Icons.Outlined.MergeType) { absorbing = true })
                add(Act("Merge into another ticket", Icons.Outlined.MergeType) { mergingInto = true })
            }
        }
        add(Act("Ticket info", Icons.Outlined.Info) { info = true })
        if (canDelete) add(Act("Delete the ticket", Icons.Outlined.Delete, danger = true) { deleting = true })
    }, onDismiss = { menu = false })

    Page(t?.number ?: "Ticket", onBack = onBack, bottomBar = {
        // The things done most on site, by the thumb
        if (t != null) ActionBar {
            if (canEdit) {
                BarAction("Photo", Icons.Outlined.PhotoCamera) { attach = true }
                BarAction("Note", Icons.Outlined.EditNote) { addingNote = true }
                if (time?.allowed == true) {
                    if (runningHere) BarAction("Stop", Icons.Outlined.Stop, MaterialTheme.colorScheme.error) { time.toggleTimer() }
                    else BarAction("Start timer", Icons.Outlined.PlayArrow) { time.toggleTimer() }
                }
            }
            BarAction("More", Icons.Outlined.MoreHoriz) { menu = true }
        }
    }) {
        ErrorBox(error)
        if (t == null || time == null || parts == null) return@Page Loading()
        TicketTimeDialogs(time)
        TicketPartsDialogs(app, t, parts)

        Text(t.title, style = MaterialTheme.typography.headlineSmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.clip(MaterialTheme.shapes.medium).border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
                .clickable(enabled = canEdit, onClickLabel = "Change status") { statusMenu = true }.heightIn(min = 44.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                StatusPill(MetaCache.label(t.status), closed = t.closedAt != null, color = statusColor(t.status))
                if (canEdit) Icon(Icons.Outlined.ArrowDropDown, null)
            }
            PriorityMark(t.priority, words = true)
            dueText(t)?.let { Text(if (t.overdue) it.replaceFirst("Due", "Was due") else it, style = MaterialTheme.typography.bodyMedium,
                color = if (t.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (t.description.isNotBlank()) LongText(t.description)
        Column {
            HorizontalDivider()
            FactRow("Site", t.site?.name ?: "No site", muted = t.site == null, onClick = t.site?.let { s -> { open(Sub.Site(s.id)) } })
            FactRow("Assigned to", t.assignee?.name ?: "Nobody", muted = t.assignee == null, onClick = if (canEdit) { { sending = true } } else null)
            t.queue?.let { q -> FactRow("Queue", q.name, onClick = if (canEdit) { { queueing = true } } else null) }
            if (t.tags.isNotEmpty()) FactRow("Tags", t.tags.joinToString(", "))
        }
        TicketRelations(app, t, canEdit, open) { reload++ }
        TicketTimeSuggestions(time)
        ErrorBox(time.error)
        uploads.filter { it.ticketId == id }.forEach { u ->
            Column(Modifier.fillMaxWidth()) {
                Text(if (u.video) "Uploading a video" else "Uploading a photo", style = MaterialTheme.typography.bodyMedium)
                if (u.error != null) {
                    Text(u.error, color = MaterialTheme.colorScheme.error)
                    Row {
                        TextButton(onClick = { app.uploads.retry(u.id) }) { Text("Try again") }
                        TextButton(onClick = { app.uploads.dismiss(u.id) }) { Text("Remove") }
                    }
                } else LinearProgressIndicator(progress = { u.progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }

        // The same tabs as on the desktop
        val tabs = listOfNotNull(Triple("activity", "Activity", null), Triple("notes", "Notes", "${t.notesList.size}".takeIf { t.notesList.isNotEmpty() }),
            Triple("photos", "Photos", "${t.mediaList.size}".takeIf { t.mediaList.isNotEmpty() }),
            Triple("time", "Time", duration(time.minutes).takeIf { time.minutes > 0 }).takeIf { time.allowed },
            Triple("parts", "Parts", "${parts.list?.size}".takeIf { !parts.list.isNullOrEmpty() }).takeIf { parts.list != null })
        val at = tabs.indexOfFirst { it.first == tab }.coerceAtLeast(0)
        SecondaryScrollableTabRow(selectedTabIndex = at, containerColor = Color.Transparent, edgePadding = 0.dp, minTabWidth = 64.dp) {
            tabs.forEachIndexed { i, (key, label, count) ->
                Tab(at == i, { tab = key }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = { Text(label + (count?.let { "  $it" } ?: ""), maxLines = 1) })
            }
        }
        when (tabs[at].first) {
            "photos" -> if (t.mediaList.isEmpty()) Empty("No photos or videos yet", if (canEdit) "Add them with Photo below." else null)
                else MediaGrid(app, t.mediaList) { m ->
                    open(Sub.Media(m.id, m.kind, t.number, MediaRevs.of(m.id, m.rev), ticketId = t.id, group = t.mediaList))
                }
            "time" -> TicketTimeList(time, canAdd = canEdit)
            "parts" -> TicketParts(parts, canEdit, open)
            "notes" -> ActivityList(app, t, myId, canEditAll = canDelete, open = open, notesOnly = true) { reload++ }
            else -> ActivityList(app, t, myId, canEditAll = canDelete, open = open) { reload++ }
        }
    }
}

/** A long description starts short, so what happened on the ticket isn't screens away. */
@Composable
private fun LongText(text: String) {
    var all by rememberSaveable(text) { mutableStateOf(false) }
    var more by remember(text) { mutableStateOf(false) }
    Column {
        Text(text, maxLines = if (all) Int.MAX_VALUE else 5, overflow = TextOverflow.Ellipsis, onTextLayout = { if (!all) more = it.hasVisualOverflow })
        if (more) TextButton(onClick = { all = !all }, contentPadding = PaddingValues(0.dp)) { Text(if (all) "Show less" else "Show all of it") }
    }
}

/** Who opened the ticket and who follows it: there when wanted, not taking up the page. */
@Composable
private fun TicketInfoDialog(t: Ticket, onDismiss: () -> Unit) {
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text(t.number) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                InfoLine("Opened by", t.createdBy)
                InfoLine("Opened", shortTime(t.createdAt))
                InfoLine("Priority", t.priority.replaceFirstChar { it.uppercase() })
                InfoLine("Following", t.followers.joinToString(", ").ifBlank { "Nobody" })
                t.closedAt?.let { InfoLine("Closed", shortTime(it)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}

@Composable
private fun InfoLine(label: String, value: String) {
    Column {
        Muted(label)
        Text(value)
    }
}

/** Parts on this ticket: the list behind the header chip, and Add part from the inventory. */
@Stable
class TicketPartsState(val ticketId: String) {
    var list by mutableStateOf(ScreenCache.get<List<io.github.justinmarxgit.wiretrack.data.Item>>("parts:$ticketId"))
    var reload by mutableStateOf(0)
    var picking by mutableStateOf(false)
}

@Composable
private fun rememberTicketParts(app: WireTrackApp, t: Ticket): TicketPartsState {
    val state = remember(t.id) { TicketPartsState(t.id) }
    LaunchedEffect(t.id, state.reload) {
        // No inventory permission: no list, so no parts on the ticket page
        state.list = runCatching { app.api.ticketParts(t.id) }.getOrNull()?.also { ScreenCache.put("parts:${t.id}", it) }
    }
    return state
}

@Composable
private fun TicketPartsDialogs(app: WireTrackApp, t: Ticket, state: TicketPartsState) {
    var chosen by remember { mutableStateOf<io.github.justinmarxgit.wiretrack.data.Item?>(null) }
    if (state.picking) PartPicker(app, onDismiss = { state.picking = false }) { state.picking = false; chosen = it }
    chosen?.let { item ->
        ItemActionDialog(app, item, "allocate", presetTicket = t, onDismiss = { chosen = null }) { chosen = null; state.reload++ }
    }
}

@Composable
private fun TicketParts(state: TicketPartsState, canEdit: Boolean, open: (Sub) -> Unit) {
    val list = state.list.orEmpty()
    if (list.isEmpty()) Muted("No parts on this ticket yet.")
    Column {
        Column { list.forEach { p ->
            ListItem(headlineContent = { Text(p.name) },
                supportingContent = { Text(listOfNotNull(if (p.status == "installed") "Installed" else "Not installed yet",
                    p.installLocation.ifBlank { null }, p.serial?.let { "SN $it" }).joinToString(", ")) },
                trailingContent = { Text(p.amount) }, modifier = Modifier.clickable { open(Sub.Item(p.id)) })
        } }
    }
    if (canEdit) SecondButton("Add a part", { state.picking = true })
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
    AlertDialog(properties = keepOpen, 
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
    AlertDialog(properties = keepOpen, 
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
internal fun MediaGrid(app: WireTrackApp, items: List<MediaItem>, onOpen: (MediaItem) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { m ->
                    Box(Modifier.weight(1f).aspectRatio(1f).clickable { onOpen(m) }) {
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxSize()) {
                            if (m.hasThumb) AsyncImage(app.api.thumbUrl(m.id, MediaRevs.of(m.id, m.rev)), contentDescription = m.caption.ifBlank { m.kind },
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
    val restored = hadDraft("ticket:${t.id}:title", "ticket:${t.id}:description")
    var title by rememberDraft("ticket:${t.id}:title", t.title)
    var description by rememberDraft("ticket:${t.id}:description", t.description)
    var priority by remember { mutableStateOf(t.priority) }
    var site by remember { mutableStateOf(t.site?.let { Site(it.id, it.name) }) }
    var dueDate by remember { mutableStateOf(t.dueDate?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }) }
    var dueTime by remember { mutableStateOf(t.dueTime?.let { runCatching { java.time.LocalTime.parse(it) }.getOrNull() }) }
    var tags by remember { mutableStateOf(t.tags) }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    if (picking) SitePicker(app, onPick = { site = it; picking = false }, onDismiss = { picking = false })
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text("Edit ${t.number}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DraftHint(restored) { title = t.title; description = t.description
                    Drafts.clear("ticket:${t.id}:title", "ticket:${t.id}:description") }
                Field(title, { title = it }, "Title")
                LongTextField(description, { description = it }, label = "Description")
                PriorityPicker(priority) { priority = it }
                TextButton(onClick = { picking = true }) { Text("Site: ${site?.name ?: "none"}") }
                Text("Due", style = MaterialTheme.typography.titleSmall)
                DueRow(dueDate, dueTime) { d, tm -> dueDate = d; dueTime = tm }
                Text("Tags", style = MaterialTheme.typography.titleSmall)
                TagsField(app, tags) { tags = it }
                ErrorBox(error)
            }
        },
        confirmButton = {
            MainButton(enabled = title.isNotBlank(), onClick = {
                scope.launch {
                    try {
                        app.api.updateTicket(t.id, buildJsonObject {
                            put("title", title.trim()); put("description", description.trim()); put("priority", priority)
                            if (site == null) put("clear_site", true) else put("site_id", site!!.id)
                            val d = dueDate
                            if (d == null) put("clear_due_date", true) else {
                                put("due_date", d.toString())
                                dueTime?.let { put("due_time", it.toString()) } ?: put("clear_due_time", true)
                            }
                            put("tags", kotlinx.serialization.json.JsonArray(tags.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                        })
                        Drafts.clear("ticket:${t.id}:title", "ticket:${t.id}:description")
                        onSaved()
                    } catch (e: Exception) { error = e.friendly() }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
