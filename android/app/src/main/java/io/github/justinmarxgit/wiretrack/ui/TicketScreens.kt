package io.github.justinmarxgit.wiretrack.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material.icons.outlined.AddBox
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.KeyboardDoubleArrowUp
import androidx.compose.material.icons.outlined.MoreTime
import androidx.compose.material.icons.outlined.MoveToInbox
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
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
    "high" -> Color(0xFFE8A10F)
    "low" -> MaterialTheme.colorScheme.outline
    else -> MaterialTheme.colorScheme.secondary
}

@Composable
fun StatusPill(text: String, closed: Boolean = false, color: Color? = null) {
    // The status's own colour (admins pick it), as a soft background with readable text
    val base = color ?: if (closed) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Surface(color = base.copy(alpha = if (dark) 0.35f else 0.18f), shape = MaterialTheme.shapes.small) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium,
            color = if (dark) lerp(base, Color.White, 0.6f) else lerp(base, Color.Black, 0.35f))
    }
}

// The Tickets tab -------------------------------------------------------------------------------

private enum class Filter(val label: String) {
    Open("Open"), Mine("Mine"), Queues("My queues"), SentToMe("Sent to me"), Following("Following"), Overdue("Overdue"),
    Today("Due today"),
    Closed("Closed"), All("All")
}

