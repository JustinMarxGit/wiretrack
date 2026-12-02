package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Drafts
import io.github.justinmarxgit.wiretrack.data.hadDraft
import io.github.justinmarxgit.wiretrack.data.rememberDraft
import io.github.justinmarxgit.wiretrack.data.InboxItem
import io.github.justinmarxgit.wiretrack.data.Note
import io.github.justinmarxgit.wiretrack.data.Person
import io.github.justinmarxgit.wiretrack.data.RecurringRule
import io.github.justinmarxgit.wiretrack.data.Site
import io.github.justinmarxgit.wiretrack.data.StatusDef
import io.github.justinmarxgit.wiretrack.data.Ticket
import io.github.justinmarxgit.wiretrack.data.TicketEvent
import io.github.justinmarxgit.wiretrack.data.TicketTemplate
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The people tickets can be sent to, loaded once and kept. */
object People {
    var list: List<Person> = emptyList()
    suspend fun get(app: WireTrackApp): List<Person> = list.ifEmpty { app.api.people().also { list = it } }
}

fun statusColor(key: String): Color =
    MetaCache.meta?.statuses?.firstOrNull { it.key == key }?.color?.let { parseColor(it) } ?: Color(0xFF6B6A64)

private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

private val DUE_DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())

fun dueText(t: Ticket): String? {
    val d = t.dueDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
    val day = when (d) {
        LocalDate.now() -> "today"
        LocalDate.now().plusDays(1) -> "tomorrow"
        else -> d.format(DUE_DAY)
    }
    return "Due $day" + (t.dueTime?.let { " $it" } ?: "")
}

private fun toJson(list: List<String>) = JsonArray(list.map { JsonPrimitive(it) })

// Sending -------------------------------------------------------------------------------------------

