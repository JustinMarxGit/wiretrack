package io.github.justinmarxgit.wiretrack.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardDoubleArrowUp
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Look
import io.github.justinmarxgit.wiretrack.data.Person
import io.github.justinmarxgit.wiretrack.data.SavedFilter
import io.github.justinmarxgit.wiretrack.data.Site
import io.github.justinmarxgit.wiretrack.data.Ticket
import io.github.justinmarxgit.wiretrack.data.TicketCounts
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * The Tickets tab. A list is a set of filters: the lists everyone has, the queues, and the ones people saved, all with the
 * same names and filters as on the desktop (server/wiretrack/web/tickets.js), so a view saved there opens here.
 */

/** The filters a ticket list can have, as the desktop writes them. */
val TICKET_FILTERS = listOf("q", "status", "assignee", "queue", "priority", "site", "due", "tag")

private val SORTS = listOf("due" to "Due date", "priority" to "Priority", "created" to "Newest", "number" to "Ticket number")
private val DUE = listOf("overdue" to "Overdue", "today" to "Today", "week" to "Next 7 days")
private val PRIORITIES = listOf("urgent" to "Urgent", "high" to "High", "normal" to "Normal", "low" to "Low")
private val PEOPLE = listOf("me" to "Me", "none" to "Nobody", "sent" to "Sent to me", "following" to "I follow")

/** What a list's filters ask the server for: "open" is what's meant when no status or due date is chosen. */
data class TicketQuery(val open: Boolean?, val status: String?, val assignee: String, val sentToMe: Boolean, val following: Boolean)

fun ticketQuery(f: Map<String, String>): TicketQuery {
    val status = f["status"]?.ifBlank { null }
    val who = f["assignee"].orEmpty()
    return TicketQuery(
        open = when (status) { null -> if (f["due"].isNullOrBlank()) true else null; "closed" -> false; else -> null },
        status = status?.takeIf { it != "closed" && it != "any" },
        assignee = who.takeIf { it != "sent" && it != "following" }.orEmpty(),
        sentToMe = who == "sent", following = who == "following")
}

private suspend fun load(app: WireTrackApp, f: Map<String, String>, sort: String, siteId: String?): List<Ticket> {
    val x = ticketQuery(f)
    return app.api.tickets(f["q"].orEmpty(), open = x.open, assignee = x.assignee, siteId = siteId ?: f["site"], sort = sort, due = f["due"],
        following = x.following, tag = f["tag"], sentToMe = x.sentToMe, queue = f["queue"], status = x.status, priority = f["priority"])
}

/** The lists everyone has, in the desktop's order. */
private fun ticketLists(counts: TicketCounts?, views: List<SavedFilter>, onRemove: (String) -> Unit): List<ListChoice> = buildList {
    add(ListChoice("All open", emptyMap(), counts?.open))
    add(ListChoice("My tickets", mapOf("assignee" to "me"), counts?.mine))
    add(ListChoice("Unassigned", mapOf("assignee" to "none"), counts?.unassigned))
    add(ListChoice("Due today", mapOf("due" to "today"), counts?.today))
    add(ListChoice("Overdue", mapOf("due" to "overdue"), counts?.overdue))
    MetaCache.meta?.queues.orEmpty().sortedWith(compareBy({ !it.mine }, { it.name.lowercase() })).forEach { q ->
        add(ListChoice(q.name, mapOf("queue" to q.id), counts?.queues?.get(q.id) ?: counts?.let { 0 }, hexColor(q.color), group = "Queues"))
    }
    views.forEach { v -> add(ListChoice(v.name, v.filters.filter { it.key in TICKET_FILTERS && it.value.isNotBlank() }, group = "Saved views",
        onRemove = { onRemove(v.name) })) }
}

