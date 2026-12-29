package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.KeyboardDoubleArrowDown
import androidx.compose.material.icons.outlined.KeyboardDoubleArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.TimeEntry

// What every screen shares with the desktop: the dark green bar, the earth wire, statuses, lists and sheets. ----------

private val WireGreen = Color(0xFF2F9E4F)
private val WireYellow = Color(0xFFF2C200)

/** Green and yellow like an earth wire: only there while a timer runs, so it always means the same thing. */
@Composable
fun EarthWire(modifier: Modifier = Modifier) {
    val path = remember { Path() }
    Box(modifier.fillMaxWidth().height(4.dp).background(WireGreen).clipToBounds().drawBehind {
        val band = 14.dp.toPx()
        val lean = 3.dp.toPx()
        path.reset()
        var x = band
        while (x < size.width + lean) {
            path.moveTo(x, 0f); path.lineTo(x + band, 0f); path.lineTo(x + band - lean, size.height); path.lineTo(x - lean, size.height)
            path.close()
            x += band * 2
        }
        drawPath(path, WireYellow)
    })
}

/** The running timer, wherever it was started. */
@Composable
fun runningTimer(): TimeEntry? {
    val app = LocalContext.current.applicationContext as? WireTrackApp ?: return null
    return app.api.running.collectAsState().value
}

/** The bar at the top of every screen, with the earth wire under it while a timer runs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppBar(title: @Composable () -> Unit, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    val shell = LocalShell.current
    Column {
        // Text buttons in the bar are written in the bar's own colour
        MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = shell.content)) {
            TopAppBar(title = title, navigationIcon = {
                if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back") }
            }, actions = actions, colors = TopAppBarDefaults.topAppBarColors(containerColor = shell.container, scrolledContainerColor = shell.container,
                titleContentColor = shell.content, navigationIconContentColor = shell.content, actionIconContentColor = shell.content))
        }
        if (runningTimer() != null) EarthWire()
    }
}

/** The timer that's running, above the tabs: what it's for, how long, and Stop. */
@Composable
fun TimerBar(running: TimeEntry, onOpen: () -> Unit, onStop: () -> Unit) {
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onOpen).padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(clock(elapsed(running)), style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
            Text(running.ticketTitle ?: running.site ?: "No ticket", Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onStop) { Text("Stop", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold) }
        }
    }
}

/** Seconds since the timer started, ticking. */
@Composable
fun elapsed(running: TimeEntry): Long {
    val start = remember(running.startedAt) { local(running.startedAt).toInstant().toEpochMilli() }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running.id) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) } }
    return ((now - start) / 1000).coerceAtLeast(0)
}

/** The tabs at the bottom: same words, pictures and order as on the left of the desktop. */
@Composable
fun <T> TabBar(tabs: List<T>, chosen: T, label: (T) -> String, icon: (T) -> ImageVector, onPick: (T) -> Unit) {
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().navigationBarsPadding()) {
            tabs.forEach { t ->
                val on = t == chosen
                val color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                Column(Modifier.weight(1f).selectable(on, role = Role.Tab) { onPick(t) }.height(60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.width(40.dp).height(3.dp).background(if (on) color else Color.Transparent))
                    Spacer(Modifier.height(7.dp))
                    Icon(icon(t), null, Modifier.size(24.dp), tint = color)
                    Text(label(t), Modifier.padding(top = 2.dp), color = color, maxLines = 1, style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (on) FontWeight.SemiBold else null)
                }
            }
        }
    }
}

/** The things done most on a page, along the bottom where the thumb is. */
@Composable
fun ActionBar(content: @Composable RowScope.() -> Unit) {
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().navigationBarsPadding(), content = content)
    }
}

@Composable
fun RowScope.BarAction(label: String, icon: ImageVector, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit) {
    Column(Modifier.weight(1f).clickable(role = Role.Button, onClick = onClick).height(60.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Icon(icon, null, Modifier.size(24.dp), tint = tint)
        Text(label, Modifier.padding(top = 2.dp), color = tint, maxLines = 1, style = MaterialTheme.typography.labelMedium)
    }
}

/** One thing in a "More" sheet. */
class Act(val label: String, val icon: ImageVector, val danger: Boolean = false, val onClick: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String?, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = MaterialTheme.shapes.large.copy(bottomStart = androidx.compose.foundation.shape.CornerSize(0.dp),
            bottomEnd = androidx.compose.foundation.shape.CornerSize(0.dp)),
        containerColor = MaterialTheme.colorScheme.surface) {
        CompositionLocalProvider(LocalRowInset provides 16.dp) {
            title?.let { Text(it, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge) }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp), content = content)
        }
    }
}

