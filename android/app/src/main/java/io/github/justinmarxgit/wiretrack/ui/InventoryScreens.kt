package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Tab
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.SettingsApplications
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Assignment
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Drafts
import io.github.justinmarxgit.wiretrack.data.hadDraft
import io.github.justinmarxgit.wiretrack.data.rememberDraft
import io.github.justinmarxgit.wiretrack.data.InvMeta
import io.github.justinmarxgit.wiretrack.data.Item
import io.github.justinmarxgit.wiretrack.data.ItemConfig
import io.github.justinmarxgit.wiretrack.data.Site
import io.github.justinmarxgit.wiretrack.data.Ticket
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Inventory pickers, loaded once and refreshed when something is added. */
object InvCache {
    var meta: InvMeta? = null
    suspend fun get(app: WireTrackApp, fresh: Boolean = false): InvMeta =
        (if (fresh) null else meta) ?: app.api.inventoryMeta().also { meta = it }
}

@Composable
fun ItemStatusPill(meta: InvMeta?, status: String) {
    val done = status in setOf("installed", "removed", "returned")
    val bad = status == "faulty"
    Surface(
        color = when {
            bad -> MaterialTheme.colorScheme.errorContainer
            done -> MaterialTheme.colorScheme.surfaceVariant
            else -> MaterialTheme.colorScheme.primaryContainer
        },
        shape = MaterialTheme.shapes.small,
    ) {
        Text(meta?.statusLabel(status) ?: status, Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium)
    }
}

// The Inventory tab ---------------------------------------------------------------------------------

private enum class Quick(val label: String, val status: String?, val low: Boolean = false) {
    All("All", null), Stock("In stock", "in_stock"), Allocated("On tickets", "allocated"),
    Installed("Installed", "installed"), Low("Low stock", null, true), Faulty("Faulty", "faulty"),
}

/** Extra filters behind the Filters button. */
data class ItemFilters(
    /** Categories (each with its subcategories); [NO_CATEGORY] for items without one */
    val categoryIds: Set<String> = emptySet(), val stockPlaceId: String? = null, val siteId: String? = null,
    val ticket: String = "", val tag: String? = null, val serial: Boolean? = null, val sort: String = "updated",
    val openChecklist: Boolean = false,
) {
    val count get() = (if (categoryIds.isNotEmpty()) 1 else 0) + listOfNotNull(stockPlaceId, siteId, ticket.ifBlank { null }, tag, serial).size +
        (if (sort != "updated") 1 else 0) + (if (openChecklist) 1 else 0)

    fun toMap(): Map<String, String> = listOfNotNull(categoryIds.takeIf { it.isNotEmpty() }?.let { "category_id" to it.sorted().joinToString(",") },
        stockPlaceId?.let { "stock_place_id" to it }, siteId?.let { "site_id" to it }, ticket.ifBlank { null }?.let { "ticket" to it },
        tag?.let { "tag" to it }, serial?.let { "has_serial" to it.toString() }, ("sort" to sort).takeIf { sort != "updated" },
        ("open_checklist" to "true").takeIf { openChecklist }).toMap()

    companion object {
        const val NO_CATEGORY = "none"
        fun from(m: Map<String, String>) = ItemFilters(m["category_id"]?.split(",")?.filter { it.isNotBlank() }?.toSet() ?: emptySet(),
            m["stock_place_id"], m["site_id"], m["ticket"] ?: "",
            m["tag"], m["has_serial"]?.toBooleanStrictOrNull(), m["sort"] ?: "updated", m["open_checklist"] == "true")
    }
}