private val FilterSaver = androidx.compose.runtime.saveable.Saver<androidx.compose.runtime.MutableState<Map<String, String>>, ArrayList<String>>(
    save = { s -> ArrayList(s.value.flatMap { listOf(it.key, it.value) }) },
    restore = { l -> mutableStateOf(l.chunked(2).associate { it[0] to it[1] }) })

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TicketsTab(app: WireTrackApp, canCreate: Boolean, canEdit: Boolean, open: (Sub) -> Unit) {
    var filters by rememberSaveable(saver = FilterSaver) { mutableStateOf(emptyMap()) }
    var sort by rememberSaveable { mutableStateOf("updated") }
    // At a job site: its tickets first, until "Show all" (which lasts until the next site)
    val here by app.tracker.here.collectAsState()
    var showAllAt by rememberSaveable { mutableStateOf<String?>(null) }
    val atSite = here?.takeIf { it.id != showAllAt && "site" !in filters }
    var tickets by rememberCached<List<Ticket>>("tickets:$filters|$sort|${atSite?.id}")
    var counts by rememberCached<TicketCounts>("ticket-counts")
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    var showLists by remember { mutableStateOf(false) }
    var showFilters by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    val look by app.looks.look.collectAsState()
    val views by app.looks.views.collectAsState()
    val sent by app.offline.sent.collectAsState()
    val query = filters["q"].orEmpty()

    LaunchedEffect(filters, reload, atSite?.id, sent, sort) {
        if (query.isNotEmpty()) kotlinx.coroutines.delay(250) // wait for typing to pause
        try {
            if (reload > 0) MetaCache.refresh(app) else MetaCache.get(app)
            tickets = load(app, filters, sort, atSite?.id)
            error = null
        } catch (e: Exception) { error = e.friendly() } finally { refreshing = false }
        // An older server doesn't count them; the lists work without
        counts = runCatching { app.api.ticketCounts() }.getOrNull()
    }
    // Another list: what was selected may not be in it, and would be changed without being seen
    LaunchedEffect(filters, atSite?.id) { selected.clear() }
    BackHandler(enabled = selected.isNotEmpty()) { selected.clear() }

    val lists = ticketLists(counts, views) { app.looks.deleteView(it) }
    val plain = filters - "q"
    val name = lists.firstOrNull { it.filters == plain }?.name ?: "Tickets"
    if (showLists) ListsSheet("Ticket lists", lists, plain, onDismiss = { showLists = false }) { filters = it }
    if (showFilters) TicketFilters(app, plain, sort, onDismiss = { showFilters = false }, onSort = { sort = it }) { f ->
        filters = if (query.isEmpty()) f else f + ("q" to query)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            if (selected.isNotEmpty()) AppBar({ Text("${selected.size} selected") }) {
                IconButton(onClick = { selected.clear() }) { Icon(Icons.Outlined.Close, "Select none") }
            } else ListBar(app, query, { q -> filters = if (q.isEmpty()) filters - "q" else filters + ("q" to q) }, "Search $name", open) {
                ListTitle(name) { showLists = true }
            }
        },
        floatingActionButton = {
            if (canCreate && selected.isEmpty()) ExtendedFloatingActionButton(onClick = { open(Sub.NewTicket(null)) },
                icon = { Icon(Icons.Outlined.Add, null) }, text = { Text("New ticket") })
        },
        bottomBar = {
            if (selected.isNotEmpty()) BulkBar(app, tickets.orEmpty().filter { it.id in selected }, onError = { error = it }, open = open) {
                selected.clear(); reload++
            }
        },
    ) { padding ->
        PullToRefreshBox(refreshing, { refreshing = true; reload++ }, Modifier.padding(padding).fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                atSite?.let { h ->
                    item(key = "site") {
                        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(start = 16.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("You're at ${h.name}. These are its tickets.", Modifier.weight(1f).padding(vertical = 12.dp),
                                color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { showAllAt = h.id }) { Text("Show all") }
                        }
                    }
                }
                item(key = "filters") {
                    val n = tickets?.size
                    FilterLine(when { n == null -> ""; n >= 100 -> "$n newest"; n == 1 -> "1 ticket"; else -> "$n tickets" } +
                        (SORTS.firstOrNull { it.first == sort }?.let { ", by ${it.second.lowercase()}" } ?: ""), plain.size) { showFilters = true }
                }
                error?.let { item(key = "error") { Box(Modifier.padding(16.dp)) { ErrorBox(it) } } }
                val list = tickets
                if (list == null && error == null) item(key = "loading") { Box(Modifier.fillParentMaxHeight(0.6f)) { Loading() } }
                if (list != null && list.isEmpty()) item(key = "empty") {
                    if (query.isNotBlank()) Empty("Nothing matches \"$query\"")
                    else Empty(if (plain.isEmpty()) "No open tickets" else "No tickets here",
                        if (canCreate && plain.isEmpty()) "Tap New ticket to start one." else null)
                }
                items(list.orEmpty(), key = { it.id }) { t ->
                    TicketRow(t, look, selected = t.id in selected, onLongClick = if (canEdit) { {
                        if (t.id in selected) selected.remove(t.id) else selected.add(t.id)
                    } } else null) {
                        if (selected.isNotEmpty()) { if (t.id in selected) selected.remove(t.id) else selected.add(t.id) }
                        else open(Sub.Ticket(t.id))
                    }
                }
                // Searching "All open" and it's not there: it may be finished already
                if (query.isNotBlank() && plain.isEmpty() && list != null) item(key = "closed") {
                    TextButton(onClick = { filters = filters + ("status" to "any") }, modifier = Modifier.padding(8.dp)) { Text("Search closed tickets too") }
                }
            }
        }
    }
}

