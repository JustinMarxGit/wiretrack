package io.github.justinmarxgit.wiretrack.ui

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.CalendarData
import io.github.justinmarxgit.wiretrack.data.Drafts
import io.github.justinmarxgit.wiretrack.data.PlanSettings
import io.github.justinmarxgit.wiretrack.data.Site
import io.github.justinmarxgit.wiretrack.data.Ticket
import io.github.justinmarxgit.wiretrack.data.TicketSummary
import io.github.justinmarxgit.wiretrack.data.Todo
import io.github.justinmarxgit.wiretrack.data.friendly
import io.github.justinmarxgit.wiretrack.data.hadDraft
import io.github.justinmarxgit.wiretrack.data.rememberDraft
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val DAY_HEAD = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.getDefault())

private fun dayLabel(day: String?): String {
    val d = day?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return "No day yet"
    val today = LocalDate.now()
    return when {
        d.isBefore(today) -> "Earlier (not done)"
        d == today -> "Today"
        d == today.plusDays(1) -> "Tomorrow"
        else -> d.format(DAY_HEAD)
    }
}

private fun Todo.whenText(): String? = listOfNotNull(startTime, durationMin?.let { duration(it) }).joinToString(" · ").ifBlank { null }

// The Plan tab --------------------------------------------------------------------------------------

/** Your own plan: to-dos in your order of operations (at a site, for a ticket), and a calendar with due dates. */
@Composable
fun PlanTab(app: WireTrackApp, open: (Sub) -> Unit) {
    var calendar by rememberSaveable { mutableStateOf(false) }
    var showDone by rememberSaveable { mutableStateOf(false) }
    var ordering by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!calendar, { calendar = false }, { Text("To-do list") })
            Spacer(Modifier.size(8.dp))
            FilterChip(calendar, { calendar = true }, { Text("Calendar") })
            Spacer(Modifier.weight(1f))
            if (!calendar) {
                androidx.compose.material3.IconToggleButton(showDone, { showDone = it }) {
                    Icon(Icons.Outlined.TaskAlt, if (showDone) "Hide done" else "Show done")
                }
                androidx.compose.material3.IconToggleButton(ordering, { ordering = it }) {
                    Icon(Icons.Outlined.SwapVert, if (ordering) "Done ordering" else "Change order")
                }
            }
            IconButton(onClick = { open(Sub.PlanSettings) }) { Icon(Icons.Outlined.Settings, "Reminders") }
        }
        if (calendar) CalendarView(app, open) else TodoList(app, open, showDone, ordering)
    }
}

@Composable
private fun TodoList(app: WireTrackApp, open: (Sub) -> Unit, showDone: Boolean, ordering: Boolean) {
    val scope = rememberCoroutineScope()
    var todos by rememberCached<List<Todo>>("todos")
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<Todo?>(null) }
    var adding by remember { mutableStateOf(false) }
    val sent by app.offline.sent.collectAsState()
    LaunchedEffect(reload, sent) {
        try {
            // Everything not done, and what was done from a week ago on
            val open = app.api.todos(done = false)
            val recent = app.api.todos(start = LocalDate.now().minusDays(7).toString(), done = true)
            todos = open + recent.filter { r -> open.none { it.id == r.id } }
            error = null
            app.planAlarms.refresh()
        } catch (e: Exception) { error = e.friendly() }
    }
    if (adding || editing != null) TodoDialog(app, editing, null, onDismiss = { adding = false; editing = null }) {
        adding = false; editing = null; reload++
    }
    fun tick(t: Todo, done: Boolean) {
        todos = todos?.map { if (it.id == t.id) it.copy(done = done) else it }
        scope.launch {
            try { app.api.tickTodo(t.id, done); app.planAlarms.refresh() } catch (e: Exception) {
                todos = todos?.map { if (it.id == t.id) it.copy(done = !done) else it }
                error = e.friendly()
            }
        }
    }
    fun move(group: List<Todo>, i: Int, by: Int) {
        val m = group.toMutableList(); m.add(i + by, m.removeAt(i))
        val order = m.map { it.id }
        todos = todos?.map { t -> order.indexOf(t.id).takeIf { it >= 0 }?.let { t.copy(position = it + 1) } ?: t }
        scope.launch { try { app.api.reorderTodos(order) } catch (e: Exception) { error = e.friendly() } }
    }

    Scaffold(floatingActionButton = {
        ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Outlined.Add, "Add to-do") }, text = { Text("Add to-do") })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ErrorBox(error)
            val list = todos ?: return@Column Loading()
            val shown = list.filter { showDone || !it.done }
            if (shown.isEmpty()) Muted("Nothing planned.")
            val today = LocalDate.now().toString()
            // Undone ones from earlier days come first, then today onward, then the ones without a day
            shown.groupBy { t -> t.day?.let { if (it < today && !t.done) "0" else it } ?: "z" }.toSortedMap().forEach { (key, items) ->
                val group = items.sortedWith(compareBy({ it.position }, { it.startTime ?: "99" }))
                Text(dayLabel(if (key == "0") "0000-01-01" else group.first().day), style = MaterialTheme.typography.titleSmall,
                    color = if (key == "0") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 12.dp))
                group.forEachIndexed { i, t ->
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium,
                        onClick = { editing = t }) {
                        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(t.done, { tick(t, it) })
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text(t.title, textDecoration = if (t.done) TextDecoration.LineThrough else null,
                                    color = if (t.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                                val bits = listOfNotNull(t.whenText(), t.site, t.ticketNumber?.let { "$it ${t.ticketTitle.orEmpty()}".trim() })
                                if (bits.isNotEmpty()) Muted(bits.joinToString(" · "))
                            }
                            if (ordering) {
                                IconButton(enabled = i > 0, onClick = { move(group, i, -1) }) { Icon(Icons.Outlined.ArrowUpward, "Earlier") }
                                IconButton(enabled = i < group.size - 1, onClick = { move(group, i, 1) }) { Icon(Icons.Outlined.ArrowDownward, "Later") }
                            } else if (t.ticketId != null) TextButton(onClick = { open(Sub.Ticket(t.ticketId)) }) { Text("Ticket") }
                        }
                    }
                }
            }
            Spacer(Modifier.heightIn(min = 96.dp))
        }
    }
}