/** Hands one ticket (or several) to someone, with a message. It's theirs straight away and they're told. */
@Composable
fun SendDialog(app: WireTrackApp, ticketIds: List<String>, title: String, onDismiss: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    var to by remember { mutableStateOf<Person?>(null) }
    val dk = "send:" + ticketIds.sorted().joinToString(",").hashCode()
    var message by rememberDraft(dk)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { people = runCatching { People.get(app) }.getOrElse { error = it.friendly(); emptyList() } }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Muted("It's theirs straight away; they get a notification with your message.")
                people.forEach { p ->
                    ListItem(headlineContent = { Text(p.name, fontWeight = if (to == p) FontWeight.Bold else null) },
                        supportingContent = { Text("@${p.username}") },
                        leadingContent = { androidx.compose.material3.RadioButton(selected = to == p, onClick = { to = p }) },
                        modifier = Modifier.clickable { to = p })
                }
                LongTextField(message, { message = it }, label = "Message (optional)", minLines = 2)
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = to != null && !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        if (ticketIds.size == 1) app.api.sendTicket(ticketIds[0], to!!.id, message.trim())
                        else app.api.bulk(buildJsonObject {
                            put("ids", toJson(ticketIds)); put("assignee_id", to!!.id); put("message", message.trim())
                        })
                        Drafts.clear(dk)
                        onDone()
                    } catch (e: Exception) { error = e.friendly(); busy = false }
                }
            }) { Text("Send") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// Absorbing, linking --------------------------------------------------------------------------------

/** Pick other tickets at the same site to pull into this one. They close, and stay as they were. */
@Composable
fun AbsorbDialog(app: WireTrackApp, t: Ticket, onDismiss: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<Ticket>?>(null) }
    val chosen = remember { mutableStateListOf<String>() }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val site = t.site
    LaunchedEffect(t.id) {
        if (site != null) list = runCatching { app.api.tickets(open = true, siteId = site.id) }.getOrElse {
            error = it.friendly(); emptyList() }.filter { it.id != t.id && it.absorbedInto == null }
    }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text("Absorb tickets into ${t.number}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (site == null) {
                    NoteBox("Only tickets at a site can absorb others. Give this ticket a site first (Edit).")
                } else {
                    Muted("Open tickets at ${site.name}. Each one closes and stays exactly as it is; this ticket lists it.")
                    val l = list
                    if (l == null && error == null) Loading()
                    if (l != null && l.isEmpty()) Muted("No other open tickets at this site.")
                    l?.forEach { o ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable {
                            if (o.id in chosen) chosen.remove(o.id) else chosen.add(o.id)
                        }) {
                            Checkbox(o.id in chosen, { on -> if (on) chosen.add(o.id) else chosen.remove(o.id) })
                            Column {
                                Text(o.number, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                Text(o.title)
                            }
                        }
                    }
                }
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = chosen.isNotEmpty() && !busy, onClick = {
                busy = true
                scope.launch {
                    try { app.api.absorb(t.id, chosen.toList()); onDone() } catch (e: Exception) { error = e.friendly(); busy = false }
                }
            }) { Text(if (chosen.size > 1) "Absorb ${chosen.size}" else "Absorb") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** The other way round: this ticket goes into another one at the same site (which absorbs it). */
@Composable
fun MergeIntoDialog(app: WireTrackApp, t: Ticket, onDismiss: () -> Unit, onDone: (Ticket) -> Unit) {
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<Ticket>?>(null) }
    var chosen by remember { mutableStateOf<Ticket?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val site = t.site
    LaunchedEffect(t.id) {
        if (site != null) list = runCatching { app.api.tickets(open = true, siteId = site.id) }.getOrElse {
            error = it.friendly(); emptyList() }.filter { it.id != t.id && it.absorbedInto == null }
    }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text("Merge ${t.number} into…") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (site == null) {
                    NoteBox("Only tickets at a site can be merged. Give this ticket a site first (Edit).")
                } else if (t.absorbed.isNotEmpty()) {
                    NoteBox("This ticket has absorbed others. Separate those first, or absorb this ticket's way instead.")
                } else {
                    Muted("Open tickets at ${site.name}. The one you pick absorbs ${t.number}: this ticket closes, " +
                        "stays exactly as it is, and both link to each other.")
                    val l = list
                    if (l == null && error == null) Loading()
                    if (l != null && l.isEmpty()) Muted("No other open tickets at this site.")
                    l?.forEach { o ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { chosen = o }) {
                            androidx.compose.material3.RadioButton(chosen?.id == o.id, { chosen = o })
                            Column {
                                Text(o.number, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                Text(o.title)
                            }
                        }
                    }
                }
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = chosen != null && !busy, onClick = {
                busy = true
                scope.launch {
                    try { val main = app.api.absorb(chosen!!.id, listOf(t.id)); onDone(main) }
                    catch (e: Exception) { error = e.friendly(); busy = false }
                }
            }) { Text("Merge") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
fun LinkDialog(app: WireTrackApp, t: Ticket, onDismiss: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var q by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<Ticket>>(emptyList()) }
    var kind by remember { mutableStateOf("related") }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(q) {
        if (q.isNotEmpty()) kotlinx.coroutines.delay(250)
        list = runCatching { app.api.tickets(q, open = null) }.getOrDefault(emptyList()).filter { it.id != t.id }.take(30)
    }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text("Link ${t.number} to…") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(kind == "related", { kind = "related" }, { Text("Related") })
                    FilterChip(kind == "follow_up", { kind = "follow_up" }, { Text("This is a follow-up of") })
                }
                OutlinedTextField(q, { q = it }, label = { Text("Search tickets") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                list.forEach { o ->
                    ListItem(headlineContent = { Text("${o.number} ${o.title}") },
                        supportingContent = o.site?.let { { Text(it.name) } },
                        modifier = Modifier.clickable {
                            scope.launch {
                                try { app.api.linkTicket(t.id, o.id, kind); onDone() } catch (e: Exception) { error = e.friendly() }
                            }
                        })
                }
                ErrorBox(error)
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** "Absorbed into …" on an absorbed ticket, the absorbed list on the main one, and linked tickets. */
@Composable
fun TicketRelations(app: WireTrackApp, t: Ticket, canEdit: Boolean, open: (Sub) -> Unit, changed: () -> Unit) {
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    t.absorbedInto?.let { main ->
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium,
            onClick = { open(Sub.Ticket(main.id)) }) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text("Absorbed into ${main.number}", style = MaterialTheme.typography.titleSmall)
                Text(main.title)
                Muted("Tap to open it. This ticket stays as it was.")
            }
        }
        if (canEdit) TextButton(onClick = {
            scope.launch { try { app.api.separate(t.id); changed() } catch (e: Exception) { error = e.friendly() } }
        }) { Text("Separate again") }
    }
    if (t.absorbed.isNotEmpty()) {
        Text("Absorbed tickets (${t.absorbed.size})", style = MaterialTheme.typography.titleSmall)
        t.absorbed.forEach { a ->
            ListItem(headlineContent = { Text("${a.number} was absorbed") }, supportingContent = { Text(a.title) },
                modifier = Modifier.clickable { open(Sub.Ticket(a.id)) })
        }
    }
    if (t.links.isNotEmpty()) {
        Text("Linked tickets", style = MaterialTheme.typography.titleSmall)
        t.links.forEach { l ->
            val how = when (l.kind) {
                "follow_up_of" -> "This is a follow-up of"
                "followed_up_by" -> "Followed up by"
                else -> "Related"
            }
            ListItem(headlineContent = { Text("${l.ticket.number} ${l.ticket.title}") },
                supportingContent = { Text(how + " · " + MetaCache.label(l.ticket.status)) },
                trailingContent = if (canEdit) { {
                    TextButton(onClick = {
                        scope.launch { try { app.api.unlink(l.id); changed() } catch (e: Exception) { error = e.friendly() } }
                    }) { Text("Unlink") }
                } } else null,
                modifier = Modifier.clickable { open(Sub.Ticket(l.ticket.id)) })
        }
    }
    ErrorBox(error)
}