@Composable
fun InventoryTab(app: WireTrackApp, canEdit: Boolean, canDelete: Boolean, open: (Sub) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var quick by rememberSaveable { mutableStateOf(Quick.All) }
    // Kept while the app runs, so switching tabs or opening an item doesn't lose the filters
    var filters by remember { mutableStateOf(ScreenCache.get<ItemFilters>("inv-filters") ?: ItemFilters()) }
    LaunchedEffect(filters) { ScreenCache.put("inv-filters", filters) }
    var showFilters by remember { mutableStateOf(false) }
    var items by rememberCached<List<Item>>("items:$query|$quick|$filters")
    var meta by remember { mutableStateOf(InvCache.meta) }
    var error by remember { mutableStateOf<String?>(null) }
    val look by app.looks.look.collectAsState()
    val saved by app.looks.filters.collectAsState()
    var naming by remember { mutableStateOf(false) }
    // Admins: press and hold an entry to delete it without opening it
    var deleting by remember { mutableStateOf<Item?>(null) }
    var deletingBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    // At a job site: offer what's installed there (stock is in the van, so it isn't applied by itself)
    val here by app.tracker.here.collectAsState()
    var showAllAt by rememberSaveable { mutableStateOf<String?>(null) }
    val atSite = here?.takeIf { it.id != showAllAt && filters.siteId == null && query.isBlank() }
    val current = filters.toMap() + listOfNotNull(("quick" to quick.name).takeIf { quick != Quick.All },
        query.ifBlank { null }?.let { "q" to it })

    // Fresh each time the tab opens, so a category made elsewhere can be filtered on straight away
    LaunchedEffect(Unit) {
        runCatching { InvCache.get(app, fresh = true) }.onSuccess { m ->
            meta = m
            val known = m.categories.map { it.id }.toSet() + ItemFilters.NO_CATEGORY
            if (!known.containsAll(filters.categoryIds)) filters = filters.copy(categoryIds = filters.categoryIds intersect known)
        }
    }
    LaunchedEffect(query, quick, filters) {
        if (query.isNotEmpty()) kotlinx.coroutines.delay(250)
        try {
            items = app.api.items(mapOf(
                "q" to query, "status" to quick.status, "low" to if (quick.low) "true" else null,
                "category_id" to filters.categoryIds.sorted().joinToString(",").ifBlank { null }, "stock_place_id" to filters.stockPlaceId,
                "site_id" to filters.siteId, "ticket" to filters.ticket, "tag" to filters.tag,
                "has_serial" to filters.serial?.toString(), "sort" to filters.sort,
                "open_checklist" to if (filters.openChecklist) "true" else null,
            ))
            error = null
        } catch (e: Exception) { error = e.friendly() }
    }

    if (showFilters) FiltersDialog(app, meta, filters, onDismiss = { showFilters = false }) { filters = it; showFilters = false }
    deleting?.let { d ->
        AlertDialog(properties = keepOpen, onDismissRequest = { if (!deletingBusy) deleting = null },
            title = { Text("Delete ${d.name}?") },
            text = { Text("It's removed from the inventory with its history, photos and configurations. This can't be undone.") },
            confirmButton = {
                TextButton(enabled = !deletingBusy, onClick = {
                    deletingBusy = true
                    scope.launch {
                        try {
                            app.api.deleteItem(d.id)
                            items = items?.filter { it.id != d.id }
                            deleting = null
                        } catch (e: Exception) { error = e.friendly(); deleting = null } finally { deletingBusy = false }
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(enabled = !deletingBusy, onClick = { deleting = null }) { Text("Cancel") } })
    }
    if (naming) {
        var name by remember { mutableStateOf("") }
        AlertDialog(properties = keepOpen, onDismissRequest = { naming = false }, title = { Text("Save this filter") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Name, e.g. Van stock") }, singleLine = true) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    app.looks.saveFilter(io.github.justinmarxgit.wiretrack.data.SavedFilter(name.trim(), current)); naming = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } })
    }

    Scaffold(floatingActionButton = {
        if (canEdit) ExtendedFloatingActionButton(onClick = { open(Sub.EditItem(null)) },
            icon = { Icon(Icons.Outlined.Add, "Add item") }, text = { Text("Add item") })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(query, { query = it }, placeholder = { Text("Search name, serial, part no.") },
                    singleLine = true, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } },
                    modifier = Modifier.weight(1f))
                IconButton(onClick = { showFilters = true }) {
                    Box {
                        Icon(Icons.Outlined.FilterList, "Filters")
                        if (filters.count > 0) Surface(color = MaterialTheme.colorScheme.primary, shape = MaterialTheme.shapes.small,
                            modifier = Modifier.align(Alignment.TopEnd)) {
                            Text("${filters.count}", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Quick.entries.forEach { q -> FilterChip(selected = quick == q, onClick = { quick = q }, label = { Text(q.label) }) }
            }
            meta?.takeIf { it.categories.isNotEmpty() }?.let { m ->
                CategoryChips(m, filters.categoryIds) { filters = filters.copy(categoryIds = it) }
            }
            // Saved filters: one tap brings back a search, quick filter and filters together
            if (saved.isNotEmpty() || current.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                saved.forEach { f ->
                    val on = f.filters == current
                    FilterChip(selected = on, onClick = {
                        if (on) { filters = ItemFilters(); quick = Quick.All; query = "" } else {
                            filters = ItemFilters.from(f.filters)
                            quick = Quick.entries.firstOrNull { it.name == f.filters["quick"] } ?: Quick.All
                            query = f.filters["q"] ?: ""
                        }
                    }, label = { Text(f.name) }, trailingIcon = if (on) { {
                        Icon(Icons.Outlined.Close, "Delete saved filter", Modifier.clickable { app.looks.deleteFilter(f.name) })
                    } } else null)
                }
                if (current.isNotEmpty() && saved.none { it.filters == current }) TextButton(onClick = { naming = true }) {
                    Text("Save filter")
                }
            }
            atSite?.let { h ->
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("At ${h.name}", Modifier.weight(1f), color = MaterialTheme.colorScheme.onPrimaryContainer)
                        TextButton(onClick = { filters = filters.copy(siteId = h.id); quick = Quick.All }) { Text("Show what's here") }
                        IconButton(onClick = { showAllAt = h.id }) { Icon(Icons.Outlined.Close, "Hide") }
                    }
                }
            }
            error?.let { Box(Modifier.padding(16.dp)) { ErrorBox(it) } }
            val list = items
            when {
                list == null && error == null -> Loading()
                list != null && list.isEmpty() -> Column(Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (query.isBlank() && quick == Quick.All && filters.count == 0) "The inventory is empty"
                         else "Nothing matches", style = MaterialTheme.typography.titleMedium)
                    if (canEdit && query.isBlank() && quick == Quick.All) Muted("Tap Add item to put the first part or device in.")
                }
                list != null -> LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item { Muted("${list.size} ${if (list.size == 1) "entry" else "entries"}") }
                    items(list, key = { it.id }) { i ->
                        ItemCard(meta, i, look.photosInLists, onLongClick = if (canDelete) {
                            { haptic.performHapticFeedback(HapticFeedbackType.LongPress); deleting = i }
                        } else null) { open(Sub.Item(i.id)) }
                    }
                }
            }
        }
    }
}

/**
 * Category chips under the quick filters: tap several to see them together. A category with subcategories opens a
 * second row to narrow it down; a category always includes its subcategories.
 */
@Composable
private fun CategoryChips(meta: InvMeta, selected: Set<String>, onChange: (Set<String>) -> Unit) {
    val children = remember(meta) { meta.categories.groupBy { it.parentId } }
    fun below(id: String): Set<String> = children[id].orEmpty().flatMap { below(it.id) + it.id }.toSet()
    fun total(id: String): Int = (meta.category(id)?.items ?: 0) + children[id].orEmpty().sumOf { total(it.id) }
    fun topOf(id: String): String {
        var cur = meta.category(id); var guard = 0
        while (cur?.parentId != null && guard++ < 10) cur = meta.category(cur.parentId)
        return cur?.id ?: id
    }
    val tops = children[null].orEmpty().sortedBy { it.name.lowercase() }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val open = expanded?.takeIf { meta.category(it) != null && children[it].orEmpty().isNotEmpty() }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected.isEmpty(), { onChange(emptySet()); expanded = null }, { Text("All categories") })
        tops.forEach { c ->
            // On when it or anything under it is chosen
            val family = below(c.id) + c.id
            val on = selected.any { it in family }
            FilterChip(on, {
                if (on) { onChange(selected - family); if (expanded == c.id) expanded = null }
                else { onChange(selected + c.id); expanded = c.id }
            }, { Text("${c.name} ${total(c.id)}") },
                trailingIcon = if (children[c.id].orEmpty().isNotEmpty()) { {
                    Icon(if (open == c.id) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        "Subcategories", Modifier.size(18.dp).clickable { expanded = if (open == c.id) null else c.id })
                } } else null)
        }
        FilterChip(ItemFilters.NO_CATEGORY in selected, {
            onChange(if (ItemFilters.NO_CATEGORY in selected) selected - ItemFilters.NO_CATEGORY else selected + ItemFilters.NO_CATEGORY)
        }, { Text("No category") })
    }
    if (open != null) {
        val subs = below(open).mapNotNull { meta.category(it) }.sortedBy { meta.path(it.id).lowercase() }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(open in selected, { onChange(selected - below(open) + open) },
                { Text("All ${meta.category(open)?.name}") })
            subs.forEach { c ->
                val on = c.id in selected
                FilterChip(on, {
                    // Picking a subcategory narrows the whole one down to just the subcategories picked
                    val rest = selected - open
                    val next = if (on) rest - c.id else rest + c.id
                    onChange(if (next.none { it in below(open) } && topOf(c.id) == open && on) next + open else next)
                }, { Text(meta.path(c.id).substringAfter(" › ") + " ${total(c.id)}") })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemCard(meta: InvMeta?, i: Item, photo: Boolean, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (photo) ItemThumb(i)
            Column(Modifier.weight(1f)) {
                Text(i.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val bits = listOfNotNull(i.category?.let { meta?.path(it.id)?.ifBlank { null } ?: it.name },
                    i.serial?.let { "SN $it" }, i.where.ifBlank { null })
                if (bits.isNotEmpty()) Muted(bits.joinToString(" · "))
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ItemStatusPill(meta, i.status)
                    if (i.isLow) Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.padding(end = 2.dp))
                        Text("Low", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Text(i.amount, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 12.dp))
        }
    }
}

/** The item's photo (or the roll it came from), so it's recognisable at a glance. */
@Composable
fun ItemThumb(i: Item, size: androidx.compose.ui.unit.Dp = 56.dp) {
    val app = LocalContext.current.applicationContext as WireTrackApp
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small,
        modifier = Modifier.padding(end = 12.dp).size(size)) {
        if (i.photo != null) coil3.compose.AsyncImage(app.api.thumbUrl(i.photo, i.photoRev), contentDescription = i.name,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Box(contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Inventory2, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FiltersDialog(app: WireTrackApp, meta: InvMeta?, current: ItemFilters, onDismiss: () -> Unit,
                          onApply: (ItemFilters) -> Unit) {
    var f by remember { mutableStateOf(current) }
    var sites by remember { mutableStateOf<List<Site>>(emptyList()) }
    LaunchedEffect(Unit) { sites = runCatching { app.api.sites() }.getOrDefault(emptyList()) }
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text("Filter the inventory") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Category", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    fun toggle(id: String) = f.copy(categoryIds = if (id in f.categoryIds) f.categoryIds - id else f.categoryIds + id)
                    FilterChip(f.categoryIds.isEmpty(), { f = f.copy(categoryIds = emptySet()) }, { Text("Any") })
                    meta?.categories?.sortedBy { meta.path(it.id).lowercase() }?.forEach { c ->
                        FilterChip(c.id in f.categoryIds, { f = toggle(c.id) }, { Text(meta.path(c.id)) })
                    }
                    FilterChip(ItemFilters.NO_CATEGORY in f.categoryIds, { f = toggle(ItemFilters.NO_CATEGORY) }, { Text("No category") })
                }
                Text("Stock place", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(f.stockPlaceId == null, { f = f.copy(stockPlaceId = null) }, { Text("Any") })
                    meta?.stockPlaces?.forEach { p -> FilterChip(f.stockPlaceId == p.id, { f = f.copy(stockPlaceId = p.id) }, { Text(p.name) }) }
                }
                Text("Site", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(f.siteId == null, { f = f.copy(siteId = null) }, { Text("Any") })
                    sites.forEach { s -> FilterChip(f.siteId == s.id, { f = f.copy(siteId = s.id) }, { Text(s.name) }) }
                }
                Field(f.ticket, { f = f.copy(ticket = it) }, "Ticket number", supporting = "e.g. 20261129-1")
                Text("Serial number", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(f.serial == null, { f = f.copy(serial = null) }, { Text("Any") })
                    FilterChip(f.serial == true, { f = f.copy(serial = true) }, { Text("Has one") })
                    FilterChip(f.serial == false, { f = f.copy(serial = false) }, { Text("None") })
                }
                if (!meta?.tags.isNullOrEmpty()) {
                    Text("Tag", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(f.tag == null, { f = f.copy(tag = null) }, { Text("Any") })
                        meta!!.tags.forEach { t -> FilterChip(f.tag == t, { f = f.copy(tag = t) }, { Text(t) }) }
                    }
                }
                FilterChip(f.openChecklist, { f = f.copy(openChecklist = !f.openChecklist) }, { Text("Has an unfinished checklist") })
                Text("Sort by", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("updated" to "Recently changed", "name" to "Name", "quantity" to "Most first",
                        "installed" to "Recently installed").forEach { (k, l) ->
                        FilterChip(f.sort == k, { f = f.copy(sort = k) }, { Text(l) })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onApply(f) }) { Text("Show") } },
        dismissButton = { TextButton(onClick = { onApply(ItemFilters()) }) { Text("Clear all") } },
    )
}

/** Dialog bodies scroll when they're taller than the screen. */
@Composable
internal fun Modifier.verticalScrollCompat(): Modifier = this.verticalScroll(rememberScrollState())

// One item ---------------------------------------------------------------------------------------------

private fun historyLine(meta: InvMeta?, action: String, d: JsonObject): String {
    fun v(k: String) = d[k]?.jsonPrimitive?.contentOrNull
    val qty = v("quantity")?.let { q -> "${q.removeSuffix(".0")} ${v("unit") ?: ""}".trim() }
    return when (action) {
        "created" -> "Added to the inventory" + (qty?.let { " ($it)" } ?: "")
        "allocated" -> "Allocated to ${v("ticket")}" + (qty?.let { " ($it)" } ?: "")
        "installed" -> "Installed" + listOfNotNull(v("site"), v("spot")).joinToString(", ").let { if (it.isBlank()) "" else " at $it" } +
            (v("ticket")?.let { " for $it" } ?: "")
        "moved" -> "Moved to ${v("to")}" + (qty?.let { " ($it)" } ?: "")
        "status" -> "Marked ${v("status")?.lowercase()}" + (v("note")?.let { ": $it" } ?: "")
        "split" -> "$qty taken off (${v("left")?.removeSuffix(".0")} left)"
        "split_from" -> "Split off another entry ($qty)"
        "edited" -> "Details changed"
        "config_saved" -> "Configuration \"${v("name")}\" saved (version ${v("version")})"
        "login_added" -> "Login \"${v("label")}\" added"
        "document_added" -> "Document \"${v("title")}\" added"
        "checklist_started" -> "Checklist \"${v("name")}\" started"
        "checklist_done" -> "Checklist \"${v("name")}\" finished"
        else -> action.replace('_', ' ').replaceFirstChar { it.uppercase() }
    } + (if (action != "status") v("note")?.let { " — $it" } ?: "" else "")
}

@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ItemScreen(app: WireTrackApp, id: String, canEdit: Boolean, canDelete: Boolean, open: (Sub) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var item by rememberCached<Item>("item:$id")
    var meta by remember { mutableStateOf(InvCache.meta) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var action by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var addingConfig by remember { mutableStateOf(false) }
    var pickingTemplate by remember { mutableStateOf(false) }
    var pendingCamera by rememberSaveable { mutableStateOf<Uri?>(null) }
    var menu by remember { mutableStateOf(false) }
    var attach by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var addLogin by remember { mutableStateOf(0) }
    var addDocument by remember { mutableStateOf(0) }
    var tab by rememberSaveable(id) { mutableStateOf(0) }
    val uploads by app.uploads.items.collectAsState()
    val finished by app.uploads.finished.collectAsState()

    LaunchedEffect(id, reload, finished) {
        try {
            val loaded = app.api.item(id)
            var m = InvCache.get(app)
            // A category made on another phone since the lists were loaded: fetch them again for its fields
            if (loaded.category != null && m.category(loaded.category.id) == null) m = InvCache.get(app, fresh = true)
            meta = m
            item = loaded
            error = null
        } catch (e: Exception) { error = e.friendly() }
    }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        pendingCamera?.let { if (ok) app.uploads.addToItem(id, it, video = false) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        uris.forEach { app.uploads.addToItem(id, it, context.contentResolver.getType(it)?.startsWith("video") == true) }
    }

    val i = item
    if (i != null && action != null) {
        ItemActionDialog(app, i, action!!, onDismiss = { action = null }) { result ->
            action = null
            // After a split the part that moved is the interesting one
            if (result.item.id != i.id) open(Sub.Item(result.item.id)) else reload++
        }
    }
    if (i != null && pickingTemplate) TemplatePicker(app, canCreate = canEdit, onDismiss = { pickingTemplate = false },
        onNew = { pickingTemplate = false; open(Sub.Template(null, i.id)) }) { t ->
        pickingTemplate = false
        scope.launch {
            try { open(Sub.Run(app.api.startChecklist(i.id, t.id).id)) } catch (e: Exception) { error = e.friendly() }
        }
    }
    if (i != null && addingConfig) ConfigEditor(app, i.id, null, onDismiss = { addingConfig = false }) { addingConfig = false; reload++ }
    if (i != null && deleting) AlertDialog(properties = keepOpen, 
        onDismissRequest = { deleting = false },
        title = { Text("Delete ${i.name}?") },
        text = { Text("It's removed from the inventory with its history, photos and configurations. This can't be undone.") },
        confirmButton = {
            TextButton(onClick = {
                scope.launch { try { app.api.deleteItem(i.id); onBack() } catch (e: Exception) { error = e.friendly(); deleting = false } }
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
    )

    Page(i?.name ?: "Item", onBack = onBack, actions = {
        if (canEdit && i != null) IconButton(onClick = { open(Sub.EditItem(i.id)) }) { Icon(Icons.Outlined.Edit, "Edit") }
        if (canDelete && i != null) Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "More") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; deleting = true })
            }
        }
    }) {
        ErrorBox(error)
        if (i == null) return@Page Loading()
        // What it is and where: apart from everything below
        HeaderCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    i.category?.let { Muted(meta?.path(it.id)?.ifBlank { null } ?: it.name) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ItemStatusPill(meta, i.status)
                        if (i.isLow) Text("Low stock", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelLarge)
                    }
                }
                Text(i.amount, style = MaterialTheme.typography.headlineMedium)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (i.where.isNotBlank()) InfoChip(Icons.Outlined.LocationOn, i.where)
                i.ticket?.let { t -> InfoChip(Icons.Outlined.Assignment, t.number) { open(Sub.Ticket(t.id)) } }
                i.serial?.let { InfoChip(Icons.Outlined.Tag, it) }
                i.tags.forEach { StatusPill("#$it") }
            }
        }

        if (canEdit) ActionRow {
            ActionIcon("To a ticket", Icons.Outlined.Assignment) { action = "allocate" }
            ActionIcon("Installed", Icons.Outlined.Build) { action = "install" }
            ActionIcon("Move", Icons.Outlined.LocalShipping) { action = "move" }
            ActionIcon("Status", Icons.Outlined.Rule) { action = "status" }
            Box {
                ActionIcon("Attach a photo or document", Icons.Outlined.AttachFile) { attach = true }
                DropdownMenu(expanded = attach, onDismissRequest = { attach = false }) {
                    DropdownMenuItem(text = { Text("Take a photo") }, leadingIcon = { Icon(Icons.Outlined.PhotoCamera, null) },
                        onClick = { attach = false; tab = 1; cameraUri(context, "jpg").also { pendingCamera = it; takePhoto.launch(it) } })
                    DropdownMenuItem(text = { Text("From the gallery") }, leadingIcon = { Icon(Icons.Outlined.Image, null) },
                        onClick = { attach = false; tab = 1; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) })
                    DropdownMenuItem(text = { Text("A document (PDF or any file)") }, leadingIcon = { Icon(Icons.Outlined.Description, null) },
                        onClick = { attach = false; tab = 1; addDocument++ })
                }
            }
            Box {
                ActionIcon("Add a checklist, login or configuration", Icons.Outlined.Add) { adding = true }
                DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                    DropdownMenuItem(text = { Text("A checklist") }, leadingIcon = { Icon(Icons.Outlined.Checklist, null) },
                        onClick = { adding = false; tab = 0; pickingTemplate = true })
                    if (i.logins != null) DropdownMenuItem(text = { Text("A login or password") }, leadingIcon = { Icon(Icons.Outlined.Key, null) },
                        onClick = { adding = false; tab = 0; addLogin++ })
                    if (i.configs != null) DropdownMenuItem(text = { Text("A configuration") }, leadingIcon = { Icon(Icons.Outlined.SettingsApplications, null) },
                        onClick = { adding = false; tab = 0; addingConfig = true })
                }
            }
        } else HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outlineVariant)

        val files = i.documents.size + i.mediaList.size
        SecondaryTabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Details") })
            Tab(tab == 1, { tab = 1 }, text = { Text("Files" + if (files > 0) " ($files)" else "") })
            Tab(tab == 2, { tab = 2 }, text = { Text("History") })
        }

        when (tab) {
            0 -> {
                // Only what's filled in
                val details = buildList {
                    if (i.manufacturer.isNotBlank()) add("Manufacturer" to i.manufacturer)
                    if (i.model.isNotBlank()) add("Model" to i.model)
                    if (i.partNumber.isNotBlank()) add("Part number" to i.partNumber)
                    i.serial?.let { add("Serial number" to it) }
                    meta?.category(i.category?.id)?.fields?.forEach { f ->
                        i.fields[f.key]?.jsonPrimitive?.contentOrNull?.let { v ->
                            add(f.label to (if (f.type == "yes_no") (if (v == "true") "Yes" else "No") else v) + if (f.unit.isNotBlank()) " ${f.unit}" else "")
                        }
                    }
                    i.lowStock?.let { add("Low stock below" to "${it.toString().removeSuffix(".0")} ${i.unit}") }
                    i.installedAt?.let { add("Installed on" to shortTime(it)) }
                }
                if (details.isNotEmpty()) SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        details.forEach { (k, v) ->
                            Row { Text(k, Modifier.width(130.dp), color = MaterialTheme.colorScheme.onSurfaceVariant); Text(v) }
                        }
                    }
                }
                if (i.notes.isNotBlank()) Text(i.notes)

                if (i.checklists.isNotEmpty()) Text("Checklists", style = MaterialTheme.typography.titleSmall)
                i.checklists.forEach { r ->
                    ListItem(
                        headlineContent = { Text(r.name) },
                        supportingContent = { Text(if (r.status == "done") "Done · ${shortTime(r.completedAt)}" else "${r.answered} of ${r.total} answered") },
                        leadingContent = { Icon(if (r.status == "done") Icons.Outlined.CheckCircle else Icons.Outlined.Checklist, null,
                            tint = if (r.status == "done") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) },
                        modifier = Modifier.clickable { open(Sub.Run(r.id)) },
                    )
                }

                LoginsSection(app, i, canEdit, addLogin) { reload++ }

                i.configs?.takeIf { it.isNotEmpty() }?.let { configs ->
                    Text("Configurations", style = MaterialTheme.typography.titleSmall)
                    configs.forEach { cfg ->
                        ListItem(
                            headlineContent = { Text(cfg.name) },
                            supportingContent = { Text("Version ${cfg.version}" + (if (cfg.kind == "file") " · ${cfg.filename}" else "") +
                                " · ${cfg.by} · ${shortTime(cfg.createdAt)}") },
                            modifier = Modifier.clickable { open(Sub.Config(i.id, cfg.name)) },
                        )
                    }
                }
                if (details.isEmpty() && i.notes.isBlank() && i.checklists.isEmpty() && i.logins.isNullOrEmpty() && i.configs.isNullOrEmpty())
                    Muted(if (canEdit) "Nothing more yet. Add details with the pencil, or a checklist, login or configuration with +."
                        else "Nothing more yet.")
            }
            1 -> {
                uploads.filter { it.ticketId == id }.forEach { u ->
                    Muted(if (u.error != null) "Upload failed: ${u.error}" else "Uploading ${(u.progress * 100).toInt()}%")
                    if (u.error != null) TextButton(onClick = { app.uploads.retry(u.id) }) { Text("Try again") }
                }
                DocumentsSection(app, i, canEdit, open, addDocument) { reload++ }
                if (i.mediaList.isNotEmpty()) {
                    if (i.documents.isNotEmpty()) Text("Photos and videos", style = MaterialTheme.typography.titleSmall)
                    MediaGrid(app, i.mediaList) { m -> open(Sub.Media(m.id, m.kind, i.name, MediaRevs.of(m.id, m.rev), itemId = i.id, group = i.mediaList)) }
                }
                if (files == 0) Muted(if (canEdit) "No photos or documents yet. A photo of the label or serial plate helps later; " +
                    "add one with the paperclip." else "No photos or documents yet.")
            }
            else -> i.history.forEach { h ->
                Column(Modifier.padding(vertical = 2.dp)) {
                    Row {
                        Text(h.by, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        Text(shortTime(h.at), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(historyLine(meta, h.action, h.details))
                }
            }
        }
        Spacer(Modifier.heightIn(min = 24.dp))
    }
}