private val SORTS = listOf("updated" to "Recently changed", "due" to "Due date", "priority" to "Priority",
    "created" to "Newest", "number" to "Ticket number")

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TicketsTab(app: WireTrackApp, canCreate: Boolean, open: (Sub) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.Open) }
    var sort by rememberSaveable { mutableStateOf("updated") }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    var queuePick by rememberSaveable { mutableStateOf<String?>(null) }  // one of my queues, or all of them
    var queueMenu by remember { mutableStateOf(false) }
    var tickets by rememberCached<List<Ticket>>("tickets:$filter|$query|$sort|$tag|$queuePick")
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var sortMenu by remember { mutableStateOf(false) }
    var tagMenu by remember { mutableStateOf(false) }
    var tags by remember { mutableStateOf<List<String>>(emptyList()) }
    val selected = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    val look by app.looks.look.collectAsState()
    val unread by app.alerts.unread.collectAsState()
    // At a job site: its tickets first, until "Show all" (which lasts until the next site)
    val here by app.tracker.here.collectAsState()
    var showAllAt by rememberSaveable { mutableStateOf<String?>(null) }
    val atSite = here?.takeIf { it.id != showAllAt }
    val sent by app.offline.sent.collectAsState()

    LaunchedEffect(query, filter, reload, atSite?.id, sent, sort, tag, queuePick) {
        if (query.isNotEmpty()) kotlinx.coroutines.delay(250) // wait for typing to pause
        try {
            if (reload > 0) MetaCache.refresh(app) else MetaCache.get(app)
            val site = atSite?.id
            tickets = when (filter) {
                Filter.Open -> app.api.tickets(query, open = true, siteId = site, sort = sort, tag = tag)
                Filter.Mine -> app.api.tickets(query, open = true, assignee = "me", siteId = site, sort = sort, tag = tag)
                Filter.Queues -> app.api.tickets(query, open = null, queue = queuePick ?: "mine", siteId = site, sort = sort, tag = tag)
                Filter.SentToMe -> app.api.tickets(query, open = true, sentToMe = true, siteId = site, sort = sort, tag = tag)
                Filter.Following -> app.api.tickets(query, open = true, following = true, siteId = site, sort = sort, tag = tag)
                Filter.Overdue -> app.api.tickets(query, open = null, due = "overdue", siteId = site, sort = sort, tag = tag)
                Filter.Today -> app.api.tickets(query, open = null, due = "today", siteId = site, sort = sort, tag = tag)
                Filter.Closed -> app.api.tickets(query, open = false, siteId = site, sort = sort, tag = tag)
                Filter.All -> app.api.tickets(query, open = null, siteId = site, sort = sort, tag = tag)
            }
            error = null
        } catch (e: Exception) {
            error = e.friendly()
        }
        tags = runCatching { app.api.ticketTags() }.getOrDefault(tags)
    }

    var bulkStatus by remember { mutableStateOf(false) }
    var bulkSend by remember { mutableStateOf(false) }
    var bulkPriority by remember { mutableStateOf(false) }
    var bulkTag by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun bulk(body: kotlinx.serialization.json.JsonObject) {
        scope.launch {
            try {
                val r = app.api.bulk(kotlinx.serialization.json.JsonObject(body + ("ids" to
                    kotlinx.serialization.json.JsonArray(selected.map { kotlinx.serialization.json.JsonPrimitive(it) }))))
                error = if (r.changed < selected.size) "${selected.size - r.changed} of them couldn't be changed." else null
                selected.clear(); reload++
            } catch (e: Exception) { error = e.friendly() }
        }
    }
    if (bulkSend) SendDialog(app, selected.toList(), "Send ${selected.size} tickets to…", onDismiss = { bulkSend = false }) {
        bulkSend = false; selected.clear(); reload++
    }
    if (bulkStatus) ChoiceDialog("Status for ${selected.size} tickets", MetaCache.meta?.statuses?.map { it.key to it.label }
        ?: emptyList(), onDismiss = { bulkStatus = false }) { k -> bulkStatus = false; bulk(buildJsonObject { put("status", k) }) }
    if (bulkPriority) ChoiceDialog("Priority for ${selected.size} tickets", listOf("low" to "Low", "normal" to "Normal",
        "high" to "High", "urgent" to "Urgent"), onDismiss = { bulkPriority = false }) { k ->
        bulkPriority = false; bulk(buildJsonObject { put("priority", k) })
    }
    if (bulkTag) {
        var text by remember { mutableStateOf("") }
        AlertDialog(properties = keepOpen, onDismissRequest = { bulkTag = false }, title = { Text("Add a tag to ${selected.size} tickets") },
            text = { Field(text, { text = it }, "Tag") },
            confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = {
                bulkTag = false
                bulk(buildJsonObject { put("add_tags", kotlinx.serialization.json.JsonArray(listOf(
                    kotlinx.serialization.json.JsonPrimitive(text.trim().trimStart('#'))))) })
            }) { Text("Add") } },
            dismissButton = { TextButton(onClick = { bulkTag = false }) { Text("Cancel") } })
    }
    if (merging) {
        var title by remember { mutableStateOf(tickets?.firstOrNull { it.id in selected }?.title ?: "") }
        AlertDialog(properties = keepOpen, onDismissRequest = { merging = false }, title = { Text("Merge ${selected.size} tickets") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("A new ticket is made at their site. These tickets close and are listed in it, unchanged.")
                    Field(title, { title = it }, "Title of the new ticket")
                }
            },
            confirmButton = { TextButton(onClick = {
                merging = false
                scope.launch {
                    try { val t = app.api.merge(selected.toList(), title.trim()); selected.clear(); reload++; open(Sub.Ticket(t.id)) }
                    catch (e: Exception) { error = e.friendly() }
                }
            }) { Text("Merge") } },
            dismissButton = { TextButton(onClick = { merging = false }) { Text("Cancel") } })
    }
    androidx.activity.compose.BackHandler(enabled = selected.isNotEmpty()) { selected.clear() }

    Scaffold(
        floatingActionButton = {
            if (canCreate && selected.isEmpty()) ExtendedFloatingActionButton(
                onClick = { open(Sub.NewTicket(null)) },
                icon = { Icon(Icons.Outlined.Add, null) },
                text = { Text("New ticket") },
            )
        },
        bottomBar = {
            if (selected.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.fillMaxWidth().padding(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${selected.size} selected", Modifier.weight(1f).padding(start = 8.dp),
                            style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = { selected.clear() }) { Text("Done") }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        androidx.compose.material3.AssistChip({ bulkStatus = true }, { Text("Status") })
                        androidx.compose.material3.AssistChip({ bulkSend = true }, { Text("Send to…") })
                        androidx.compose.material3.AssistChip({ bulkPriority = true }, { Text("Priority") })
                        androidx.compose.material3.AssistChip({ bulkTag = true }, { Text("Tag") })
                        val chosen = tickets.orEmpty().filter { it.id in selected }
                        val oneSite = chosen.size > 1 && chosen.all { it.site != null && it.site.id == chosen[0].site?.id }
                        if (oneSite) androidx.compose.material3.AssistChip({ merging = true }, { Text("Merge into new ticket") })
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    placeholder = { Text("Search number, title, site") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { open(Sub.Inbox) }) {
                    androidx.compose.material3.BadgedBox(badge = {
                        if (unread > 0) androidx.compose.material3.Badge { Text(if (unread > 99) "99+" else "$unread") }
                    }) { Icon(Icons.Outlined.NotificationsNone, "Inbox") }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val myQueues = MetaCache.meta?.queues.orEmpty().filter { it.mine }
                Filter.entries.filter { it != Filter.Queues || myQueues.isNotEmpty() }.forEach { f ->
                    FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.label) })
                }
            }
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    TextButton(onClick = { sortMenu = true }) { Text("Sort: " + (SORTS.firstOrNull { it.first == sort }?.second ?: sort)) }
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        SORTS.forEach { (k, l) -> DropdownMenuItem(text = { Text(l) }, onClick = { sort = k; sortMenu = false }) }
                    }
                }
                val myQueues = MetaCache.meta?.queues.orEmpty().filter { it.mine }
                if (filter == Filter.Queues && myQueues.size > 1) Box {
                    TextButton(onClick = { queueMenu = true }) {
                        Text(myQueues.firstOrNull { it.id == queuePick }?.name ?: "All my queues")
                    }
                    DropdownMenu(queueMenu, { queueMenu = false }) {
                        DropdownMenuItem(text = { Text("All my queues") }, onClick = { queuePick = null; queueMenu = false })
                        myQueues.forEach { q -> DropdownMenuItem(text = { Text(q.name) }, leadingIcon = { QueueDot(q.color) },
                            onClick = { queuePick = q.id; queueMenu = false }) }
                    }
                }
                if (tags.isNotEmpty() || tag != null) Box {
                    TextButton(onClick = { tagMenu = true }) { Text(tag?.let { "#$it" } ?: "All tags") }
                    DropdownMenu(tagMenu, { tagMenu = false }) {
                        DropdownMenuItem(text = { Text("All tags") }, onClick = { tag = null; tagMenu = false })
                        tags.forEach { x -> DropdownMenuItem(text = { Text("#$x") }, onClick = { tag = x; tagMenu = false }) }
                    }
                }
                Spacer(Modifier.weight(1f))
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
                    Text(if (query.isBlank()) "No tickets here" else "Nothing matches \"$query\"",
                        style = MaterialTheme.typography.titleMedium)
                    if (canCreate && query.isBlank() && filter == Filter.Open) Muted("Tap New ticket to start one.")
                }
                list != null -> LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (selected.isEmpty()) item { Muted("Long-press a ticket to select several.") }
                    items(list, key = { it.id }) { t ->
                        TicketCard(t, look, selected = t.id in selected, onLongClick = {
                            if (t.id in selected) selected.remove(t.id) else selected.add(t.id)
                        }) {
                            if (selected.isNotEmpty()) { if (t.id in selected) selected.remove(t.id) else selected.add(t.id) }
                            else open(Sub.Ticket(t.id))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceDialog(title: String, options: List<Pair<String, String>>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text(title) },
        text = { Column { options.forEach { (k, l) -> ListItem(headlineContent = { Text(l) }, modifier = Modifier.clickable { onPick(k) }) } } },
        confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TicketCard(t: Ticket, look: io.github.justinmarxgit.wiretrack.data.Look, selected: Boolean = false,
                       onLongClick: () -> Unit = {}, onClick: () -> Unit) {
    Surface(color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Row(Modifier.padding(14.dp)) {
            Box(Modifier.width(4.dp).height(56.dp).padding(end = 0.dp)) {
                Surface(color = priorityColor(t.priority), shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxSize()) {}
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t.number, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    StatusPill(MetaCache.label(t.status), closed = t.closedAt != null, color = statusColor(t.status))
                    Spacer(Modifier.weight(1f))
                    // Priority is shown here, in the list, rather than inside the ticket
                    if (t.priority == "high" || t.priority == "urgent")
                        Icon(Icons.Outlined.KeyboardDoubleArrowUp, null, Modifier.size(16.dp), tint = priorityColor(t.priority))
                    Text(t.priority.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium,
                        color = priorityColor(t.priority), fontWeight = if (t.priority == "urgent") FontWeight.Bold else null)
                }
                Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val bits = listOfNotNull(t.site?.name?.takeIf { look.ticketCardSite },
                    t.assignee?.name?.takeIf { look.ticketCardAssignee }, if (t.media > 0) "${t.media} photo/video" else null,
                    if (t.notes > 0) "${t.notes} note${if (t.notes == 1) "" else "s"}" else null,
                    t.absorbedInto?.let { "absorbed into ${it.number}" }, t.queue?.let { "in ${it.name}" })
                if (bits.isNotEmpty()) Muted(bits.joinToString(" · "))
                TicketBadges(t)
            }
        }
    }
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

    Page("New ticket", onBack = onBack) {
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
        Text("Due (optional)", style = MaterialTheme.typography.titleSmall)
        DueRow(dueDate, dueTime) { d, tm -> dueDate = d; dueTime = tm }
        Text("Tags (optional)", style = MaterialTheme.typography.titleSmall)
        TagsField(app, tags) { tags = it }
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
    var pendingCamera by remember { mutableStateOf<Uri?>(null) }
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
    var tab by rememberSaveable(id) { mutableStateOf(0) }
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
    if (addingNote) NoteDialog(app, id, onDismiss = { addingNote = false }, onAdded = { addingNote = false; reload++ },
        onError = { error = it })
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

    Page(t?.number ?: "Ticket", onBack = onBack, actions = {
        if (t != null) {
            // The status lives up here: tap it to change
            Box {
                Surface(onClick = { if (canEdit) statusMenu = true }, enabled = canEdit, color = Color.Transparent,
                    shape = MaterialTheme.shapes.small) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StatusPill(MetaCache.label(t.status), closed = t.closedAt != null, color = statusColor(t.status))
                        if (canEdit) Icon(Icons.Outlined.ArrowDropDown, "Change status")
                    }
                }
                DropdownMenu(expanded = statusMenu, onDismissRequest = { statusMenu = false }) {
                    (MetaCache.meta?.statuses ?: emptyList<StatusDef>()).forEach { st ->
                        // The team's workflow may not allow every status from here, or for everyone
                        val blocked = statusBlocked(t, st, myRoleId)
                        DropdownMenuItem(text = {
                                Column {
                                    StatusPill(st.label, closed = st.closed, color = statusColor(st.key))
                                    blocked?.let { Text(it, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                }
                            },
                            enabled = blocked == null,
                            trailingIcon = if (t.status == st.key) { { Icon(Icons.Outlined.Check, "Current") } } else null,
                            onClick = {
                                statusMenu = false
                                if (st.key != t.status) {
                                    if (statusNeeds(st).isNotEmpty()) moving = st
                                    else change(buildJsonObject { put("status", st.key) })
                                }
                            })
                    }
                }
            }
            IconButton(onClick = {
                scope.launch { try { app.api.follow(id, !t.following); reload++ } catch (e: Exception) { error = e.friendly() } }
            }) {
                Icon(if (t.following) Icons.Filled.Notifications else Icons.Outlined.NotificationsNone,
                    if (t.following) "Stop following" else "Follow")
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (canEdit) {
                        DropdownMenuItem(text = { Text("Send to…") }, onClick = { menu = false; sending = true })
                        DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; editing = true })
                        if (t.absorbedInto == null) DropdownMenuItem(text = { Text("Absorb tickets…") },
                            onClick = { menu = false; absorbing = true })
                        if (t.absorbedInto == null) DropdownMenuItem(text = { Text("Merge into another ticket…") },
                            onClick = { menu = false; mergingInto = true })
                        DropdownMenuItem(text = { Text("Link a ticket…") }, onClick = { menu = false; linking = true })
                        if (t.queue == null && !MetaCache.meta?.queues.isNullOrEmpty())
                            DropdownMenuItem(text = { Text("Put in a queue…") }, onClick = { menu = false; queueing = true })
                    }
                    DropdownMenuItem(text = { Text("Summary") }, onClick = { menu = false; summary = true })
                    DropdownMenuItem(text = { Text("Add to my plan") }, onClick = { menu = false; planning = true })
                    DropdownMenuItem(text = { Text("Job report (PDF)") }, onClick = { menu = false; open(Sub.JobCard(t.id, t.number)) })
                    DropdownMenuItem(text = { Text("Ticket info") }, onClick = { menu = false; info = true })
                    if (canDelete) DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; deleting = true })
                }
            }
        }
    }) {
        ErrorBox(error)
        if (t == null) return@Page Loading()
        val time = rememberTicketTime(app, t)
        val parts = rememberTicketParts(app, t)
        TicketTimeDialogs(time)
        TicketPartsDialogs(app, t, parts, canEdit, open)

        // What the job is: title, description and where, apart from everything that happened
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t.title, style = MaterialTheme.typography.headlineSmall)
                if (t.description.isNotBlank()) Text(t.description)
                TicketBadges(t)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    t.queue?.let { q ->
                        InfoChip(Icons.Outlined.MoveToInbox, "In ${q.name}", tint = hexColor(q.color),
                            onClick = if (canEdit) { { queueing = true } } else null)
                    }
                    t.site?.let { s -> InfoChip(Icons.Outlined.LocationOn, s.name) { open(Sub.Site(s.id)) } }
                    InfoChip(Icons.Outlined.PersonOutline, t.assignee?.name ?: "Not assigned",
                        onClick = if (canEdit) { { sending = true } } else null)
                    if (time.allowed && time.entries.orEmpty().isNotEmpty())
                        InfoChip(Icons.Outlined.Timer, duration(time.minutes)) { time.showing = true }
                    if (parts.list.orEmpty().isNotEmpty())
                        InfoChip(Icons.Outlined.Inventory2, "${parts.list!!.size} part${if (parts.list!!.size == 1) "" else "s"}") {
                            parts.showing = true
                        }
                }
            }
        }
        TicketTimeSuggestions(time)
        ErrorBox(time.error)
        TicketRelations(app, t, canEdit, open) { reload++ }

        if (canEdit) {
            // The things done most on site, as icons; hold one to see what it does
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                if (time.allowed) {
                    ActionIcon(if (time.runningHere) "Stop timer" else "Start timer",
                        if (time.runningHere) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                        tint = if (time.runningHere) MaterialTheme.colorScheme.error else null) { time.toggleTimer() }
                    ActionIcon("Add time", Icons.Outlined.MoreTime) { time.adding = true }
                }
                if (parts.list != null) ActionIcon("Add part", Icons.Outlined.AddBox) { parts.picking = true }
                ActionIcon("Add note", Icons.Outlined.EditNote) { addingNote = true }
                Box {
                    ActionIcon("Attach photo or video", Icons.Outlined.AttachFile) { attach = true }
                    DropdownMenu(expanded = attach, onDismissRequest = { attach = false }) {
                        DropdownMenuItem(text = { Text("Take a photo") }, leadingIcon = { Icon(Icons.Outlined.PhotoCamera, null) },
                            onClick = { attach = false; cameraUri(context, "jpg").also { pendingCamera = it; takePhoto.launch(it) } })
                        DropdownMenuItem(text = { Text("Record a video") }, leadingIcon = { Icon(Icons.Outlined.Videocam, null) },
                            onClick = { attach = false; cameraUri(context, "mp4").also { pendingCamera = it; takeVideo.launch(it) } })
                        DropdownMenuItem(text = { Text("From the gallery") }, leadingIcon = { Icon(Icons.Outlined.Image, null) },
                            onClick = {
                                attach = false
                                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                            })
                    }
                }
            }
        }
        HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outlineVariant)

        val mine = uploads.filter { it.ticketId == id }
        SecondaryTabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Notes") })
            Tab(tab == 1, { tab = 1 }, text = {
                Text("Photos & videos" + if (t.mediaList.isNotEmpty()) " (${t.mediaList.size})" else "")
            })
        }
        if (mine.isNotEmpty()) {
            mine.forEach { u ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(if (u.video) "Uploading a video" else "Uploading a photo", style = MaterialTheme.typography.labelLarge)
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
        if (tab == 0) {
            ActivityList(app, t, myId, canEditAll = canDelete, open = open) { reload++ }
        } else if (t.mediaList.isEmpty()) {
            Muted(if (canEdit) "No photos or videos yet. Add them with the paperclip." else "No photos or videos yet.")
        } else {
            MediaGrid(app, t.mediaList) { m ->
                open(Sub.Media(m.id, m.kind, t.number, MediaRevs.of(m.id, m.rev), ticketId = t.id, group = t.mediaList))
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** A small rounded label with an icon on the ticket's header; tappable when there's more behind it. */
@Composable
private fun InfoChip(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, tint: Color? = null,
                     onClick: (() -> Unit)? = null) {
    Surface(onClick = onClick ?: {}, enabled = onClick != null, color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.small) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(16.dp), tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

/** An icon button that says what it does when held. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionIcon(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color? = null,
                       onClick: () -> Unit) {
    TooltipBox(TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above), tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState()) {
        FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(52.dp)) {
            Icon(icon, label, tint = tint ?: LocalContentColor.current)
        }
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
    var showing by mutableStateOf(false)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TicketPartsDialogs(app: WireTrackApp, t: Ticket, state: TicketPartsState, canEdit: Boolean, open: (Sub) -> Unit) {
    var chosen by remember { mutableStateOf<io.github.justinmarxgit.wiretrack.data.Item?>(null) }
    if (state.picking) PartPicker(app, onDismiss = { state.picking = false }) { state.picking = false; chosen = it }
    chosen?.let { item ->
        ItemActionDialog(app, item, "allocate", presetTicket = t, onDismiss = { chosen = null }) { chosen = null; state.reload++ }
    }
    if (state.showing) ModalBottomSheet(onDismissRequest = { state.showing = false }) {
        Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 24.dp)) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Parts (${state.list.orEmpty().size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (canEdit) IconButton(onClick = { state.showing = false; state.picking = true }) {
                    Icon(Icons.Outlined.AddBox, "Add part")
                }
            }
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                state.list.orEmpty().forEach { p ->
                    ListItem(
                        headlineContent = { Text(p.name) },
                        supportingContent = { Text(listOfNotNull(p.amount, if (p.status == "installed") "installed" else "not installed yet",
                            p.installLocation.ifBlank { null }, p.serial?.let { "SN $it" }).joinToString(" · ")) },
                        modifier = Modifier.clickable { state.showing = false; open(Sub.Item(p.id)) },
                    )
                }
            }
        }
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
            TextButton(enabled = title.isNotBlank(), onClick = {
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