@Composable
private fun CalendarView(app: WireTrackApp, open: (Sub) -> Unit) {
    var month by remember { mutableStateOf(YearMonth.now()) }
    var picked by remember { mutableStateOf(LocalDate.now()) }
    var data by remember { mutableStateOf<CalendarData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Todo?>(null) }
    var reload by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(month, reload) {
        data = null
        try { data = app.api.calendar(month.atDay(1).toString(), month.atEndOfMonth().toString()); error = null }
        catch (e: Exception) { error = e.friendly() }
    }
    if (adding || editing != null) TodoDialog(app, editing, null, presetDay = picked, onDismiss = { adding = false; editing = null }) {
        adding = false; editing = null; reload++
    }
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { month = month.minusMonths(1) }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Previous month") }
            Text(month.month.getDisplayName(TextStyle.FULL, locale) + " " + month.year,
                style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            IconButton(onClick = { month = month.plusMonths(1) }) { Icon(Icons.AutoMirrored.Outlined.ArrowForward, "Next month") }
        }
        ErrorBox(error)
        val d = data
        Row {
            DayOfWeek.entries.forEach { w ->
                Text(w.getDisplayName(TextStyle.SHORT, locale), Modifier.weight(1f), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val first = month.atDay(1)
        val lead = first.dayOfWeek.value - 1
        val cells = (List(lead) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }).chunked(7)
        cells.forEach { week ->
            Row {
                (week + List(7 - week.size) { null }).forEach { day ->
                    Box(Modifier.weight(1f).aspectRatio(1f).padding(2.dp), contentAlignment = Alignment.Center) {
                        if (day != null) {
                            val todos = d?.todos?.count { it.day == day.toString() && !it.done } ?: 0
                            val due = d?.due?.count { it.dueDate == day.toString() } ?: 0
                            val selected = day == picked
                            Column(Modifier.fillMaxSize()
                                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                                    MaterialTheme.shapes.small)
                                .then(if (day == LocalDate.now()) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small) else Modifier)
                                .clickable { picked = day }, horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                Text("${day.dayOfMonth}", fontWeight = if (day == LocalDate.now()) FontWeight.Bold else null)
                                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                    if (todos > 0) Box(Modifier.size(7.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                                    if (due > 0) Box(Modifier.size(7.dp).background(MaterialTheme.colorScheme.error, CircleShape))
                                }
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape)); Text("  to-dos   ", style = MaterialTheme.typography.labelSmall)
            Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.error, CircleShape)); Text("  tickets due", style = MaterialTheme.typography.labelSmall)
        }
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(picked.format(DAY_HEAD), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { adding = true }) { Text("+ Add to-do") }
        }
        if (d == null && error == null) Loading()
        d?.due?.filter { it.dueDate == picked.toString() }?.forEach { t ->
            ListItem(headlineContent = { Text("${t.number} ${t.title}") },
                supportingContent = { Text(listOfNotNull("Due" + (t.dueTime?.let { " at $it" } ?: ""), t.site,
                    if (t.overdue) "overdue" else null).joinToString(" · ")) },
                modifier = Modifier.clickable { open(Sub.Ticket(t.id)) })
        }
        d?.todos?.filter { it.day == picked.toString() }?.sortedWith(compareBy({ it.position }, { it.startTime ?: "99" }))?.forEach { t ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { editing = t }) {
                Checkbox(t.done, { done ->
                    data = d.copy(todos = d.todos.map { if (it.id == t.id) it.copy(done = done) else it })
                    scope.launch {
                        try { app.api.tickTodo(t.id, done); app.planAlarms.refresh() } catch (e: Exception) {
                            // It wasn't saved, so it doesn't look saved
                            data = data?.let { x -> x.copy(todos = x.todos.map { if (it.id == t.id) it.copy(done = !done) else it }) }
                            error = e.friendly()
                        }
                    }
                })
                Column {
                    Text(t.title, textDecoration = if (t.done) TextDecoration.LineThrough else null)
                    listOfNotNull(t.whenText(), t.site, t.ticketNumber).joinToString(" · ").ifBlank { null }?.let { Muted(it) }
                }
            }
        }
        if (d != null && d.due.none { it.dueDate == picked.toString() } && d.todos.none { it.day == picked.toString() }) Muted("Nothing on this day.")
        Spacer(Modifier.heightIn(min = 32.dp))
    }
}

