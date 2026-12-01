package io.github.justinmarxgit.wiretrack.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.MoreTime
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Drafts
import io.github.justinmarxgit.wiretrack.data.hadDraft
import io.github.justinmarxgit.wiretrack.data.rememberDraft
import io.github.justinmarxgit.wiretrack.data.Ticket
import io.github.justinmarxgit.wiretrack.data.TimeEntry
import io.github.justinmarxgit.wiretrack.data.TimeReport
import io.github.justinmarxgit.wiretrack.data.TimeSuggestion
import io.github.justinmarxgit.wiretrack.data.TimerState
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

// Formatting ----------------------------------------------------------------------------------------

private val HM = DateTimeFormatter.ofPattern("HH:mm")
private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())

fun local(iso: String): ZonedDateTime = OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault())

fun duration(minutes: Int): String = when {
    minutes < 60 -> "${minutes}m"
    minutes % 60 == 0 -> "${minutes / 60}h"
    else -> "${minutes / 60}h ${minutes % 60}m"
}

private fun clock(seconds: Long) = "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)

private fun span(start: String, end: String?) =
    local(start).format(HM) + "–" + (end?.let { local(it).format(HM) } ?: "now")

private fun TimeEntry.label() = ticketNumber?.let { "$it ${ticketTitle.orEmpty()}" } ?: site ?: "No ticket"

// The Time tab ---------------------------------------------------------------------------------------

@Composable
fun TimeTab(app: WireTrackApp, canViewAll: Boolean, open: (Sub) -> Unit) {
    val scope = rememberCoroutineScope()
    var entries by rememberCached<List<TimeEntry>>("time-tab")
    var timer by rememberCached<TimerState>("timer")
    var suggestions by remember { mutableStateOf(ScreenCache.get<List<TimeSuggestion>>("suggestions") ?: emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<TimeEntry?>(null) }
    var adding by remember { mutableStateOf(false) }
    var pickingTimer by remember { mutableStateOf(false) }
    var using by remember { mutableStateOf<TimeSuggestion?>(null) }
    val here by app.tracker.here.collectAsState()
    val tracking by app.tracker.enabled.collectAsState()
    val sent by app.offline.sent.collectAsState()

    LaunchedEffect(reload, sent) {
        try {
            val start = LocalDate.now().minusDays(30).toString()
            entries = app.api.timeEntries(start = start)
            timer = runCatching { app.api.timer() }.getOrNull()
            suggestions = runCatching { app.api.suggestions() }.getOrDefault(emptyList())
            error = null
        } catch (e: Exception) { error = e.friendly() }
    }

    if (adding || editing != null) EntryDialog(app, editing, null, onDismiss = { adding = false; editing = null }) {
        adding = false; editing = null; reload++
    }
    if (pickingTimer) TicketPickDialog(app, "Start the timer for", onDismiss = { pickingTimer = false }) { t ->
        pickingTimer = false
        scope.launch {
            try { app.api.startTimer(t?.id, t?.site?.id ?: here?.id); reload++ } catch (e: Exception) { error = e.friendly() }
        }
    }
    using?.let { s -> SuggestionDialog(app, s, onDismiss = { using = null }) { using = null; reload++ } }

    Scaffold(floatingActionButton = {
        ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Outlined.Add, null) },
            text = { Text("Add time") })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Time", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = { open(Sub.TimeOnSite) }) { Icon(Icons.Outlined.LocationOn, "Time on site") }
                IconButton(onClick = { open(Sub.Reports) }) { Icon(Icons.Outlined.BarChart, "Reports") }
            }
            ErrorBox(error)
            TimerCard(timer?.running, onStart = { pickingTimer = true }, onStop = {
                scope.launch { try { app.api.stopTimer(); reload++ } catch (e: Exception) { error = e.friendly() } }
            })
            here?.let { h ->
                NoteBox("You're at ${h.name} since ${Instant.ofEpochMilli(h.since).atZone(ZoneId.systemDefault()).format(HM)}.")
            }
            if (!tracking) Card(onClick = { open(Sub.TimeOnSite) },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(14.dp)) {
                    Text("Turn on time on site", style = MaterialTheme.typography.titleSmall)
                    Muted("WireTrack notices when you arrive at and leave a job site, and suggests the time here.")
                }
            }
            suggestions.forEach { s ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("You were at ${s.site}", style = MaterialTheme.typography.titleSmall)
                            Text("${span(s.start, if (s.stillThere) null else s.end)} · ${duration(s.minutes)}")
                        }
                        Button(onClick = { using = s }) { Text("Add") }
                    }
                }
            }
            val list = entries
            if (list == null && error == null) Loading()
            if (list != null) {
                val today = LocalDate.now()
                val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val todayMin = list.filter { local(it.startedAt).toLocalDate() == today }.sumOf { it.minutes }
                val weekMin = list.filter { !local(it.startedAt).toLocalDate().isBefore(weekStart) }.sumOf { it.minutes }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Total("Today", todayMin, Modifier.weight(1f))
                    Total("This week", weekMin, Modifier.weight(1f))
                }
                if (list.isEmpty()) Muted("No time logged in the last 30 days.")
                list.groupBy { local(it.startedAt).toLocalDate() }.forEach { (day, rows) ->
                    Row(Modifier.padding(top = 8.dp)) {
                        Text(if (day == today) "Today" else day.format(DAY), style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f))
                        Text(duration(rows.sumOf { it.minutes }), style = MaterialTheme.typography.titleSmall)
                    }
                    rows.forEach { e -> EntryRow(e, showUser = canViewAll) { if (!e.running) editing = e } }
                }
            }
            Spacer(Modifier.heightIn(min = 80.dp))
        }
    }
}