// Activity ------------------------------------------------------------------------------------------

private fun eventText(e: TicketEvent): String {
    val d = e.details
    return when (e.action) {
        "created" -> "opened the ticket"
        "status" -> "set the status to ${d.str("label") ?: d.str("to")}"
        "priority" -> "set the priority to ${d.str("to")}"
        "assigned" -> d.str("to")?.let { "assigned it to $it" } ?: "took it off everyone"
        "sent" -> "sent it to ${d.str("to")}"
        "site" -> d.str("to")?.let { "moved it to $it" } ?: "removed the site"
        "due" -> d.str("date")?.let { "set it due ${runCatching { LocalDate.parse(it).format(DUE_DAY) }.getOrDefault(it)}" +
            (d.str("time")?.let { " $it" } ?: "") } ?: "removed the due date"
        "tags" -> "set the tags: " + ((d["tags"] as? JsonArray)?.joinToString(", ") { it.jsonPrimitive.content }?.ifBlank { "none" } ?: "none")
        "edited" -> "changed the title or description"
        "absorbed" -> "absorbed ${d.str("number")} ${d.str("title") ?: ""}".trim()
        "absorbed_into" -> "absorbed this into ${d.str("number")}"
        "separated" -> "separated it from ${d.str("number")} again"
        "separated_out" -> "separated ${d.str("number")} out again"
        "linked" -> when (d.str("kind")) {
            "follow_up" -> "marked it as a follow-up of ${d.str("number")}"
            "followed_up_by" -> "marked ${d.str("number")} as a follow-up of this"
            else -> "linked it to ${d.str("number")}"
        }
        "unlinked" -> "unlinked ${d.str("number")}"
        "part" -> "${if (d.str("how") == "installed") "installed" else "added"} ${d.str("amount")} ${d.str("name")}" +
            (d.str("spot")?.let { " at $it" } ?: "")
        "time" -> if (d.str("running") == "true") "${d.str("who")} started the timer"
            else "logged ${d.str("minutes")?.toIntOrNull()?.let { duration(it) } ?: "time"} for ${d.str("who")}"
        "recurring" -> "made by the recurring ticket \"${d.str("name")}\""
        "queue" -> d.str("to")?.let { "put it in the $it queue" } ?: "took it out of its queue"
        "rule" -> "noticed it had waited ${d.str("hours")?.toDoubleOrNull()?.let { h ->
            if (h >= 24 && h % 24 == 0.0) "${(h / 24).toInt()} days" else "${h.toInt()} hours" } ?: "too long"}" +
            (d.str("name")?.let { " (rule: $it)" } ?: "")
        else -> e.action.replace('_', ' ')
    }
}