@Composable
fun ActSheet(title: String?, acts: List<Act>, onDismiss: () -> Unit) = Sheet(title, onDismiss) {
    acts.forEach { a ->
        val color = if (a.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        Row(Modifier.fillMaxWidth().clickable { onDismiss(); a.onClick() }.heightIn(min = 52.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(a.icon, null, Modifier.padding(end = 16.dp), tint = if (a.danger) color else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(a.label, color = color)
        }
    }
}

/** A status or a queue: its own colour as a dot, and its name in plain text. */
@Composable
fun Dot(color: Color, modifier: Modifier = Modifier) = Box(modifier.size(10.dp).background(color, CircleShape))

@Composable
fun StatusPill(text: String, closed: Boolean = false, color: Color? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Dot(color ?: if (closed) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary)
        Text(text, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
}

/** Only when it isn't normal: chevrons up for high and urgent (red), down for low. */
@Composable
fun PriorityMark(priority: String, words: Boolean = false, modifier: Modifier = Modifier) {
    if (priority == "normal") return
    val name = priority.replaceFirstChar { it.uppercase() }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(if (priority == "low") Icons.Outlined.KeyboardDoubleArrowDown else Icons.Outlined.KeyboardDoubleArrowUp,
            if (words) null else "$name priority", Modifier.size(18.dp), tint = priorityColor(priority))
        if (words) Text(name, Modifier.padding(start = 2.dp), color = priorityColor(priority), style = MaterialTheme.typography.bodyMedium)
    }
}

/** A fact about something, and what it leads to: "Site  Smith House  >". */
@Composable
fun FactRow(label: String, value: String, icon: ImageVector? = null, tint: Color? = null, muted: Boolean = false, onClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.padding(end = 12.dp).size(20.dp), tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant)
            Text(label, Modifier.width(104.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Text(value, Modifier.weight(1f), color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            if (onClick != null) Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider()
    }
}

/** Nothing to show: what that means, and what to do about it. */
@Composable
fun Empty(title: String, hint: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        hint?.let { Text(it, Modifier.padding(top = 4.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

// Lists and filters: the same on Tickets and Inventory ----------------------------------------------------------------

/** The name of the list you're looking at, in the bar; tap it for the other lists. */
@Composable
fun ListTitle(name: String, onClick: () -> Unit) {
    Row(Modifier.clickable(onClickLabel = "Other lists", role = Role.Button, onClick = onClick).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(Icons.Outlined.ArrowDropDown, null)
    }
}

/** A list to go to: its count, a queue's colour, and Remove for the ones people saved themselves. */
class ListChoice(val name: String, val filters: Map<String, String>, val count: Int? = null, val color: Color? = null, val group: String? = null,
                 val onRemove: (() -> Unit)? = null)

@Composable
fun ListsSheet(title: String, lists: List<ListChoice>, current: Map<String, String>, onDismiss: () -> Unit, onPick: (Map<String, String>) -> Unit) =
    Sheet(title, onDismiss) {
        lists.forEachIndexed { i, l ->
            if (l.group != null && lists.getOrNull(i - 1)?.group != l.group) Text(l.group, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val on = l.filters == current
            Row(Modifier.fillMaxWidth().background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                .selectable(on, role = Role.RadioButton) { onPick(l.filters); onDismiss() }.heightIn(min = 52.dp).padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                l.color?.let { Dot(it, Modifier.padding(end = 0.dp)); Spacer(Modifier.width(12.dp)) }
                Text(l.name, Modifier.weight(1f), fontWeight = if (on) FontWeight.SemiBold else null)
                l.count?.let { Text("$it", Modifier.padding(end = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                l.onRemove?.let { TextButton(onClick = it) { Text("Remove") } }
            }
        }
    }

/** Under the bar: what's shown, and Filter. */
@Composable
fun FilterLine(summary: String, active: Int, onFilter: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(summary, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = onFilter) {
            Icon(Icons.Outlined.FilterList, null, Modifier.padding(end = 6.dp).size(20.dp))
            Text(if (active > 0) "Filter ($active)" else "Filter")
        }
    }
    HorizontalDivider()
}

/** One thing to filter on. [none] is what "not filtered" is called; [multi]: several at once; [typed]: written instead of picked. */
class FilterField(val key: String, val label: String, val options: List<Pair<String, String>> = emptyList(), val none: String = "Any",
                  val multi: Boolean = false, val typed: String? = null) {
    fun text(value: String?): String? = when {
        value.isNullOrBlank() -> null
        typed != null -> value
        else -> value.split(",").joinToString(", ") { v -> options.firstOrNull { it.first == v }?.second ?: "…" }
    }
}

/** Filters as one sheet: a row for each, tap it to choose. The list behind changes straight away. */
@Composable
fun FilterSheet(fields: List<FilterField>, values: Map<String, String>, onChange: (Map<String, String>) -> Unit, onDismiss: () -> Unit,
                onSave: ((String) -> Unit)? = null) {
    var open by remember { mutableStateOf<FilterField?>(null) }
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var find by remember { mutableStateOf("") }
    fun set(key: String, value: String?) = onChange(if (value.isNullOrBlank()) values - key else values + (key to value))
    if (naming) AlertDialog(properties = keepOpen, onDismissRequest = { naming = false }, title = { Text("Save this view") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(name, { name = it }, "Name, e.g. Urgent this week")
            Muted("It's kept on your account, so it's there on the desktop too.")
        }
    }, confirmButton = { MainButton(enabled = name.isNotBlank(), onClick = { naming = false; onSave?.invoke(name.trim()); onDismiss() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } })
    Sheet(null, onDismiss) {
        val f = open
        if (f == null) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Filter", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (values.isNotEmpty()) TextButton(onClick = { onChange(emptyMap()) }) { Text("Clear") }
            }
            fields.forEach { x ->
                val now = x.text(values[x.key])
                ListItem(headlineContent = { Text(x.label) }, trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(now ?: x.none, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (now != null) FontWeight.SemiBold else null,
                            color = if (now != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }, modifier = Modifier.clickable { find = ""; open = x })
            }
            if (onSave != null) TextButton(onClick = { naming = true }, modifier = Modifier.padding(start = 4.dp, top = 4.dp)) { Text("Save this view") }
        } else {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { open = null }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "All filters") }
                Text(f.label, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                if (f.multi || f.typed != null) TextButton(onClick = { open = null }) { Text("Done") }
            }
            if (f.typed != null) {
                OutlinedTextField(values[f.key] ?: "", { set(f.key, it) }, placeholder = { Text(f.typed) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(16.dp))
                return@Sheet
            }
            if (f.options.size > 12) OutlinedTextField(find, { find = it }, placeholder = { Text("Find") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
            val picked = values[f.key]?.split(",")?.toSet().orEmpty()
            val rows = listOf<Pair<String?, String>>(null to f.none) + f.options.filter { it.second.contains(find.trim(), ignoreCase = true) }
            rows.forEach { (value, label) ->
                val on = if (value == null) picked.isEmpty() else value in picked
                Row(Modifier.fillMaxWidth().selectable(on, role = if (f.multi) Role.Checkbox else Role.RadioButton) {
                    when {
                        value == null -> { set(f.key, null); open = null }
                        f.multi -> set(f.key, (if (on) picked - value else picked + value).sorted().joinToString(","))
                        else -> { set(f.key, value); open = null }
                    }
                }.heightIn(min = 52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), fontWeight = if (on) FontWeight.SemiBold else null)
                    if (on) Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/** The person's initials, as on the desktop. */
@Composable
fun Avatar(name: String) {
    val shell = LocalShell.current
    val letters = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.let { w -> listOfNotNull(w.firstOrNull(), w.drop(1).lastOrNull()) }
        .joinToString("") { it.take(1).uppercase() }
    Box(Modifier.size(32.dp).background(shell.content.copy(alpha = 0.18f), CircleShape).semantics { contentDescription = "Your account" },
        contentAlignment = Alignment.Center) {
        Text(letters.ifBlank { "?" }, color = shell.content, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}

/** One choice in a sheet. */
@Composable
fun PickRow(content: @Composable RowScope.() -> Unit, chosen: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(chosen, enabled = enabled, role = Role.RadioButton, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { content() }
        if (chosen) Icon(Icons.Outlined.Check, "Current", tint = MaterialTheme.colorScheme.primary)
    }
}

/** The one button that finishes a form: at the bottom, above the keyboard. */
@Composable
fun SaveBar(text: String, busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        BigButton(text, onClick, busy = busy, enabled = enabled, modifier = Modifier.navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

/** Two ways of looking at the same tab, e.g. List and Map. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewTabs(names: List<String>, chosen: Int, onPick: (Int) -> Unit) = SecondaryTabRow(selectedTabIndex = chosen, containerColor = MaterialTheme.colorScheme.surface) {
    names.forEachIndexed { i, n -> Tab(chosen == i, { onPick(i) }, text = { Text(n) }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant) }
}