@Composable
private fun Total(label: String, minutes: Int, modifier: Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(14.dp)) {
            Muted(label)
            Text(duration(minutes), style = MaterialTheme.typography.headlineSmall)
        }
    }
}

@Composable
private fun EntryRow(e: TimeEntry, showUser: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(e.label()) },
        supportingContent = {
            Text(listOfNotNull(span(e.startedAt, e.endedAt), duration(e.minutes),
                e.user.takeIf { showUser || it.startsWith("You (") }, e.note.ifBlank { null }).joinToString(" · "))
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun TimerCard(running: TimeEntry?, onStart: () -> Unit, onStop: () -> Unit) {
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running?.id) {
        while (running != null) { nowMs = System.currentTimeMillis(); delay(1000) }
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (running == null) {
                    Text("Timer", style = MaterialTheme.typography.titleSmall)
                    Muted("Start it when you begin; stop it when you're done.")
                } else {
                    Text(running.label(), style = MaterialTheme.typography.titleSmall)
                    val secs = (nowMs - local(running.startedAt).toInstant().toEpochMilli()) / 1000
                    Text(clock(secs.coerceAtLeast(0)), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium)
                }
            }
            if (running == null) Button(onClick = onStart) { Icon(Icons.Outlined.PlayArrow, null); Text(" Start") }
            else Button(onClick = onStop) { Icon(Icons.Outlined.Stop, null); Text(" Stop") }
        }
    }
}

// Picking a ticket ----------------------------------------------------------------------------------

@Composable
fun TicketPickDialog(app: WireTrackApp, title: String, onDismiss: () -> Unit, onPick: (Ticket?) -> Unit) {
    var q by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<Ticket>?>(null) }
    LaunchedEffect(q) {
        if (q.isNotEmpty()) delay(250)
        list = runCatching { app.api.tickets(q, open = true) }.getOrNull() ?: emptyList()
    }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text(title) }, confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(q, { q = it }, label = { Text("Search tickets") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                ListItem(headlineContent = { Text("No ticket") }, modifier = Modifier.clickable { onPick(null) })
                list?.forEach { t ->
                    ListItem(headlineContent = { Text("${t.number} ${t.title}") },
                        supportingContent = t.site?.let { { Text(it.name) } },
                        modifier = Modifier.clickable { onPick(t) })
                }
            }
        })
}