// Adding and changing a to-do -----------------------------------------------------------------------

private val DURATIONS = listOf(30, 60, 120, 240, 480)

/** A to-do: what, and optionally which day and time, how long, at which site, for which ticket. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TodoDialog(app: WireTrackApp, todo: Todo?, presetTicket: Ticket?, presetDay: LocalDate? = null, onDismiss: () -> Unit,
               onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val dk = "todo:${todo?.id ?: presetTicket?.id ?: "new"}"
    val restored = hadDraft("$dk:title", "$dk:note")
    var title by rememberDraft("$dk:title", todo?.title ?: presetTicket?.title ?: "")
    var note by rememberDraft("$dk:note", todo?.note ?: "")
    var day by remember { mutableStateOf(todo?.day?.let { LocalDate.parse(it) } ?: presetDay ?: if (todo == null) LocalDate.now() else null) }
    var start by remember { mutableStateOf(todo?.startTime?.let { LocalTime.parse(it) }) }
    var minutes by remember { mutableStateOf(todo?.durationMin) }
    var site by remember { mutableStateOf(todo?.siteId?.let { Site(it, todo.site ?: "") } ?: presetTicket?.site?.let { Site(it.id, it.name) }) }
    var ticket by remember { mutableStateOf(todo?.ticketId?.let { Ticket(it, todo.ticketNumber ?: "", todo.ticketTitle ?: "") } ?: presetTicket) }
    var done by remember { mutableStateOf(todo?.done ?: false) }
    var pickingSite by remember { mutableStateOf(false) }
    var pickingTicket by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    if (pickingSite) SitePicker(app, onPick = { site = it; pickingSite = false }, onDismiss = { pickingSite = false })
    if (pickingTicket) TicketPickDialog(app, "For which ticket?", onDismiss = { pickingTicket = false }) { t ->
        ticket = t; pickingTicket = false
        if (t?.site != null) site = Site(t.site.id, t.site.name)  // the ticket's site comes along
    }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text(if (todo == null) "Add to-do" else "To-do") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DraftHint(restored) { title = todo?.title ?: presetTicket?.title ?: ""; note = todo?.note ?: ""; Drafts.clear("$dk:title", "$dk:note") }
                Field(title, { title = it }, "What needs doing", supporting = "e.g. Replace breaker 14, collect COC")
                Text("Day and time", style = MaterialTheme.typography.titleSmall)
                DueRow(day, start) { d, t -> day = d; start = t }
                if (day != null) {
                    Text("How long", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(minutes == null, { minutes = null }, { Text("Not set") })
                        DURATIONS.forEach { m -> FilterChip(minutes == m, { minutes = m }, { Text(duration(m)) }) }
                    }
                }
                ListItem(headlineContent = { Text(site?.name ?: "No site") }, supportingContent = { Text("Where (tap to choose)") },
                    modifier = Modifier.clickable { pickingSite = true })
                ListItem(headlineContent = { Text(ticket?.let { "${it.number} ${it.title}" } ?: "No ticket") },
                    supportingContent = { Text("For which ticket (tap to choose)") }, modifier = Modifier.clickable { pickingTicket = true })
                LongTextField(note, { note = it }, label = "Note (optional)", minLines = 2)
                if (todo != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Done", Modifier.weight(1f)); Switch(done, { done = it })
                }
                ErrorBox(error)
                if (todo != null) DeleteButton("Delete") {
                    scope.launch { try { app.api.deleteTodo(todo.id); onDone() } catch (e: Exception) { error = e.friendly() } }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank() && !busy, onClick = {
                busy = true
                scope.launch {
                    try {
                        app.api.saveTodo(todo?.id, buildJsonObject {
                            put("title", title.trim()); put("note", note.trim()); put("done", done)
                            day?.let { put("day", it.toString()) }
                            if (day != null) start?.let { put("start_time", it.toString()) }
                            if (day != null) minutes?.let { put("duration_min", it) }
                            site?.let { put("site_id", it.id) }; ticket?.let { put("ticket_id", it.id) }
                        })
                        Drafts.clear("$dk:title", "$dk:note")
                        app.planAlarms.refresh()
                        onDone()
                    } catch (e: Exception) { error = e.friendly(); busy = false }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// Reminders -----------------------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlanSettingsScreen(app: WireTrackApp, onBack: () -> Unit) {
    val context = LocalContext.current
    val plan by app.looks.plan.collectAsState()
    var pickTime by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    val exact = remember(refresh) { app.planAlarms.exact() }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1500); refresh++ } }  // permission changed in Settings
    fun set(p: PlanSettings) { app.looks.setPlan(p); app.planAlarms.refresh() }
    if (pickTime) {
        val now = plan.morning?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: LocalTime.of(6, 30)
        val state = rememberTimePickerState(now.hour, now.minute, is24Hour = true)
        AlertDialog(properties = keepOpen, onDismissRequest = { pickTime = false }, text = { TimePicker(state) },
            confirmButton = { TextButton(onClick = {
                set(plan.copy(morning = LocalTime.of(state.hour, state.minute).toString())); pickTime = false
            }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("Cancel") } })
    }
    Page("Plan reminders", onBack = onBack) {
        Text("Morning summary", style = MaterialTheme.typography.titleMedium)
        Muted("A notification each morning with everything planned for the day: your to-dos and the tickets due.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(plan.morning?.let { "Every day at $it" } ?: "Off", Modifier.weight(1f))
            Switch(plan.morning != null, { on -> if (on) pickTime = true else set(plan.copy(morning = null)) })
        }
        if (plan.morning != null) OutlinedButton(onClick = { pickTime = true }) { Text("Change the time") }
        HorizontalDivider()
        Text("Before a to-do starts", style = MaterialTheme.typography.titleMedium)
        Muted("For to-dos with a time: a notification this long before they start.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(plan.beforeMinutes == null, { set(plan.copy(beforeMinutes = null)) }, { Text("Off") })
            listOf(5, 10, 15, 30, 60).forEach { m ->
                FilterChip(plan.beforeMinutes == m, { set(plan.copy(beforeMinutes = m)) }, { Text(if (m == 60) "1 hour" else "$m min") })
            }
        }
        if (!exact && (plan.morning != null || plan.beforeMinutes != null)) {
            NoteBox("Android may hold these back a few minutes to save battery. To get them on the minute, allow " +
                "\"Alarms and reminders\" for WireTrack.")
            if (Build.VERSION.SDK_INT >= 31) OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    android.net.Uri.parse("package:" + context.packageName)))
            }) { Text("Allow alarms and reminders") }
        }
        
    }
}

// Ticket summary ------------------------------------------------------------------------------------

/** Where a ticket stands: what's done, what still needs doing, and the facts around it. */
@Composable
fun SummaryDialog(app: WireTrackApp, ticketId: String, onDismiss: () -> Unit) {
    var s by remember { mutableStateOf<TicketSummary?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ticketId) { try { s = app.api.ticketSummary(ticketId) } catch (e: Exception) { error = e.friendly() } }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(s?.let { "Summary of ${it.number}" } ?: "Summary") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ErrorBox(error)
                val x = s ?: return@Column Loading()
                Text(x.title, style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(x.status, x.assignee?.let { "with $it" } ?: if (!x.closed) "nobody has it" else null,
                    if (x.overdue) "overdue" else null).joinToString(" · "),
                    color = if (x.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                if (x.todo.isNotEmpty()) {
                    Text("Still to do", style = MaterialTheme.typography.titleSmall)
                    x.todo.forEach { Text("○  $it") }
                } else if (!x.closed) Text("Nothing open that WireTrack knows of.", color = MaterialTheme.colorScheme.primary)
                if (x.done.isNotEmpty()) {
                    Text("Done", style = MaterialTheme.typography.titleSmall)
                    x.done.forEach { Text("✓  $it") }
                }
                Text("Around it", style = MaterialTheme.typography.titleSmall)
                Muted(listOfNotNull(
                    if (x.timeMinutes > 0) "${duration(x.timeMinutes)} logged" + (x.workedBy.takeIf { it.isNotEmpty() }?.let { " by ${it.joinToString(", ")}" } ?: "") else "No time logged",
                    "${x.notes} note${if (x.notes == 1) "" else "s"}", "${x.photos} photo${if (x.photos == 1) "" else "s"}/video${if (x.photos == 1) "" else "s"}",
                ).joinToString(" · "))
                x.lastNote?.let { n -> Muted("Last note: \"${(n["body"] as? kotlinx.serialization.json.JsonPrimitive)?.content}\"") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}
