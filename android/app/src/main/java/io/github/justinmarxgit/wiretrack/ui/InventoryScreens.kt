package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material.icons.outlined.ConfirmationNumber
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.SettingsApplications
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
    StatusPill(if (status == "allocated") "On a ticket" else meta?.statusLabel(status) ?: status, color = when (status) {
        "faulty" -> MaterialTheme.colorScheme.error
        "installed", "removed", "returned" -> MaterialTheme.colorScheme.outline
        else -> MaterialTheme.colorScheme.primary
    })
}

// The Inventory tab ---------------------------------------------------------------------------------

private enum class Quick(val label: String, val status: String?, val low: Boolean = false) {
    All("All items", null), Stock("In stock", "in_stock"), Allocated("On tickets", "allocated"),
    Installed("Installed", "installed"), Low("Low stock", null, true), Faulty("Faulty", "faulty"),
}

private val ITEM_SORTS = listOf("name" to "Name", "quantity" to "Most first", "installed" to "Recently installed")

/** The filters as the server wants them. Saved filters from before have the same names; "quick" is one of [Quick]. */
internal fun itemQuery(f: Map<String, String>): Map<String, String?> {
    val quick = Quick.entries.firstOrNull { it.name == f["quick"] } ?: Quick.All
    return mapOf("q" to f["q"], "status" to quick.status, "low" to if (quick.low) "true" else null, "category_id" to f["category_id"],
        "stock_place_id" to f["stock_place_id"], "site_id" to f["site_id"], "ticket" to f["ticket"], "tag" to f["tag"], "has_serial" to f["has_serial"],
        "sort" to (f["sort"] ?: "updated"), "open_checklist" to f["open_checklist"])
}