// Adding and editing ---------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateTimeRow(label: String, value: ZonedDateTime, onChange: (ZonedDateTime) -> Unit) {
    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    Column {
        Muted(label)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pickDate = true }) { Text(value.format(DAY)) }
            OutlinedButton(onClick = { pickTime = true }) { Text(value.format(HM)) }
        }
    }
    if (pickDate) {
        val state = rememberDatePickerState(initialSelectedDateMillis =
            value.toLocalDate().atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { ms ->
                        val d = Instant.ofEpochMilli(ms).atZone(ZoneId.of("UTC")).toLocalDate()
                        onChange(value.with(d))
                    }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Cancel") } }) { DatePicker(state) }
    }
    if (pickTime) {
        val state = rememberTimePickerState(value.hour, value.minute, is24Hour = true)
        AlertDialog(properties = keepOpen, onDismissRequest = { pickTime = false }, text = { TimePicker(state) },
            confirmButton = {
                TextButton(onClick = { onChange(value.with(LocalTime.of(state.hour, state.minute))); pickTime = false }) {
                    Text("OK")
                }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("Cancel") } })
    }
}

private fun entryBody(ticket: Ticket?, siteId: String?, start: ZonedDateTime, end: ZonedDateTime, note: String,
                      source: String): JsonObject = buildJsonObject {
    ticket?.let { put("ticket_id", it.id) }
    (siteId ?: ticket?.site?.id)?.let { put("site_id", it) }
    put("started_at", start.toOffsetDateTime().toString())
    put("ended_at", end.toOffsetDateTime().toString())
    put("note", note)
    put("source", source)
}

