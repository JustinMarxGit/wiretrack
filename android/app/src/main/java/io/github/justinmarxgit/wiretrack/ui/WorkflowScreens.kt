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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.NamedRef
import io.github.justinmarxgit.wiretrack.data.Person
import io.github.justinmarxgit.wiretrack.data.QueueInfo
import io.github.justinmarxgit.wiretrack.data.QueueRef
import io.github.justinmarxgit.wiretrack.data.StatusDef
import io.github.justinmarxgit.wiretrack.data.StatusLimits
import io.github.justinmarxgit.wiretrack.data.Ticket
import io.github.justinmarxgit.wiretrack.data.WorkflowResponse
import io.github.justinmarxgit.wiretrack.data.WorkflowRule
import io.github.justinmarxgit.wiretrack.data.WorkflowSettings
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch

/** "#1565C0" as a colour, grey if it isn't one. */
internal fun hexColor(hex: String) = runCatching { androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(hex)) }
    .getOrDefault(androidx.compose.ui.graphics.Color.Gray)

private val QUEUE_SWATCHES = listOf("#1565C0", "#2E7D32", "#E8A10F", "#8E244D", "#6A1B9A", "#00838F", "#D84315", "#6B6A64")

private val NEED_WORDS = mapOf("note" to "A note", "photo" to "A photo", "time" to "Time logged", "part" to "A part",
    "assignee" to "Someone assigned", "site" to "A site")

// On a ticket -------------------------------------------------------------------------------------------

/**
 * Why this person can't set a ticket to this status, or null if they can. Only what the phone knows (the next statuses
 * allowed, who may set it); the server checks everything again.
 */
fun statusBlocked(t: Ticket, st: StatusDef, myRoleId: String?): String? {
    val meta = MetaCache.meta ?: return null
    val wf = meta.workflow
    if (wf.bypass || st.key == t.status) return null
    val next = wf.statuses[t.status]?.next.orEmpty()
    if (next.isNotEmpty() && st.key !in next) return "Not from ${MetaCache.label(t.status)}"
    val lim = wf.statuses[st.key] ?: return null
    if (lim.roles.isEmpty() && lim.queues.isEmpty()) return null
    val mine = meta.queues.filter { it.mine }.map { it.id }
    if (myRoleId in lim.roles || lim.queues.any { it in mine }) return null
    val names = meta.queues.filter { it.id in lim.queues }.map { it.name }
    return if (names.isNotEmpty()) "Only " + names.joinToString(" or ") else "Not for your role"
}

/** What a status needs before a ticket can be set to it (empty when nothing, or for admins past the limits). */
fun statusNeeds(st: StatusDef): List<String> {
    val wf = MetaCache.meta?.workflow ?: return emptyList()
    return if (wf.bypass) emptyList() else wf.statuses[st.key]?.requires.orEmpty()
}