/** Allocate to a ticket, mark installed, move to a stock place or change the status, for all or part of it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemActionDialog(app: WireTrackApp, item: Item, action: String, presetTicket: Ticket? = null, onDismiss: () -> Unit,
                     onDone: (io.github.justinmarxgit.wiretrack.data.ActionResult) -> Unit) {
    val scope = rememberCoroutineScope()
    var meta by remember { mutableStateOf(InvCache.meta) }
    var quantity by remember { mutableStateOf(item.amount.substringBefore(" ")) }
    var tickets by remember { mutableStateOf<List<Ticket>>(emptyList()) }
    var ticketQuery by remember { mutableStateOf("") }
    var ticket by remember { mutableStateOf(presetTicket) }
    var site by remember { mutableStateOf(item.site?.let { Site(it.id, it.name) }) }
    var spot by remember { mutableStateOf(item.installLocation) }
    var placeId by remember { mutableStateOf<String?>(null) }
    var newPlace by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf("") }
    var pickingSite by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val splittable = item.serial == null && item.quantity > 1
    // Something that isn't an amount must not mean "all of it"
    val amount = quantity.toDoubleOrNull()?.takeIf { it > 0 && it <= item.quantity + 1e-6 }

    LaunchedEffect(ticketQuery, action) {
        if (action == "allocate" && presetTicket == null) tickets = runCatching { app.api.tickets(ticketQuery, open = true) }.getOrDefault(emptyList())
    }
    LaunchedEffect(Unit) { meta = runCatching { InvCache.get(app) }.getOrNull() }
    if (pickingSite) SitePicker(app, onPick = { site = it; pickingSite = false }, onDismiss = { pickingSite = false })

    val title = when (action) {
        "allocate" -> "Put on a ticket"; "install" -> "Mark installed"; "move" -> "Move to a stock place"; else -> "Change status"
    }
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (splittable) {
                    OutlinedTextField(quantity, { quantity = numberText(it) },
                        label = { Text("How much (of ${item.amount})") }, singleLine = true, isError = amount == null,
                        suffix = { Text(item.unit) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth())
                    Muted(if (amount == null) "Fill in an amount above 0, up to ${item.amount}."
                        else "Less than all of it splits the entry, so the rest stays where it is.")
                }
                when (action) {
                    "allocate" -> if (presetTicket != null) Text("Ticket ${presetTicket.number}: ${presetTicket.title}") else {
                        OutlinedTextField(ticketQuery, { ticketQuery = it }, placeholder = { Text("Search open tickets") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth())
                        tickets.take(8).forEach { t ->
                            FilterChip(ticket?.id == t.id, { ticket = t }, { Text("${t.number} · ${t.title}", maxLines = 1) })
                        }
                    }
                    "install" -> {
                        TextButton(onClick = { pickingSite = true }) { Text("Site: ${site?.name ?: "choose…"}") }
                        Field(spot, { spot = it }, "Where exactly", supporting = "e.g. DB2, circuit 14")
                    }
                    "move" -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            meta?.stockPlaces?.forEach { p -> FilterChip(placeId == p.id, { placeId = p.id; newPlace = "" }, { Text(p.name) }) }
                        }
                        Field(newPlace, { newPlace = it; if (it.isNotBlank()) placeId = null }, "Or a new stock place", supporting = "e.g. Van 2")
                    }
                    else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        meta?.statuses?.forEach { st -> FilterChip(status == st.key, { status = st.key }, { Text(st.label) }) }
                    }
                }
                Field(note, { note = it }, "Note (optional)")
                ErrorBox(error)
            }
        },
        confirmButton = {
            val ready = when (action) {
                "allocate" -> ticket != null; "move" -> placeId != null || newPlace.isNotBlank(); "status" -> status != null; else -> true
            }
            TextButton(enabled = ready && !busy && (!splittable || amount != null), onClick = {
                busy = true; error = null
                scope.launch {
                    try {
                        val place = placeId ?: if (action == "move") app.api.createStockPlace(newPlace.trim(),
                            if (newPlace.contains("van", true) || newPlace.contains("bakkie", true)) "vehicle" else "store").id
                            .also { InvCache.get(app, fresh = true) } else null
                        onDone(app.api.itemAction(item.id, buildJsonObject {
                            put("action", action)
                            if (splittable && amount != null && amount < item.quantity) put("quantity", amount)
                            ticket?.let { put("ticket_id", it.id) }
                            if (action == "install") { site?.let { put("site_id", it.id) }; put("install_location", spot.trim()) }
                            place?.let { put("stock_place_id", it) }
                            status?.let { put("status", it) }
                            if (note.isNotBlank()) put("note", note.trim())
                        }))
                    } catch (e: Exception) { error = e.friendly() } finally { busy = false }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// Configurations -------------------------------------------------------------------------------------------

/** Text configuration: new one (name null) or a new version of an existing one. */
@Composable
fun ConfigEditor(app: WireTrackApp, itemId: String, existing: ItemConfig?, onDismiss: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Kept as a draft while typing: back next time if the window closes before saving
    val dk = "config:$itemId:${existing?.name ?: "new"}"
    val restored = hadDraft("$dk:name", "$dk:body", "$dk:note")
    var name by rememberDraft("$dk:name", existing?.name ?: "")
    var body by rememberDraft("$dk:body", existing?.body ?: "")
    var note by rememberDraft("$dk:note")
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun clearDraft() = Drafts.clear("$dk:name", "$dk:body", "$dk:note")
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; error = null
        scope.launch {
            try {
                val (filename, bytes) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val n = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (c.moveToFirst() && idx >= 0) c.getString(idx) else null
                    } ?: "config"
                    n to (context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0))
                }
                app.api.saveFileConfig(itemId, name.trim().ifBlank { filename }, note.trim(), filename, bytes)
                clearDraft()
                onSaved()
            } catch (e: Exception) { error = e.friendly() } finally { busy = false }
        }
    }
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "New configuration" else "New version of ${existing.name}") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DraftHint(restored) { name = existing?.name ?: ""; body = existing?.body ?: ""; note = ""; clearDraft() }
                if (existing == null) Field(name, { name = it }, "Name", supporting = "e.g. Inverter settings, Router backup")
                // A fixed height that scrolls inside, so long settings never push Save off the screen
                LongTextField(body, { body = it }, label = "Settings (text)", minLines = 6, maxHeight = 300.dp,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
                Field(note, { note = it }, "What changed (optional)")
                if (existing == null || existing.kind == "file") SecondButton(if (busy) "Uploading…" else "Or upload a file instead", {
                    pickFile.launch(arrayOf("*/*"))
                }, enabled = !busy)
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && body.isNotBlank() && (existing != null || name.isNotBlank()), onClick = {
                busy = true; error = null
                scope.launch {
                    try { app.api.saveTextConfig(itemId, name.trim(), body, note.trim()); clearDraft(); onSaved() }
                    catch (e: Exception) { error = e.friendly() } finally { busy = false }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Every version of one configuration, newest first. */
@Composable
fun ConfigScreen(app: WireTrackApp, itemId: String, name: String, canEdit: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    var versions by remember { mutableStateOf<List<ItemConfig>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var shown by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(reload) {
        try { versions = app.api.configVersions(itemId, name); shown = 0 } catch (e: Exception) { error = e.friendly() }
    }
    val list = versions
    if (editing && list != null) ConfigEditor(app, itemId, list.first(), onDismiss = { editing = false }) { editing = false; reload++ }
    Page(name, onBack = onBack) {
        ErrorBox(error)
        if (list == null) return@Page Loading()
        val v = list[shown.coerceIn(0, list.lastIndex)]
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            list.forEachIndexed { idx, c -> FilterChip(shown == idx, { shown = idx }, { Text("v${c.version}") }) }
        }
        Muted("Version ${v.version} · ${v.by} · ${shortTime(v.createdAt)}" + if (v.note.isNotBlank()) " · ${v.note}" else "")
        if (v.kind == "text") {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
                SelectionContainer {
                    Text(v.body, Modifier.fillMaxWidth().padding(12.dp), fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            SecondButton("Copy", { copy(context, name, v.body) })
        } else {
            Text("File: ${v.filename} (${v.size / 1024} KB)")
            SecondButton(if (busy) "Downloading…" else "Download", {
                // The file goes through the signed-in client into Downloads/WireTrack via the share sheet
                busy = true; error = null
                scope.launch {
                    try { downloadConfig(context, app, v) } catch (e: Exception) { error = e.friendly() } finally { busy = false }
                }
            }, enabled = !busy)
        }
        if (canEdit) BigButton("Save a new version", { editing = true })
    }
}

private suspend fun downloadConfig(context: android.content.Context, app: WireTrackApp, cfg: ItemConfig) {
    val out = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val dir = java.io.File(context.cacheDir, "media").apply { mkdirs() }
        // Only the last part of the name: it was chosen on someone else's device
        java.io.File(dir, java.io.File(cfg.filename.ifBlank { "${cfg.name}.txt" }).name).also { fetchTo(app, app.api.configDownloadUrl(cfg.id), it) }
    }
    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", out)
    context.startActivity(android.content.Intent.createChooser(
        android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/octet-stream")
            .putExtra(android.content.Intent.EXTRA_STREAM, uri)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION), "Save or send ${cfg.filename}"))
}