/** New entry (entry null) or changing one. presetTicket: adding from a ticket. */
@Composable
fun EntryDialog(app: WireTrackApp, entry: TimeEntry?, presetTicket: Ticket?, onDismiss: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val nowZ = ZonedDateTime.now().withSecond(0).withNano(0)
    var ticket by remember { mutableStateOf(presetTicket ?: entry?.ticketId?.let {
        Ticket(id = it, number = entry.ticketNumber ?: "", title = entry.ticketTitle ?: "") }) }
    var start by remember { mutableStateOf(entry?.let { local(it.startedAt) } ?: nowZ.minusHours(1)) }
    var end by remember { mutableStateOf(entry?.endedAt?.let { local(it) } ?: nowZ) }
    val dk = "time:${entry?.id ?: presetTicket?.id ?: "new"}:note"
    var note by rememberDraft(dk, entry?.note ?: "")
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    if (picking) TicketPickDialog(app, "Which ticket?", onDismiss = { picking = false }) { ticket = it; picking = false }

    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss,
        title = { Text(if (entry == null) "Add time" else "Change time") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Opened from a ticket: it goes on that ticket, nothing to choose
                if (presetTicket != null) ListItem(headlineContent = { Text("${presetTicket.number} ${presetTicket.title}") },
                    supportingContent = { Text("This ticket") })
                else ListItem(headlineContent = { Text(ticket?.let { "${it.number} ${it.title}" } ?: "No ticket") },
                    supportingContent = { Text("Tap to choose") }, modifier = Modifier.clickable { picking = true })
                DateTimeRow("Start", start) { start = it }
                DateTimeRow("End", end) { end = it }
                val mins = java.time.Duration.between(start, end).toMinutes()
                Muted(if (mins >= 0) duration(mins.toInt()) else "The end is before the start")
                OutlinedTextField(note, { note = it }, label = { Text("Note (optional)") }, modifier = Modifier.fillMaxWidth())
                ErrorBox(error)
                if (entry != null) TextButton(onClick = {
                    scope.launch {
                        try { app.api.deleteTimeEntry(entry.id); onDone() } catch (e: Exception) { error = e.friendly() }
                    }
                }) { Text("Delete this entry", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && !end.isBefore(start), onClick = {
                busy = true
                scope.launch {
                    try {
                        app.api.saveTimeEntry(entry?.id, entryBody(ticket, entry?.siteId, start, end, note.trim(),
                            entry?.source ?: "manual"), "Time: ${ticket?.number ?: "no ticket"}")
                        Drafts.clear(dk)
                        onDone()
                    } catch (e: Exception) { error = e.friendly(); busy = false }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** Turning a visit into time: on one ticket, split over several, or none. */
@Composable
private fun SuggestionDialog(app: WireTrackApp, s: TimeSuggestion, onDismiss: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var start by remember { mutableStateOf(local(s.start).withSecond(0).withNano(0)) }
    var end by remember { mutableStateOf(local(s.end).withSecond(0).withNano(0)) }
    val chosen = remember { mutableStateListOf<String>().apply { s.tickets.firstOrNull()?.let { add(it.id) } } }
    var other by remember { mutableStateOf<Ticket?>(null) }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    if (picking) TicketPickDialog(app, "Which ticket?", onDismiss = { picking = false }) { other = it; picking = false }

    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text("Time at ${s.site}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DateTimeRow("Start", start) { start = it }
                DateTimeRow("End", end) { end = it }
                if (s.tickets.isNotEmpty()) Text("For", style = MaterialTheme.typography.titleSmall)
                s.tickets.forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable {
                        if (t.id in chosen) chosen.remove(t.id) else chosen.add(t.id)
                    }) {
                        Checkbox(checked = t.id in chosen, onCheckedChange = { on -> if (on) chosen.add(t.id) else chosen.remove(t.id) })
                        Text("${t.number} ${t.title}")
                    }
                }
                TextButton(onClick = { picking = true }) { Text(other?.let { "Also: ${it.number} ${it.title}" } ?: "Another ticket…") }
                val count = chosen.size + (if (other != null) 1 else 0)
                if (count > 1) Muted("The time is split evenly between the $count tickets.")
                if (count == 0) Muted("Saved without a ticket.")
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && end.isAfter(start), onClick = {
                busy = true
                scope.launch {
                    try {
                        val tickets: List<Ticket?> = (s.tickets.filter { it.id in chosen }
                            .map { Ticket(id = it.id, number = it.number, title = it.title) } + listOfNotNull(other))
                            .ifEmpty { listOf(null) }
                        val total = java.time.Duration.between(start, end).seconds
                        tickets.forEachIndexed { i, t ->
                            val a = start.plusSeconds(total * i / tickets.size)
                            val b = start.plusSeconds(total * (i + 1) / tickets.size)
                            app.api.saveTimeEntry(null, entryBody(t, s.siteId, a, b, "", "suggested"),
                                "Time at ${s.site}")
                        }
                        onDone()
                    } catch (e: Exception) { error = e.friendly(); busy = false }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// On a ticket ----------------------------------------------------------------------------------------

/**
 * Time on one ticket. The ticket page shows the timer and Add time as icons and the total as a chip; this keeps the
 * entries, the running timer and today's visit suggestions behind them.
 */
@Stable
class TicketTimeState(private val app: WireTrackApp, private val scope: CoroutineScope, ticket: Ticket) {
    var ticket by mutableStateOf(ticket)
    var entries by mutableStateOf(ScreenCache.get<List<TimeEntry>>("time-ticket:${ticket.id}"))
    var timer by mutableStateOf(ScreenCache.get<TimerState>("timer"))
    var suggestions by mutableStateOf(ScreenCache.get<List<TimeSuggestion>>("suggestions:${ticket.id}") ?: emptyList())
    var reload by mutableStateOf(0)
    var adding by mutableStateOf(false)
    var showing by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    /** Without the time permission there's no list, and the ticket shows no time at all. */
    val allowed get() = entries != null
    val runningHere get() = timer?.running?.ticketId == ticket.id
    val minutes get() = entries.orEmpty().sumOf { it.minutes }

    fun toggleTimer() = scope.launch {
        try {
            if (runningHere) app.api.stopTimer() else app.api.startTimer(ticket.id, ticket.site?.id)
            error = null; reload++
        } catch (e: Exception) { error = e.friendly() }
    }
}

@Composable
fun rememberTicketTime(app: WireTrackApp, ticket: Ticket): TicketTimeState {
    val scope = rememberCoroutineScope()
    val state = remember(ticket.id) { TicketTimeState(app, scope, ticket) }
    state.ticket = ticket
    LaunchedEffect(ticket.id, state.reload) {
        state.entries = runCatching { app.api.timeEntries(ticketId = ticket.id) }.getOrNull()
            ?.also { ScreenCache.put("time-ticket:${ticket.id}", it) }
        state.timer = runCatching { app.api.timer() }.getOrNull()?.also { ScreenCache.put("timer", it) }
        state.suggestions = runCatching { app.api.suggestions(ticketId = ticket.id) }.getOrDefault(emptyList())
            .also { ScreenCache.put("suggestions:${ticket.id}", it) }
    }
    return state
}

/** "You were here 07:58–15:41. Add" from today's visit to the ticket's site. */
@Composable
fun TicketTimeSuggestions(state: TicketTimeState) {
    var using by remember { mutableStateOf<TimeSuggestion?>(null) }
    val app = LocalContext.current.applicationContext as WireTrackApp
    using?.let { s ->
        // Opened from this ticket: it's ticked first
        val t = state.ticket
        val first = s.copy(tickets = listOf(io.github.justinmarxgit.wiretrack.data.SuggestionTicket(t.id, t.number, t.title)) +
            s.tickets.filter { it.id != t.id })
        SuggestionDialog(app, first, onDismiss = { using = null }) { using = null; state.reload++ }
    }
    state.suggestions.forEach { s ->
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("You were here ${span(s.start, if (s.stillThere) null else s.end)} (${duration(s.minutes)}).",
                    Modifier.weight(1f))
                Button(onClick = { using = s }) { Text("Add") }
            }
        }
    }
}

/** Add time, and the list of time on the ticket (tap one to change it). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TicketTimeDialogs(state: TicketTimeState) {
    val app = LocalContext.current.applicationContext as WireTrackApp
    var editing by remember { mutableStateOf<TimeEntry?>(null) }
    if (state.adding) EntryDialog(app, null, state.ticket, onDismiss = { state.adding = false }) {
        state.adding = false; state.reload++
    }
    editing?.let { e -> EntryDialog(app, e, state.ticket, onDismiss = { editing = null }) { editing = null; state.reload++ } }
    if (state.showing) ModalBottomSheet(onDismissRequest = { state.showing = false }) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Time · ${duration(state.minutes)}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { state.showing = false; state.adding = true }) { Icon(Icons.Outlined.MoreTime, "Add time") }
            }
            val list = state.entries.orEmpty()
            if (list.isEmpty()) Muted("No time on this ticket yet.")
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                list.forEach { e ->
                    Column(Modifier.fillMaxWidth().clickable(enabled = !e.running) { editing = e }.padding(vertical = 8.dp)) {
                        Row {
                            Text(e.user, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            Text(if (e.running) "running" else duration(e.minutes), style = MaterialTheme.typography.labelLarge)
                        }
                        Muted("${local(e.startedAt).format(DAY)} · ${span(e.startedAt, e.endedAt)}")
                        if (e.note.isNotBlank()) Text(e.note, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

// Reports --------------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReportsScreen(app: WireTrackApp, canViewAll: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val today = LocalDate.now()
    val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val ranges = linkedMapOf(
        "This week" to (monday to today),
        "Last week" to (monday.minusWeeks(1) to monday.minusDays(1)),
        "This month" to (today.withDayOfMonth(1) to today),
        "Last month" to (today.minusMonths(1).withDayOfMonth(1) to today.withDayOfMonth(1).minusDays(1)),
    )
    var range by remember { mutableStateOf("This week") }
    var group by remember { mutableStateOf("ticket") }
    var report by remember { mutableStateOf<TimeReport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val (from, to) = ranges.getValue(range)
    LaunchedEffect(range, group) {
        report = null
        try { report = app.api.timeReport(from.toString(), to.toString(), group); error = null } catch (e: Exception) { error = e.friendly() }
    }
    Page("Time reports", onBack = onBack, actions = {
        IconButton(onClick = {
            scope.launch {
                try {
                    val rows = app.api.timeEntries(start = from.toString(), end = to.toString())
                    val csv = buildString {
                        appendLine("Date,Start,End,Minutes,Person,Ticket,Title,Site,Note")
                        rows.sortedBy { it.startedAt }.forEach { e ->
                            fun q(s: String?) = "\"" + (s ?: "").replace("\"", "\"\"") + "\""
                            appendLine(listOf(local(e.startedAt).toLocalDate().toString(), local(e.startedAt).format(HM),
                                e.endedAt?.let { local(it).format(HM) } ?: "", e.minutes.toString(), q(e.user),
                                q(e.ticketNumber), q(e.ticketTitle), q(e.site), q(e.note)).joinToString(","))
                        }
                    }
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_SUBJECT, "WireTrack time $from to $to")
                        putExtra(Intent.EXTRA_TEXT, csv)
                    }, "Share time"))
                } catch (e: Exception) { error = e.friendly() }
            }
        }) { Icon(Icons.Outlined.Share, "Share as CSV") }
    }) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ranges.keys.forEach { r -> FilterChip(selected = range == r, onClick = { range = r }, label = { Text(r) }) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOfNotNull("ticket" to "Per ticket", "site" to "Per site", ("user" to "Per person").takeIf { canViewAll },
                "day" to "Per day").forEach { (k, label) ->
                FilterChip(selected = group == k, onClick = { group = k }, label = { Text(label) })
            }
        }
        Muted("${from.format(DAY)} – ${to.format(DAY)}")
        ErrorBox(error)
        val r = report ?: return@Page Loading()
        Text("Total ${duration(r.totalMinutes)}", style = MaterialTheme.typography.headlineSmall)
        if (r.groups.isEmpty()) Muted("No time logged in this period.")
        val most = r.groups.maxOfOrNull { it.minutes }?.coerceAtLeast(1) ?: 1
        r.groups.forEach { g ->
            Column {
                Row {
                    Text(g.label, Modifier.weight(1f))
                    Text(duration(g.minutes), fontWeight = FontWeight.Medium)
                }
                LinearProgressIndicator(progress = { g.minutes.toFloat() / most }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }
    }
}

// Time on site (settings) ---------------------------------------------------------------------------

@Composable
fun TimeOnSiteScreen(app: WireTrackApp, onBack: () -> Unit) {
    val context = LocalContext.current
    val enabled by app.tracker.enabled.collectAsState()
    val here by app.tracker.here.collectAsState()
    var refresh by remember { mutableStateOf(0) }
    val fine = remember(refresh) { app.tracker.hasForeground(context) }
    val background = remember(refresh) { app.tracker.hasBackground(context) }

    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refresh++; app.tracker.setEnabled(true)
    }
    fun turnOn() {
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        else app.tracker.setEnabled(true)
    }
    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        refresh++; if (ok) turnOn()
    }
    val askFine = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        refresh++
        if (r[Manifest.permission.ACCESS_FINE_LOCATION] == true && Build.VERSION.SDK_INT >= 29 && !app.tracker.hasBackground(context)) {
            askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else if (r[Manifest.permission.ACCESS_FINE_LOCATION] == true) turnOn()
    }
    LaunchedEffect(Unit) { while (true) { delay(1500); refresh++ } }  // permissions changed in Settings

    Page("Time on site", onBack = onBack) {
        Text("WireTrack can notice when you arrive at and leave a job site, so the Time tab can suggest " +
            "\"You were at Smith House 07:58–15:41. Add this?\" You decide what's saved.")
        Muted("Only arriving and leaving are recorded, never your route. It uses the phone's own location " +
            "(GPS only near sites, to save battery) and shows a quiet notification while it's on.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Time on site", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Switch(checked = enabled && fine && background, onCheckedChange = { on ->
                when {
                    !on -> app.tracker.setEnabled(false)
                    !fine -> askFine.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    !background -> askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    else -> turnOn()
                }
            })
        }
        if (enabled && fine && !background) {
            NoteBox("Android needs location set to \"Allow all the time\" for this. Tap below, then Permissions → Location.")
            OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }) { Text("Open app settings") }
        }
        if (enabled && fine && background) {
            NoteBox(here?.let { "You're at ${it.name} now." } ?: "On. Not at a job site right now.")
            Muted("Sites need a location on the map (Sites → a site → Edit) to be noticed. The circle's size is the site's radius.")
        }
        HorizontalDivider()
        Text("Showing what's here", style = MaterialTheme.typography.titleSmall)
        Muted("When you're at a site, Tickets and Inventory show that site's tickets and parts first, with Show all to go back. " +
            "This works with time on site off too, using your location when you open the app.")
        if (!fine) OutlinedButton(onClick = {
            askFine.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }) { Text("Allow location while using the app") }
        Spacer(Modifier.width(1.dp))
    }
}

private fun Instant.atZone(): ZonedDateTime = atZone(ZoneId.systemDefault())