/** Moving to a status that asks for something: the note it needs, and a reminder of anything else. */
@Composable
fun StatusChangeDialog(t: Ticket, st: StatusDef, needs: List<String>, onDismiss: () -> Unit, onConfirm: (String?) -> Unit) {
    var note by remember { mutableStateOf("") }
    val wantsNote = "note" in needs
    val others = needs.filter { it != "note" }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text("Set to ${st.label}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (others.isNotEmpty()) {
                    Text("${st.label} needs:", style = MaterialTheme.typography.titleSmall)
                    others.forEach { n ->
                        val have = when (n) {
                            "photo" -> t.mediaList.any { it.kind == "photo" }
                            "assignee" -> t.assignee != null
                            "site" -> t.site != null
                            else -> null
                        }
                        Text((if (have == true) "✓ " else "• ") + (NEED_WORDS[n] ?: n),
                            color = if (have == false) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    }
                }
                if (wantsNote) LongTextField(note, { note = it }, label = "What was done", minLines = 3)
            }
        },
        confirmButton = {
            TextButton(enabled = !wantsNote || note.isNotBlank(), onClick = { onConfirm(note.trim().ifBlank { null }) }) {
                Text("Set to ${st.label}")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** The ticket's queue: take it, move it to another queue, or take it out. */
@Composable
fun QueueDialog(t: Ticket, myId: String?, onDismiss: () -> Unit, onChange: (kotlinx.serialization.json.JsonObject) -> Unit) {
    val queues = MetaCache.meta?.queues.orEmpty()
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss,
        title = { Text(t.queue?.let { "In ${it.name}" } ?: "Put in a queue") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                if (t.queue != null && myId != null && t.assignee?.id != myId) ListItem(
                    headlineContent = { Text("Take it") }, supportingContent = { Text("Assign it to me") },
                    modifier = Modifier.clickable { onChange(kotlinx.serialization.json.buildJsonObject {
                        put("assignee_id", kotlinx.serialization.json.JsonPrimitive(myId)) }) })
                queues.filter { it.id != t.queue?.id }.forEach { q ->
                    ListItem(headlineContent = { Text((if (t.queue != null) "Move to " else "") + q.name) },
                        leadingContent = { QueueDot(q.color) },
                        modifier = Modifier.clickable { onChange(kotlinx.serialization.json.buildJsonObject {
                            put("queue_id", kotlinx.serialization.json.JsonPrimitive(q.id)) }) })
                }
                if (t.queue != null) ListItem(headlineContent = { Text("Out of the queue") },
                    modifier = Modifier.clickable { onChange(kotlinx.serialization.json.buildJsonObject {
                        put("clear_queue", kotlinx.serialization.json.JsonPrimitive(true)) }) })
                if (queues.isEmpty()) Muted("There are no queues yet. Admins make them under More → Queues.")
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
fun QueueDot(hex: String) {
    Box(Modifier.size(12.dp).background(hexColor(hex), CircleShape))
}

// Queues (admins) ------------------------------------------------------------------------------------------

/** Team queues: who's in each, how many tickets wait there. Tickets get there by the workflow's rules or by hand. */
@Composable
fun QueuesScreen(app: WireTrackApp, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var queues by remember { mutableStateOf<List<QueueInfo>?>(null) }
    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    var editing by remember { mutableStateOf<QueueInfo?>(null) }
    var adding by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(reload) {
        try { queues = app.api.queues(); people = People.get(app); error = null } catch (e: Exception) { error = e.friendly() }
        MetaCache.refresh(app)
    }
    if (adding || editing != null) QueueEditDialog(app, editing, people, onDismiss = { adding = false; editing = null }) {
        adding = false; editing = null; reload++
    }
    Page("Queues", onBack = onBack, actions = {
        IconButton(onClick = { adding = true }) { Icon(Icons.Outlined.Add, "Add a queue") }
    }) {
        Muted("A queue is where tickets wait for a team, like Accounts to invoice and close. Its members see the " +
            "tickets in it (even ones they couldn't see otherwise), are told when one arrives, and can take it. " +
            "Tickets get there by the workflow's rules (More → Workflow) or from a ticket's ⋮ menu.")
        ErrorBox(error)
        val list = queues ?: return@Page Loading()
        if (list.isEmpty()) Muted("No queues yet. Tap + to make one.")
        list.forEach { q ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium,
                onClick = { editing = q }) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    QueueDot(q.color)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(q.name, style = MaterialTheme.typography.titleMedium)
                        Muted(q.members.joinToString(", ") { it.name }.ifBlank { "Nobody in it yet" })
                    }
                    Text("${q.waiting} waiting", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueueEditDialog(app: WireTrackApp, q: QueueInfo?, people: List<Person>, onDismiss: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(q?.name ?: "") }
    var about by remember { mutableStateOf(q?.description ?: "") }
    var color by remember { mutableStateOf(q?.color ?: QUEUE_SWATCHES[0]) }
    var members by remember { mutableStateOf(q?.members?.map { it.id }?.toSet() ?: emptySet()) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text(if (q == null) "New queue" else "Edit ${q.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(name, { name = it }, "Name", supporting = "e.g. Accounts, Office, Stores")
                Field(about, { about = it }, "What it's for (optional)")
                Text("Colour", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QUEUE_SWATCHES.forEach { c ->
                        Box(Modifier.size(32.dp).background(hexColor(c), CircleShape).clickable { color = c },
                            contentAlignment = Alignment.Center) {
                            if (c.equals(color, true)) Text("✓", color = androidx.compose.ui.graphics.Color.White)
                        }
                    }
                }
                Text("Who's in it", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    people.forEach { p ->
                        FilterChip(p.id in members, { members = if (p.id in members) members - p.id else members + p.id },
                            { Text(p.name) })
                    }
                }
                if (q != null) TextButton(onClick = {
                    if (!confirmDelete) { confirmDelete = true; return@TextButton }
                    scope.launch { try { app.api.deleteQueue(q.id); onDone() } catch (e: Exception) { error = e.friendly() } }
                }) {
                    Text(if (confirmDelete) "Yes, delete it (${q.waiting} tickets leave it)" else "Delete this queue",
                        color = MaterialTheme.colorScheme.error)
                }
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                scope.launch {
                    try { app.api.saveQueue(q?.id, name.trim(), about.trim(), color, members.toList()); onDone() }
                    catch (e: Exception) { error = e.friendly() }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// Workflow (admins) ------------------------------------------------------------------------------------------

/**
 * How tickets move, set up to fit the team: rules that act by themselves when a ticket changes status (put it in a
 * queue, assign it, tag it), and limits per status (who can set it, what can come next, what's needed first).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkflowScreen(app: WireTrackApp, open: (Sub) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<WorkflowResponse?>(null) }
    var queues by remember { mutableStateOf<List<QueueRef>>(emptyList()) }
    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    var sites by remember { mutableStateOf<List<io.github.justinmarxgit.wiretrack.data.Site>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var editingRule by remember { mutableStateOf<Int?>(null) }  // index, -1 for a new one
    var editingStatus by remember { mutableStateOf<StatusDef?>(null) }
    LaunchedEffect(Unit) {
        try {
            MetaCache.refresh(app)
            data = app.api.workflow(); queues = MetaCache.meta?.queues.orEmpty(); people = People.get(app)
            sites = runCatching { app.api.sites() }.getOrDefault(emptyList())
        } catch (e: Exception) { error = e.friendly() }
    }
    val statuses = MetaCache.meta?.statuses.orEmpty()
    fun save(w: WorkflowSettings) {
        scope.launch {
            try { data = app.api.saveWorkflow(w); error = null; MetaCache.refresh(app) } catch (e: Exception) { error = e.friendly() }
        }
    }
    val d = data
    if (d != null) {
        editingRule?.let { i ->
            RuleDialog(d.workflow.rules.getOrNull(i) ?: WorkflowRule(to = statuses.firstOrNull { it.closed }?.key),
                statuses, queues, people, sites, isNew = i < 0, onDismiss = { editingRule = null },
                onDelete = { editingRule = null; save(d.workflow.copy(rules = d.workflow.rules.filterIndexed { j, _ -> j != i })) }) { r ->
                editingRule = null
                save(d.workflow.copy(rules = if (i < 0) d.workflow.rules + r else d.workflow.rules.mapIndexed { j, x -> if (j == i) r else x }))
            }
        }
        editingStatus?.let { st ->
            LimitsDialog(st, d.workflow.statuses[st.key] ?: StatusLimits(), statuses, queues, d.roles,
                onDismiss = { editingStatus = null }) { lim ->
                editingStatus = null
                save(d.workflow.copy(statuses = d.workflow.statuses + (st.key to lim)))
            }
        }
    }

    Page("Workflow", onBack = onBack) {
        Muted("Make tickets move the way your team works. Nothing here is required: leave it empty and tickets move freely.")
        ErrorBox(error)
        if (d == null) return@Page Loading()
        val label = { k: String -> statuses.firstOrNull { it.key == k }?.label ?: k }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Rules", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { editingRule = -1 }) { Text("+ Add a rule") }
        }
        Muted("These happen by themselves: when a ticket is set to a status (Done → put it in Accounts to invoice and " +
            "close), when a new ticket comes in (\"invoice\" in the title → Office), or when one has waited too long " +
            "(Waiting for parts for 3 days → tell Stores).")
        if (queues.isEmpty()) TextButton(onClick = { open(Sub.Queues) }) { Text("Make a queue first (More → Queues)") }
        if (d.workflow.rules.isEmpty()) Muted("No rules yet.")
        d.workflow.rules.forEachIndexed { i, r ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium,
                onClick = { editingRule = i }) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(r.name, style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically) {
                            when (r.`when`) {
                                "created" -> Text("When a new ticket comes in", style = MaterialTheme.typography.bodyMedium)
                                "waiting" -> {
                                    Text("When a ticket has been", style = MaterialTheme.typography.bodyMedium)
                                    r.to?.let { StatusPill(label(it), color = statusColor(it)) }
                                    Text("for ${hoursText(r.hours)}", style = MaterialTheme.typography.bodyMedium)
                                }
                                else -> {
                                    Text("When", style = MaterialTheme.typography.bodyMedium)
                                    if (r.from.isNotEmpty()) {
                                        r.from.forEach { StatusPill(label(it), color = statusColor(it)) }
                                        Text("→", style = MaterialTheme.typography.bodyMedium)
                                    }
                                    r.to?.let { StatusPill(label(it), color = statusColor(it)) }
                                }
                            }
                        }
                        Muted(ruleSummary(r, queues, people))
                    }
                    Switch(r.on, { on -> save(d.workflow.copy(rules = d.workflow.rules.mapIndexed { j, x -> if (j == i) x.copy(on = on) else x })) })
                }
            }
        }

        HorizontalDivider()
        Text("Limits per status", style = MaterialTheme.typography.titleMedium)
        Muted("Who can set each status, which statuses can come after it, and what a ticket needs first.")
        statuses.forEach { st ->
            val lim = d.workflow.statuses[st.key] ?: StatusLimits()
            val bits = buildList {
                if (lim.roles.isNotEmpty() || lim.queues.isNotEmpty()) add("Only " + (d.roles.filter { it.id in lim.roles }.map { it.name } +
                    queues.filter { it.id in lim.queues }.map { it.name }).joinToString(" or "))
                if (lim.next.isNotEmpty()) add("Then: " + lim.next.joinToString(", ") { label(it) })
                if (lim.requires.isNotEmpty()) add("Needs " + lim.requires.joinToString(", ") { (NEED_WORDS[it] ?: it).lowercase() })
            }
            ListItem(headlineContent = { StatusPill(st.label, closed = st.closed, color = statusColor(st.key)) },
                supportingContent = { Text(bits.joinToString(" · ").ifBlank { "Anyone, any time" }) },
                modifier = Modifier.clickable { editingStatus = st })
        }

        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Admins can always move tickets", style = MaterialTheme.typography.titleSmall)
                Muted("Admins (who manage settings) go past the limits, to fix mistakes. Rules still run.")
            }
            Switch(d.workflow.adminsBypass, { save(d.workflow.copy(adminsBypass = it)) })
        }
    }
}

private fun hoursText(h: Double?): String {
    val v = h ?: return "a while"
    return if (v >= 24 && v % 24 == 0.0) "${(v / 24).toInt()} day${if (v == 24.0) "" else "s"}" else "${v.toInt()} hour${if (v == 1.0) "" else "s"}"
}

private fun ruleSummary(r: WorkflowRule, queues: List<QueueRef>, people: List<Person>): String = buildList {
    val only = buildList {
        if (r.titleWords.isNotEmpty()) add("title has " + r.titleWords.joinToString(" or ") { "\"$it\"" })
        if (r.tags.isNotEmpty()) add("tagged " + r.tags.joinToString(" or ") { "#$it" })
        if (r.priorities.isNotEmpty()) add(r.priorities.joinToString(" or ") + " priority")
        if (r.siteId != null) add("at one site")
    }
    if (only.isNotEmpty()) add("if " + only.joinToString(", "))
    r.status?.let { add("set it to ${MetaCache.label(it)}") }
    when (r.queue) {
        null, "" -> {}
        "none" -> add("take it out of its queue")
        else -> add("put it in " + (queues.firstOrNull { it.id == r.queue }?.name ?: "a queue") + if (r.notify) " (and tell them)" else "")
    }
    when (r.assign) {
        "keep" -> {}
        "clear" -> add("unassign it")
        "creator" -> add("assign it to who opened it")
        else -> add("assign it to " + (people.firstOrNull { it.id == r.assign }?.name ?: "someone"))
    }
    r.priority?.let { add("priority $it") }
    if (r.addTags.isNotEmpty()) add("tag " + r.addTags.joinToString(" ") { "#$it" })
    if (r.removeTags.isNotEmpty()) add("untag " + r.removeTags.joinToString(" ") { "#$it" })
    if (r.notifyAssignee) add("tell whoever has it")
}.joinToString(", ").replaceFirstChar { it.uppercase() }.ifBlank { "Does nothing yet" }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleDialog(rule: WorkflowRule, statuses: List<StatusDef>, queues: List<QueueRef>, people: List<Person>,
                       sites: List<io.github.justinmarxgit.wiretrack.data.Site>, isNew: Boolean,
                       onDismiss: () -> Unit, onDelete: () -> Unit, onSave: (WorkflowRule) -> Unit) {
    var r by remember { mutableStateOf(rule) }
    var addTags by remember { mutableStateOf(rule.addTags.joinToString(" ") { "#$it" }) }
    var removeTags by remember { mutableStateOf(rule.removeTags.joinToString(" ") { "#$it" }) }
    var words by remember { mutableStateOf(rule.titleWords.joinToString(", ")) }
    var hasTags by remember { mutableStateOf(rule.tags.joinToString(" ") { "#$it" }) }
    var hours by remember { mutableStateOf(rule.hours?.let { if (it % 24 == 0.0) (it / 24).toInt().toString() else it.toInt().toString() } ?: "3") }
    var inDays by remember { mutableStateOf(rule.hours?.let { it % 24 == 0.0 } ?: true) }
    fun tags(s: String) = s.split(' ', ',').map { it.trim().trimStart('#') }.filter { it.isNotBlank() }
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text(if (isNew) "New rule" else "Edit rule") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(r.name, { r = r.copy(name = it) }, "Name", supporting = "e.g. Invoice finished jobs")
                Text("When", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(r.`when` == "status", { r = r.copy(`when` = "status") }, { Text("It's set to a status") })
                    FilterChip(r.`when` == "created", { r = r.copy(`when` = "created") }, { Text("A new ticket comes in") })
                    FilterChip(r.`when` == "waiting", { r = r.copy(`when` = "waiting") }, { Text("It waits too long") })
                }
                if (r.`when` != "created") {
                    Text(if (r.`when` == "waiting") "Waiting in" else "Set to", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        statuses.forEach { st -> FilterChip(r.to == st.key, { r = r.copy(to = st.key) }, { Text(st.label) }) }
                    }
                }
                if (r.`when` == "waiting") Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("For")
                    androidx.compose.material3.OutlinedTextField(hours, { hours = it.filter(Char::isDigit).take(4) }, singleLine = true,
                        modifier = Modifier.width(90.dp),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
                    FilterChip(inDays, { inDays = true }, { Text("days") })
                    FilterChip(!inDays, { inDays = false }, { Text("hours") })
                }
                if (r.`when` == "status") {
                    Text("Coming from", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(r.from.isEmpty(), { r = r.copy(from = emptyList()) }, { Text("Any status") })
                        statuses.filter { it.key != r.to }.forEach { st ->
                            FilterChip(st.key in r.from, {
                                r = r.copy(from = if (st.key in r.from) r.from - st.key else r.from + st.key)
                            }, { Text(st.label) })
                        }
                    }
                }
                HorizontalDivider()
                Text("Only for tickets that (optional)", style = MaterialTheme.typography.titleSmall)
                Field(words, { words = it }, "Have one of these words in the title", supporting = "e.g. invoice, quote")
                Field(hasTags, { hasTags = it }, "Have one of these tags", supporting = "e.g. #solar")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("low", "normal", "high", "urgent").forEach { p ->
                        FilterChip(p in r.priorities, {
                            r = r.copy(priorities = if (p in r.priorities) r.priorities - p else r.priorities + p)
                        }, { Text(p.replaceFirstChar { it.uppercase() } + " priority") })
                    }
                }
                if (sites.isNotEmpty()) {
                    Text("At", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(r.siteId == null, { r = r.copy(siteId = null) }, { Text("Any site") })
                        sites.forEach { st -> FilterChip(r.siteId == st.id, { r = r.copy(siteId = st.id) }, { Text(st.name) }) }
                    }
                }
                HorizontalDivider()
                Text("Then", style = MaterialTheme.typography.titleSmall)
                if (r.`when` != "status") {
                    Text("Set the status to", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(r.status == null, { r = r.copy(status = null) }, { Text("Leave it") })
                        statuses.forEach { st -> FilterChip(r.status == st.key, { r = r.copy(status = st.key) }, { Text(st.label) }) }
                    }
                }
                Text("Queue", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(r.queue.isNullOrBlank(), { r = r.copy(queue = null) }, { Text("Leave it") })
                    queues.forEach { q -> FilterChip(r.queue == q.id, { r = r.copy(queue = q.id) }, { Text(q.name) },
                        leadingIcon = { QueueDot(q.color) }) }
                    FilterChip(r.queue == "none", { r = r.copy(queue = "none") }, { Text("Out of its queue") })
                }
                if (!r.queue.isNullOrBlank() && r.queue != "none") Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tell the queue's members", Modifier.weight(1f)); Switch(r.notify, { r = r.copy(notify = it) })
                }
                Text("Assign it to", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(r.assign == "keep", { r = r.copy(assign = "keep") }, { Text("Leave it") })
                    FilterChip(r.assign == "clear", { r = r.copy(assign = "clear") }, { Text("Nobody (the queue picks)") })
                    FilterChip(r.assign == "creator", { r = r.copy(assign = "creator") }, { Text("Who opened it") })
                    people.forEach { p -> FilterChip(r.assign == p.id, { r = r.copy(assign = p.id) }, { Text(p.name) }) }
                }
                Text("Priority", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(r.priority == null, { r = r.copy(priority = null) }, { Text("Leave it") })
                    listOf("low", "normal", "high", "urgent").forEach { p ->
                        FilterChip(r.priority == p, { r = r.copy(priority = p) }, { Text(p.replaceFirstChar { it.uppercase() }) })
                    }
                }
                Field(addTags, { addTags = it }, "Add tags", supporting = "e.g. #invoice")
                Field(removeTags, { removeTags = it }, "Remove tags")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tell whoever has the ticket", Modifier.weight(1f)); Switch(r.notifyAssignee, { r = r.copy(notifyAssignee = it) })
                }
                if (r.notifyAssignee) Field(r.message, { r = r.copy(message = it) }, "Message (optional)", supporting = "e.g. Parts still not here?")
                if (!isNew) TextButton(onClick = onDelete) { Text("Delete this rule", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val n = hours.toIntOrNull()
            TextButton(enabled = r.name.isNotBlank() && (r.`when` == "created" || !r.to.isNullOrBlank()) &&
                (r.`when` != "waiting" || (n != null && n > 0)), onClick = {
                onSave(r.copy(name = r.name.trim(), from = if (r.`when` == "status") r.from.filter { it != r.to } else emptyList(),
                    to = if (r.`when` == "created") null else r.to,
                    hours = if (r.`when` == "waiting") (n ?: 1) * (if (inDays) 24.0 else 1.0) else null,
                    status = if (r.`when` == "status") null else r.status,
                    titleWords = words.split(',').map { it.trim() }.filter { it.isNotBlank() },
                    tags = tags(hasTags), addTags = tags(addTags), removeTags = tags(removeTags)))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LimitsDialog(st: StatusDef, limits: StatusLimits, statuses: List<StatusDef>, queues: List<QueueRef>,
                         roles: List<NamedRef>, onDismiss: () -> Unit, onSave: (StatusLimits) -> Unit) {
    var l by remember { mutableStateOf(limits) }
    fun <T> List<T>.toggle(x: T) = if (x in this) this - x else this + x
    AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text(st.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Who can set a ticket to ${st.label}", style = MaterialTheme.typography.titleSmall)
                Muted("Nothing picked: anyone who can change tickets.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    roles.forEach { r -> FilterChip(r.id in l.roles, { l = l.copy(roles = l.roles.toggle(r.id)) }, { Text(r.name) }) }
                    queues.forEach { q -> FilterChip(q.id in l.queues, { l = l.copy(queues = l.queues.toggle(q.id)) },
                        { Text(q.name) }, leadingIcon = { QueueDot(q.color) }) }
                }
                Text("From ${st.label}, a ticket can go to", style = MaterialTheme.typography.titleSmall)
                Muted("Nothing picked: any status.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    statuses.filter { it.key != st.key }.forEach { o ->
                        FilterChip(o.key in l.next, { l = l.copy(next = l.next.toggle(o.key)) }, { Text(o.label) })
                    }
                }
                Text("Before ${st.label}, the ticket needs", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NEED_WORDS.forEach { (k, words) ->
                        FilterChip(k in l.requires, { l = l.copy(requires = l.requires.toggle(k)) },
                            { Text(if (k == "note") "A note written then" else words) })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(l) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