@Composable
private fun TicketFilters(app: WireTrackApp, values: Map<String, String>, sort: String, onDismiss: () -> Unit, onSort: (String) -> Unit,
                          onChange: (Map<String, String>) -> Unit) {
    var people by remember { mutableStateOf<List<Person>>(People.list) }
    var sites by remember { mutableStateOf<List<Site>>(ScreenCache.get("sites") ?: emptyList()) }
    var tags by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) {
        runCatching { People.get(app) }.onSuccess { people = it }
        runCatching { app.api.sites("") }.onSuccess { sites = it }
        runCatching { app.api.ticketTags() }.onSuccess { tags = it }
    }
    val queues = MetaCache.meta?.queues.orEmpty()
    val fields = listOfNotNull(
        FilterField("status", "Status", listOf("closed" to "Closed", "any" to "Open and closed") +
            MetaCache.meta?.statuses.orEmpty().map { it.key to it.label }, none = "Open"),
        FilterField("assignee", "Assigned to", PEOPLE + people.map { it.id to it.name }, none = "Anyone"),
        if (queues.isNotEmpty()) FilterField("queue", "Queue", listOf("mine" to "My queues", "none" to "Not in a queue") + queues.map { it.id to it.name })
            else null,
        FilterField("priority", "Priority", PRIORITIES, multi = true),
        FilterField("site", "Site", sites.map { it.id to it.name }),
        FilterField("due", "Due", DUE),
        FilterField("tag", "Tag", tags.map { it to it }),
        FilterField("sort", "Sort by", SORTS, none = "Recently changed"),
    )
    FilterSheet(fields, if (sort == "updated") values else values + ("sort" to sort), onChange = { v ->
        onSort(v["sort"] ?: "updated"); onChange(v - "sort")
    }, onDismiss = onDismiss, onSave = if (values.isEmpty()) null else { name -> app.looks.saveView(SavedFilter(name, values)) })
}