/**
 * Notes and everything that happened, newest first. Each line is "who · when" over what happened;
 * things one person did together share a line. Your own notes (any, for admins) have a pencil to change them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActivityList(app: WireTrackApp, t: Ticket, myId: String?, canEditAll: Boolean, open: (Sub) -> Unit, changed: () -> Unit) {
    var editing by remember { mutableStateOf<Note?>(null) }
    editing?.let { n -> EditNoteDialog(app, n, onDismiss = { editing = null }) { editing = null; changed() } }
    data class Line(val at: java.time.Instant, val iso: String, val actor: String, val note: Note? = null,
                    val event: TicketEvent? = null)
    fun instant(iso: String) = runCatching { java.time.OffsetDateTime.parse(iso).toInstant() }.getOrNull() ?: java.time.Instant.MAX
    val lines = (t.notesList.map { Line(instant(it.createdAt), it.createdAt, it.author, note = it) } +
        t.history.map { Line(instant(it.createdAt), it.createdAt, it.actor, event = it) }).sortedByDescending { it.at }
    // Events by the same person within two minutes of each other go under one header
    val groups = mutableListOf<MutableList<Line>>()
    lines.forEach { l ->
        val last = groups.lastOrNull()?.last()
        if (l.event != null && last?.event != null && last.actor == l.actor &&
            java.time.Duration.between(last.at, l.at).abs() <= java.time.Duration.ofMinutes(2)) groups.last().add(l)
        else groups.add(mutableListOf(l))
    }
    if (lines.isEmpty()) Muted("No notes yet.")
    groups.forEach { g ->
        val first = g.first()
        val n = first.note
        if (n != null) {
            val mine = canEditAll || (myId != null && n.authorId == myId)
            val waiting = n.author.startsWith("You (")
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
                    ActivityHeader(n.author, shortTime(n.createdAt) + if (n.editedAt != null) " · edited" else "") {
                        if (mine && !waiting) IconButton(onClick = { editing = n }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Outlined.Edit, "Change note", Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Column(Modifier.padding(end = 8.dp)) {
                        n.part?.let { p ->
                            // Written with a part: which one, tap to open it
                            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small,
                                onClick = { open(Sub.Item(p.id)) }, modifier = Modifier.padding(bottom = 4.dp)) {
                                Text((if (p.installed) "Installed " else "Added ") + listOfNotNull("${p.amount} ${p.name}".trim(),
                                    p.serial?.let { "SN $it" }, p.spot?.let { "at $it" }).joinToString(" · "),
                                    Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer)
                            }
                        }
                        Text(n.body)
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                ActivityHeader(first.actor, shortTime(first.iso)) {}
                g.forEach { l -> EventLine(l.event!!, open) }
            }
        }
    }
}

/** "Sam Baker" on the left, a small time on the right, and room for a button after it. */
@Composable
private fun ActivityHeader(who: String, time: String, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(who, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        trailing()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EventLine(e: TicketEvent, open: (Sub) -> Unit) {
    val target = e.details.str("ticket_id")
    Column(Modifier.fillMaxWidth().then(if (target != null) Modifier.clickable { open(Sub.Ticket(target)) } else Modifier)
        .padding(vertical = 2.dp)) {
        if (e.action == "status") {
            // The same coloured pills as the status at the top
            val to = e.details.str("to")
            val was = e.details.str("was")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                if (was != null) {
                    Text("Changed status from", style = MaterialTheme.typography.bodyMedium)
                    StatusPill(MetaCache.label(was), color = statusColor(was))
                    Text("to", style = MaterialTheme.typography.bodyMedium)
                } else Text("Changed status to", style = MaterialTheme.typography.bodyMedium)
                if (to != null) StatusPill(MetaCache.label(to), color = statusColor(to))
                else Text(e.details.str("label") ?: "", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            // Done by a workflow rule: which one
            Text(eventText(e).replaceFirstChar { it.uppercase() } + (e.details.str("rule")?.let { " (rule: $it)" } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
                color = if (target != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
        e.details.str("message")?.let {
            Text("\"$it\"", style = MaterialTheme.typography.bodyMedium, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun EditNoteDialog(app: WireTrackApp, n: Note, onDismiss: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val restored = hadDraft("note-edit:${n.id}")
    var text by rememberDraft("note-edit:${n.id}", n.body)
    var confirmDelete by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text("Change note") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DraftHint(restored) { text = n.body; Drafts.clear("note-edit:${n.id}") }
                LongTextField(text, { text = it }, minLines = 4, maxHeight = 300.dp)
                if (confirmDelete) Text("Delete this note for everyone? This can't be undone.", color = MaterialTheme.colorScheme.error)
                ErrorBox(error)
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = {
                    if (!confirmDelete) { confirmDelete = true; return@TextButton }
                    scope.launch { try { app.api.deleteNote(n.id); onDone() } catch (e: Exception) { error = e.friendly() } }
                }) { Text(if (confirmDelete) "Yes, delete" else "Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(enabled = text.isNotBlank() && text.trim() != n.body, onClick = {
                    scope.launch {
                        try { app.api.editNote(n.id, text.trim()); Drafts.clear("note-edit:${n.id}"); onDone() }
                        catch (e: Exception) { error = e.friendly() }
                    }
                }) { Text("Save") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** The note box, with @name suggestions while typing. */
@Composable
fun NoteDialog(app: WireTrackApp, ticketId: String, onDismiss: () -> Unit, onAdded: () -> Unit, onError: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val restored = hadDraft("note:$ticketId")
    var text by rememberDraft("note:$ticketId")
    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    LaunchedEffect(Unit) { people = runCatching { People.get(app) }.getOrDefault(emptyList()) }
    val typing = Regex("@([A-Za-z0-9_.-]*)$").find(text)?.groupValues?.get(1)
    val matches = typing?.let { w -> people.filter { it.username.startsWith(w, true) || it.name.startsWith(w, true) }.take(5) }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text("Internal note") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DraftHint(restored) { text = ""; Drafts.clear("note:$ticketId") }
                LongTextField(text, { text = it }, minLines = 4, maxHeight = 300.dp,
                    placeholder = "What was found, done or needed. @name tells someone.")
                if (!matches.isNullOrEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    matches.forEach { p ->
                        FilterChip(false, { text = text.dropLast(typing.length) + p.username + " " }, { Text("@${p.username}") })
                    }
                }
                Muted("Only people using WireTrack see internal notes. Anyone you @mention is told and follows the ticket.")
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = {
                scope.launch {
                    try { app.api.addNote(ticketId, text.trim()); Drafts.clear("note:$ticketId"); onAdded() }
                    catch (e: Exception) { onError(e.friendly()) }
                }
            }) { Text("Add note") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// Due date and tags ---------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DueRow(date: LocalDate?, time: LocalTime?, onChange: (LocalDate?, LocalTime?) -> Unit) {
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { pickDate = true }) { Text(date?.format(DUE_DAY) ?: "Due date") }
        if (date != null) OutlinedButton(onClick = { pickTime = true }) { Text(time?.toString() ?: "Time") }
        if (date != null) IconButton(onClick = { onChange(null, null) }) {
            Icon(androidx.compose.material.icons.Icons.Outlined.Close, "Clear the day")
        }
    }
    if (pickDate) {
        val state = rememberDatePickerState(initialSelectedDateMillis =
            (date ?: LocalDate.now()).atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        onChange(java.time.Instant.ofEpochMilli(it).atZone(ZoneId.of("UTC")).toLocalDate(), time)
                    }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Cancel") } }) { DatePicker(state) }
    }
    if (pickTime) {
        val state = rememberTimePickerState(time?.hour ?: 9, time?.minute ?: 0, is24Hour = true)
        AlertDialog(properties = keepOpen, onDismissRequest = { pickTime = false }, text = { TimePicker(state) },
            confirmButton = { TextButton(onClick = { onChange(date, LocalTime.of(state.hour, state.minute)); pickTime = false }) { Text("OK") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { onChange(date, null); pickTime = false }) { Text("No time") }
                    TextButton(onClick = { pickTime = false }) { Text("Cancel") }
                }
            })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagsField(app: WireTrackApp, tags: List<String>, onChange: (List<String>) -> Unit) {
    var text by remember { mutableStateOf("") }
    var known by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) { known = runCatching { app.api.ticketTags() }.getOrDefault(emptyList()) }
    fun add(tag: String) {
        val v = tag.trim().trimStart('#')
        if (v.isNotEmpty() && v !in tags) onChange(tags + v)
        text = ""
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        tags.forEach { tag -> FilterChip(true, { onChange(tags - tag) }, { Text("$tag ✕") }) }
    }
    OutlinedTextField(text, { v -> if (v.endsWith(",") || v.endsWith(" ")) add(v.dropLast(1)) else text = v },
        label = { Text("Add a tag") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        trailingIcon = { if (text.isNotBlank()) TextButton(onClick = { add(text) }) { Text("Add") } })
    val suggest = known.filter { it !in tags && (text.isBlank() || it.contains(text, true)) }.take(8)
    if (suggest.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        suggest.forEach { s -> FilterChip(false, { add(s) }, { Text(s) }) }
    }
}

// Inbox ---------------------------------------------------------------------------------------------

@Composable
fun InboxScreen(app: WireTrackApp, open: (Sub) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var items by rememberCached<List<InboxItem>>("inbox")
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(reload) {
        try { items = app.api.inbox(); error = null } catch (e: Exception) { error = e.friendly() }
    }
    Page("Inbox", onBack = onBack, actions = {
        IconButton(onClick = { open(Sub.Notifications) }) {
            Icon(androidx.compose.material.icons.Icons.Outlined.Tune, "Notification settings")
        }
        TextButton(onClick = {
            scope.launch { runCatching { app.api.markRead(all = true) }; app.alerts.refresh(); reload++ }
        }) { Text("Mark all read") }
    }) {
        ErrorBox(error)
        val list = items ?: return@Page Loading()
        if (list.isEmpty()) Muted("Nothing here yet. Tickets sent or assigned to you, @mentions, and changes on tickets you follow show up here.")
        list.forEach { n ->
            Surface(color = if (n.read) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium, onClick = {
                    scope.launch { runCatching { app.api.markRead(ids = listOf(n.id)) }; app.alerts.refresh() }
                    n.ticketId?.let { open(Sub.Ticket(it)) }
                }) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(n.title, fontWeight = if (n.read) null else FontWeight.Bold)
                    if (n.body.isNotBlank()) Text(n.body, maxLines = 3, style = MaterialTheme.typography.bodyMedium)
                    Muted(shortTime(n.createdAt))
                }
            }
        }
    }
}

// Admin: statuses -----------------------------------------------------------------------------------

private val SWATCHES = listOf("#E8A10F", "#1565C0", "#2E7D32", "#8E244D", "#6A1B9A", "#00838F", "#D84315", "#6B6A64")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatusesScreen(app: WireTrackApp, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val rows = remember { mutableStateListOf<StatusDef>() }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // A removed status still in use: where its tickets go
    var moving by remember { mutableStateOf<String?>(null) }
    val replace = remember { mutableMapOf<String, String>() }
    var original by remember { mutableStateOf<List<StatusDef>>(emptyList()) }
    LaunchedEffect(Unit) {
        try { val m = app.api.ticketStatuses(); rows.clear(); rows.addAll(m.statuses); original = m.statuses; loaded = true }
        catch (e: Exception) { error = e.friendly() }
    }
    fun save() {
        busy = true; error = null; note = null
        scope.launch {
            try {
                val m = app.api.saveStatuses(buildJsonObject {
                    put("statuses", JsonArray(rows.map { st ->
                        buildJsonObject { if (st.key.isNotEmpty()) put("key", st.key); put("label", st.label.trim())
                            put("closed", st.closed); put("color", st.color) }
                    }))
                    put("replace", buildJsonObject { replace.forEach { (k, v) -> put(k, v) } })
                })
                rows.clear(); rows.addAll(m.statuses); original = m.statuses; replace.clear()
                MetaCache.meta = null; MetaCache.get(app)
                note = "Saved. Everyone sees the new statuses."
            } catch (e: io.github.justinmarxgit.wiretrack.data.ApiException) {
                if (e.code == "status_in_use") {
                    moving = original.firstOrNull { o -> rows.none { it.key == o.key } && o.key !in replace }?.key
                } else error = e.friendly()
            } catch (e: Exception) { error = e.friendly() } finally { busy = false }
        }
    }
    moving?.let { gone ->
        val label = original.firstOrNull { it.key == gone }?.label ?: gone
        AlertDialog(properties = keepOpen, onDismissRequest = { moving = null }, title = { Text("Move \"$label\" tickets") },
            text = {
                Column {
                    Text("Some tickets are \"$label\". Which status should they get?")
                    rows.filter { it.key.isNotEmpty() }.forEach { st ->
                        ListItem(headlineContent = { Text(st.label) }, modifier = Modifier.clickable {
                            replace[gone] = st.key; moving = null; save()
                        })
                    }
                }
            },
            confirmButton = {}, dismissButton = { TextButton(onClick = { moving = null }) { Text("Cancel") } })
    }
    Page("Ticket statuses", onBack = onBack) {
        Muted("The statuses everyone picks from, in this order. Closed ones (Done, Closed…) count as finished: " +
            "they leave the Open list and stop reminders.")
        ErrorBox(error)
        note?.let { NoteBox(it) }
        if (!loaded) return@Page Loading()
        rows.forEachIndexed { i, st ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(20.dp).background(parseColor(st.color) ?: Color.Gray, CircleShape))
                        OutlinedTextField(st.label, { v -> rows[i] = st.copy(label = v.take(40)) }, singleLine = true,
                            modifier = Modifier.weight(1f).padding(start = 8.dp))
                        IconButton(enabled = i > 0, onClick = { rows.add(i - 1, rows.removeAt(i)) }) { Icon(Icons.Outlined.ArrowUpward, "Up") }
                        IconButton(enabled = i < rows.size - 1, onClick = { rows.add(i + 1, rows.removeAt(i)) }) { Icon(Icons.Outlined.ArrowDownward, "Down") }
                        IconButton(onClick = { rows.removeAt(i) }) { Icon(Icons.Outlined.Delete, "Remove") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (st.closed) "Closed (finished)" else "Open (still to do)", Modifier.weight(1f))
                        Switch(st.closed, { rows[i] = st.copy(closed = it) })
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SWATCHES.forEach { c ->
                            Box(Modifier.size(30.dp).background(parseColor(c)!!, CircleShape).clickable { rows[i] = st.copy(color = c) },
                                contentAlignment = Alignment.Center) {
                                if (c.equals(st.color, true)) Text("✓", color = Color.White)
                            }
                        }
                    }
                }
            }
        }
        SecondButton("+ Add status", { rows.add(StatusDef(label = "New status", color = "#1565C0")) })
        BigButton("Save statuses", { save() }, busy = busy, enabled = rows.all { it.label.isNotBlank() })
    }
}

// Admin: templates, recurring, report details -------------------------------------------------------

@Composable
fun TicketTemplatesScreen(app: WireTrackApp, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<TicketTemplate>?>(null) }
    var editing by remember { mutableStateOf<TicketTemplate?>(null) }
    var adding by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reload) { try { list = app.api.ticketTemplates() } catch (e: Exception) { error = e.friendly() } }
    if (adding || editing != null) TemplateDialog(app, editing, onDismiss = { adding = false; editing = null }) {
        adding = false; editing = null; reload++
    }
    Page("Ticket templates", onBack = onBack) {
        Muted("Common jobs. On New ticket, tap one to fill in the title, description, priority and tags.")
        ErrorBox(error)
        list?.forEach { t ->
            ListItem(headlineContent = { Text(t.name) }, supportingContent = { Text(t.title) },
                trailingContent = {
                    TextButton(onClick = {
                        scope.launch { try { app.api.deleteTicketTemplate(t.id); reload++ } catch (e: Exception) { error = e.friendly() } }
                    }) { Text("Delete") }
                },
                modifier = Modifier.clickable { editing = t })
        }
        SecondButton("+ New template", { adding = true })
    }
}

@Composable
private fun TemplateDialog(app: WireTrackApp, t: TicketTemplate?, onDismiss: () -> Unit, onSaved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(t?.name ?: "") }
    var title by remember { mutableStateOf(t?.title ?: "") }
    var description by remember { mutableStateOf(t?.description ?: "") }
    var priority by remember { mutableStateOf(t?.priority ?: "normal") }
    var tags by remember { mutableStateOf(t?.tags ?: emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text(if (t == null) "New template" else "Edit template") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(name, { name = it }, "Name", supporting = "e.g. COC inspection")
                Field(title, { title = it }, "Ticket title")
                LongTextField(description, { description = it }, label = "Description")
                PriorityPicker(priority) { priority = it }
                TagsField(app, tags) { tags = it }
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && title.isNotBlank(), onClick = {
                scope.launch {
                    try {
                        app.api.saveTicketTemplate(t?.id, buildJsonObject {
                            put("name", name.trim()); put("title", title.trim()); put("description", description.trim())
                            put("priority", priority); put("tags", toJson(tags))
                        })
                        onSaved()
                    } catch (e: Exception) { error = e.friendly() }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

private val UNITS = listOf("day" to "days", "week" to "weeks", "month" to "months", "year" to "years")

@Composable
fun RecurringScreen(app: WireTrackApp, open: (Sub) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<RecurringRule>?>(null) }
    var editing by remember { mutableStateOf<RecurringRule?>(null) }
    var adding by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reload) { try { list = app.api.recurring() } catch (e: Exception) { error = e.friendly() } }
    if (adding || editing != null) RecurringDialog(app, editing, onDismiss = { adding = false; editing = null }) {
        adding = false; editing = null; reload++
    }
    Page("Recurring tickets", onBack = onBack) {
        Muted("Tickets made automatically, e.g. a yearly inspection at a site. The new ticket is due on its day, " +
            "and whoever it's for is told.")
        ErrorBox(error)
        list?.forEach { r ->
            val unit = UNITS.firstOrNull { it.first == r.unit }?.second ?: r.unit
            ListItem(headlineContent = { Text(r.name) },
                supportingContent = { Text(listOfNotNull("Every ${if (r.every == 1) unit.dropLast(1) else "${r.every} $unit"}",
                    r.site, r.assignee, "next ${r.nextOn}", if (!r.active) "paused" else null).joinToString(" · ")) },
                trailingContent = {
                    TextButton(onClick = {
                        scope.launch {
                            try { val t = app.api.runRecurringNow(r.id); reload++; open(Sub.Ticket(t.id)) }
                            catch (e: Exception) { error = e.friendly() }
                        }
                    }) { Text("Make now") }
                },
                modifier = Modifier.clickable { editing = r })
        }
        SecondButton("+ New recurring ticket", { adding = true })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecurringDialog(app: WireTrackApp, r: RecurringRule?, onDismiss: () -> Unit, onSaved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(r?.name ?: "") }
    var title by remember { mutableStateOf(r?.title ?: "") }
    var description by remember { mutableStateOf(r?.description ?: "") }
    var priority by remember { mutableStateOf(r?.priority ?: "normal") }
    var every by remember { mutableStateOf((r?.every ?: 1).toString()) }
    var unit by remember { mutableStateOf(r?.unit ?: "month") }
    var next by remember { mutableStateOf(r?.nextOn?.let { LocalDate.parse(it) } ?: LocalDate.now().plusDays(1)) }
    var site by remember { mutableStateOf(r?.siteId?.let { Site(it, r.site ?: "") }) }
    var assignee by remember { mutableStateOf(r?.assigneeId?.let { Person(it, r.assignee ?: "") }) }
    var active by remember { mutableStateOf(r?.active ?: true) }
    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    var pickingSite by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { people = runCatching { People.get(app) }.getOrDefault(emptyList()) }
    if (pickingSite) SitePicker(app, onPick = { site = it; pickingSite = false }, onDismiss = { pickingSite = false })
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text(if (r == null) "New recurring ticket" else "Recurring ticket") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(name, { name = it }, "Name", supporting = "e.g. Yearly DB inspection")
                Field(title, { title = it }, "Ticket title")
                LongTextField(description, { description = it }, label = "Description", minLines = 2)
                PriorityPicker(priority) { priority = it }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Every")
                    OutlinedTextField(every, { every = it.filter(Char::isDigit).take(3) }, singleLine = true,
                        modifier = Modifier.size(width = 80.dp, height = 56.dp))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    UNITS.forEach { (k, l) -> FilterChip(unit == k, { unit = k }, { Text(l) }) }
                }
                Text("Next one", style = MaterialTheme.typography.titleSmall)
                DueRow(next, null) { d, _ -> if (d != null) next = d }
                TextButton(onClick = { pickingSite = true }) { Text("Site: ${site?.name ?: "none"}") }
                Text("For", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(assignee == null, { assignee = null }, { Text("Nobody yet") })
                    people.forEach { p -> FilterChip(assignee?.id == p.id, { assignee = p }, { Text(p.name) }) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Active", Modifier.weight(1f)); Switch(active, { active = it }) }
                ErrorBox(error)
                if (r != null) TextButton(onClick = {
                    scope.launch { try { app.api.deleteRecurring(r.id); onSaved() } catch (e: Exception) { error = e.friendly() } }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && title.isNotBlank() && (every.toIntOrNull() ?: 0) > 0, onClick = {
                scope.launch {
                    try {
                        app.api.saveRecurring(r?.id, buildJsonObject {
                            put("name", name.trim()); put("title", title.trim()); put("description", description.trim())
                            put("priority", priority); put("every", every.toInt()); put("unit", unit)
                            put("next_on", next.toString()); put("active", active)
                            site?.let { put("site_id", it.id) }; assignee?.let { put("assignee_id", it.id) }
                        })
                        onSaved()
                    } catch (e: Exception) { error = e.friendly() }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
fun ReportDetailsScreen(app: WireTrackApp, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var company by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var footer by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        runCatching { app.api.reportSettings() }.onSuccess {
            company = it.company; address = it.address; phone = it.phone; email = it.email; footer = it.footer
        }.onFailure { error = it.friendly() }
    }
    Page("Job report details", onBack = onBack) {
        Muted("Shown at the top of job reports (PDF) that you send to customers.")
        Field(company, { company = it }, "Company name")
        Field(address, { address = it }, "Address")
        Field(phone, { phone = it }, "Phone")
        Field(email, { email = it }, "Email")
        Field(footer, { footer = it }, "Footer", supporting = "e.g. registration number, banking details")
        ErrorBox(error)
        note?.let { NoteBox(it) }
        BigButton("Save", {
            scope.launch {
                try {
                    app.api.saveReportSettings(buildJsonObject {
                        put("company", company.trim()); put("address", address.trim()); put("phone", phone.trim())
                        put("email", email.trim()); put("footer", footer.trim())
                    })
                    note = "Saved."
                } catch (e: Exception) { error = e.friendly() }
            }
        })
    }
}

/** One line under a ticket's title: due, tags, followers. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TicketBadges(t: Ticket) {
    val bits = listOfNotNull(dueText(t), t.tags.takeIf { it.isNotEmpty() }?.joinToString(" ") { "#$it" })
    if (bits.isEmpty()) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        dueText(t)?.let {
            Text(it + if (t.overdue) " · overdue" else "", style = MaterialTheme.typography.labelLarge,
                color = if (t.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        t.tags.forEach { Text("#$it", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
    }
}