@Composable
fun InventoryTab(app: WireTrackApp, canEdit: Boolean, canDelete: Boolean, open: (Sub) -> Unit) {
    // Kept while the app runs, so switching tabs or opening an item doesn't lose the filters
    var filters by remember { mutableStateOf(ScreenCache.get<Map<String, String>>("inv-filters") ?: emptyMap()) }
    LaunchedEffect(filters) { ScreenCache.put("inv-filters", filters) }
    val query = filters["q"].orEmpty()
    var showFilters by remember { mutableStateOf(false) }
    var showLists by remember { mutableStateOf(false) }
    var items by rememberCached<List<Item>>("items:$filters")
    var meta by remember { mutableStateOf(InvCache.meta) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    val look by app.looks.look.collectAsState()
    val saved by app.looks.filters.collectAsState()
    // Admins: press and hold an entry to delete it without opening it
    var deleting by remember { mutableStateOf<Item?>(null) }
    var deletingBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    // At a job site: offer what's installed there (stock is in the van, so it isn't applied by itself)
    val here by app.tracker.here.collectAsState()
    var showAllAt by rememberSaveable { mutableStateOf<String?>(null) }
    val atSite = here?.takeIf { it.id != showAllAt && "site_id" !in filters && query.isBlank() }

    // Fresh each time the tab opens, so a category made elsewhere can be filtered on straight away
    LaunchedEffect(reload) {
        runCatching { InvCache.get(app, fresh = true) }.onSuccess { m ->
            meta = m
            // A category that's gone can't be filtered on
            val known = m.categories.map { it.id }.toSet() + "none"
            filters["category_id"]?.split(",")?.let { ids ->
                val left = ids.filter { it in known }
                if (left.size != ids.size) filters = if (left.isEmpty()) filters - "category_id" else filters + ("category_id" to left.joinToString(","))
            }
        }
    }
    LaunchedEffect(filters, reload) {
        if (query.isNotEmpty()) kotlinx.coroutines.delay(250)
        try { items = app.api.items(itemQuery(filters)); error = null } catch (e: Exception) { error = e.friendly() } finally { refreshing = false }
    }

    val lists = Quick.entries.map { q -> ListChoice(q.label, if (q == Quick.All) emptyMap() else mapOf("quick" to q.name)) } +
        saved.map { f -> ListChoice(f.name, f.filters - "q", group = "Saved views", onRemove = { app.looks.deleteFilter(f.name) }) }
    val plain = filters - "q"
    val name = lists.firstOrNull { it.filters == plain }?.name ?: "Inventory"
    if (showLists) ListsSheet("Inventory lists", lists, plain, onDismiss = { showLists = false }) { filters = it }
    if (showFilters) ItemFilterSheet(app, meta, plain, onDismiss = { showFilters = false }) { f ->
        filters = if (query.isEmpty()) f else f + ("q" to query)
    }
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

    Scaffold(contentWindowInsets = WindowInsets(0), topBar = {
        ListBar(app, query, { q -> filters = if (q.isEmpty()) filters - "q" else filters + ("q" to q) }, "Name, serial or part number", open) {
            ListTitle(name) { showLists = true }
        }
    }, floatingActionButton = {
        if (canEdit) ExtendedFloatingActionButton(onClick = { open(Sub.EditItem(null)) },
            icon = { Icon(Icons.Outlined.Add, null) }, text = { Text("Add item") })
    }) { padding ->
        PullToRefreshBox(refreshing, { refreshing = true; reload++ }, Modifier.padding(padding).fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                atSite?.let { h ->
                    item(key = "site") {
                        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(start = 16.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("You're at ${h.name}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { filters = mapOf("site_id" to h.id) }) { Text("Show what's here") }
                            IconButton(onClick = { showAllAt = h.id }) { Icon(Icons.Outlined.Close, "Hide") }
                        }
                    }
                }
                item(key = "filters") {
                    val n = items?.size
                    val sort = ITEM_SORTS.firstOrNull { it.first == filters["sort"] }
                    FilterLine((if (n == null) "" else "$n item${if (n == 1) "" else "s"}") + (sort?.let { ", by ${it.second.lowercase()}" } ?: ""),
                        plain.size) { showFilters = true }
                }
                error?.let { item(key = "error") { Box(Modifier.padding(16.dp)) { ErrorBox(it) } } }
                val list = items
                if (list == null && error == null) item(key = "loading") { Box(Modifier.fillParentMaxHeight(0.6f)) { Loading() } }
                if (list != null && list.isEmpty()) item(key = "empty") {
                    if (filters.isEmpty()) Empty("The inventory is empty", if (canEdit) "Tap Add item to put the first part or device in." else null)
                    else Empty("Nothing matches")
                }
                items(list.orEmpty(), key = { it.id }) { i ->
                    ItemRow(meta, i, look.photosInLists, onLongClick = if (canDelete) {
                        { haptic.performHapticFeedback(HapticFeedbackType.LongPress); deleting = i }
                    } else null) { open(Sub.Item(i.id)) }
                }
            }
        }
    }
}

@Composable
private fun ItemFilterSheet(app: WireTrackApp, meta: InvMeta?, values: Map<String, String>, onDismiss: () -> Unit,
                            onChange: (Map<String, String>) -> Unit) {
    var sites by remember { mutableStateOf<List<Site>>(ScreenCache.get("sites") ?: emptyList()) }
    LaunchedEffect(Unit) { runCatching { app.api.sites() }.onSuccess { sites = it } }
    val fields = listOf(
        FilterField("quick", "Status", Quick.entries.filter { it != Quick.All }.map { it.name to it.label }),
        FilterField("category_id", "Category", meta?.categories.orEmpty().map { it.id to (meta?.path(it.id) ?: it.name) }.sortedBy { it.second.lowercase() } +
            ("none" to "No category"), multi = true),
        FilterField("stock_place_id", "Stock place", meta?.stockPlaces.orEmpty().map { it.id to it.name }),
        FilterField("site_id", "Site", sites.map { it.id to it.name }),
        FilterField("ticket", "Ticket", typed = "Ticket number, e.g. 20261129-1"),
        FilterField("has_serial", "Serial number", listOf("true" to "Has one", "false" to "None")),
        FilterField("tag", "Tag", meta?.tags.orEmpty().map { it to it }),
        FilterField("open_checklist", "Checklists", listOf("true" to "Has an unfinished one")),
        FilterField("sort", "Sort by", ITEM_SORTS, none = "Recently changed"),
    )
    FilterSheet(fields, values, onChange, onDismiss, onSave = if (values.isEmpty()) null else { name ->
        app.looks.saveFilter(io.github.justinmarxgit.wiretrack.data.SavedFilter(name, values))
    })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRow(meta: InvMeta?, i: Item, photo: Boolean, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClickLabel = if (onLongClick != null) "Delete" else null, onLongClick = onLongClick)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (photo) ItemThumb(i)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(i.name, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val bits = listOfNotNull(i.serial?.let { "SN $it" }, i.where.ifBlank { null })
                if (bits.isNotEmpty()) Text(bits.joinToString(", "), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                ItemStatusPill(meta, i.status)
            }
            Column(Modifier.padding(start = 12.dp), horizontalAlignment = Alignment.End) {
                Text(i.amount)
                if (i.isLow) Text("Low stock", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }
        HorizontalDivider()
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

    if (attach) ActSheet("Add to this item", listOfNotNull(
        Act("Take a photo", Icons.Outlined.PhotoCamera) { tab = 1; cameraUri(context, "jpg").also { pendingCamera = it; takePhoto.launch(it) } },
        Act("From the gallery", Icons.Outlined.Image) { tab = 1; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
        Act("A document (PDF or any file)", Icons.Outlined.Description) { tab = 1; addDocument++ },
        Act("A checklist", Icons.Outlined.Checklist) { tab = 0; pickingTemplate = true },
        if (i?.logins != null) Act("A login or password", Icons.Outlined.Key) { tab = 0; addLogin++ } else null,
        if (i?.configs != null) Act("A configuration", Icons.Outlined.SettingsApplications) { tab = 0; addingConfig = true } else null,
    ), onDismiss = { attach = false })
    if (menu) ActSheet(null, listOfNotNull(
        Act("Change the status", Icons.Outlined.Rule) { action = "status" },
        Act("Edit the item", Icons.Outlined.Edit) { i?.let { open(Sub.EditItem(it.id)) } },
        if (canDelete) Act("Delete the item", Icons.Outlined.Delete, danger = true) { deleting = true } else null,
    ), onDismiss = { menu = false })

    Page(i?.name ?: "Item", onBack = onBack, bottomBar = {
        if (canEdit && i != null) ActionBar {
            BarAction("To a ticket", Icons.Outlined.ConfirmationNumber) { action = "allocate" }
            BarAction("Install", Icons.Outlined.Build) { action = "install" }
            BarAction("Move", Icons.Outlined.LocalShipping) { action = "move" }
            BarAction("Add", Icons.Outlined.Add) { attach = true }
            BarAction("More", Icons.Outlined.MoreHoriz) { menu = true }
        }
    }) {
        ErrorBox(error)
        if (i == null) return@Page Loading()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ItemStatusPill(meta, i.status)
                i.category?.let { Muted(meta?.path(it.id)?.ifBlank { null } ?: it.name) }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(i.amount, style = MaterialTheme.typography.headlineSmall)
                if (i.isLow) Text("Low stock", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Column {
            HorizontalDivider()
            if (i.where.isNotBlank()) FactRow("Where", i.where)
            i.ticket?.let { t -> FactRow("Ticket", t.number, onClick = { open(Sub.Ticket(t.id)) }) }
            if (i.tags.isNotEmpty()) FactRow("Tags", i.tags.joinToString(", "))
        }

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
                    Muted(if (canEdit) "Nothing more yet. Fill in details under More, or add a checklist, login or configuration with Add."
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
                    "take one with Add." else "No photos or documents yet.")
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
            MainButton(enabled = ready && !busy && (!splittable || amount != null), onClick = {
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
            MainButton(enabled = !busy && body.isNotBlank() && (existing != null || name.isNotBlank()), onClick = {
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