/** What can be done with several tickets at once. */
@Composable
private fun BulkBar(app: WireTrackApp, chosen: List<Ticket>, onError: (String?) -> Unit, open: (Sub) -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var doing by remember { mutableStateOf<String?>(null) }
    val n = chosen.size
    val count = "$n ticket${if (n == 1) "" else "s"}"
    fun bulk(body: JsonObject) {
        doing = null
        scope.launch {
            try {
                val r = app.api.bulk(JsonObject(body + ("ids" to JsonArray(chosen.map { JsonPrimitive(it.id) }))))
                onDone()
                onError(if (r.changed < n) "${n - r.changed} of them couldn't be changed." else null)
            } catch (e: Exception) { onError(e.friendly()) }
        }
    }
    when (doing) {
        "send" -> SendDialog(app, chosen.map { it.id }, "Send $count to…", onDismiss = { doing = null }) { doing = null; onDone() }
        "status" -> Sheet("Status for $count", { doing = null }) {
            MetaCache.meta?.statuses.orEmpty().forEach { st ->
                PickRow({ StatusPill(st.label, st.closed, statusColor(st.key)) }) { bulk(buildJsonObject { put("status", st.key) }) }
            }
        }
        "priority" -> Sheet("Priority for $count", { doing = null }) {
            PRIORITIES.forEach { (k, l) -> PickRow({ Text(l) }) { bulk(buildJsonObject { put("priority", k) }) } }
        }
        "tag" -> {
            var text by remember { mutableStateOf("") }
            AlertDialog(properties = keepOpen, onDismissRequest = { doing = null }, title = { Text("Add a tag to $count") },
                text = { Field(text, { text = it }, "Tag") },
                confirmButton = { MainButton(enabled = text.isNotBlank(), onClick = {
                    bulk(buildJsonObject { put("add_tags", JsonArray(listOf(JsonPrimitive(text.trim().trimStart('#'))))) })
                }) { Text("Add") } },
                dismissButton = { TextButton(onClick = { doing = null }) { Text("Cancel") } })
        }
        "merge" -> {
            var title by remember { mutableStateOf(chosen.firstOrNull()?.title ?: "") }
            AlertDialog(properties = keepOpen, onDismissRequest = { doing = null }, title = { Text("Merge $count") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("A new ticket is made at their site. These tickets close and are listed in it, unchanged.")
                        Field(title, { title = it }, "Title of the new ticket")
                    }
                },
                confirmButton = { MainButton(onClick = {
                    doing = null
                    scope.launch {
                        try { val t = app.api.merge(chosen.map { it.id }, title.trim()); onDone(); open(Sub.Ticket(t.id)) }
                        catch (e: Exception) { onError(e.friendly()) }
                    }
                }) { Text("Merge") } },
                dismissButton = { TextButton(onClick = { doing = null }) { Text("Cancel") } })
        }
    }
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth()) {
            BarAction("Status", Icons.Outlined.RadioButtonChecked) { doing = "status" }
            BarAction("Send", Icons.AutoMirrored.Outlined.Send) { doing = "send" }
            BarAction("Priority", Icons.Outlined.KeyboardDoubleArrowUp) { doing = "priority" }
            BarAction("Tag", Icons.AutoMirrored.Outlined.Label) { doing = "tag" }
            if (n > 1 && chosen.all { it.site != null && it.site.id == chosen[0].site?.id }) BarAction("Merge", Icons.Outlined.MergeType) { doing = "merge" }
        }
    }
}

/** One ticket in a list: the title first, then where and who, then its status and when it's due. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TicketRow(t: Ticket, look: Look, selected: Boolean = false, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Column(Modifier.fillMaxWidth().background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
        .combinedClickable(onClick = onClick, onLongClickLabel = if (onLongClick != null) "Select" else null, onLongClick = onLongClick?.let { l ->
            { haptic.performHapticFeedback(HapticFeedbackType.LongPress); l() }
        }).semantics { this.selected = selected }) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row {
                Text(t.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                PriorityMark(t.priority, modifier = Modifier.padding(start = 8.dp, top = 2.dp))
            }
            val bits = listOfNotNull(t.number, t.site?.name?.takeIf { look.ticketCardSite && it.isNotBlank() },
                t.absorbedInto?.let { "absorbed into ${it.number}" })
            Text(bits.joinToString("  "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(MetaCache.label(t.status), closed = t.closedAt != null, color = statusColor(t.status))
                val who = t.assignee?.name ?: t.queue?.name ?: "Nobody"
                if (look.ticketCardAssignee) Text(who, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                else Spacer(Modifier.weight(1f))
                if (t.media > 0) Icon(Icons.Outlined.PhotoCamera, "Has photos", Modifier.padding(start = 8.dp).width(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                dueText(t)?.let {
                    Text(if (t.overdue) it.replaceFirst("Due", "Was due") else it, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium,
                        color = if (t.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        HorizontalDivider()
    }
}
