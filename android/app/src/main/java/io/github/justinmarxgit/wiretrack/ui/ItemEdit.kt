package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Drafts
import io.github.justinmarxgit.wiretrack.data.hadDraft
import io.github.justinmarxgit.wiretrack.data.rememberDraft
import io.github.justinmarxgit.wiretrack.data.FieldDef
import io.github.justinmarxgit.wiretrack.data.InvCategory
import io.github.justinmarxgit.wiretrack.data.InvMeta
import io.github.justinmarxgit.wiretrack.data.Site
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * Adding or editing an inventory item. Anything missing can be made right here: a category
 * (with its own fields), a stock place, a unit, a tag.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemEditScreen(app: WireTrackApp, id: String?, onSaved: (String) -> Unit, onBack: () -> Unit) {
    // A new item keeps what's typed as a draft (back next time if the screen is left before saving)
    val restored = id == null && hadDraft(*ITEM_DRAFTS.map { "item:new:$it" }.toTypedArray())
    val scope = rememberCoroutineScope()
    var meta by remember { mutableStateOf<InvMeta?>(null) }
    var loaded by remember { mutableStateOf(id == null) }
    var name by itemDraft(id, "name")
    var categoryId by remember { mutableStateOf<String?>(null) }
    var manufacturer by itemDraft(id, "manufacturer")
    var model by itemDraft(id, "model")
    var partNumber by itemDraft(id, "partNumber")
    var hasSerial by remember { mutableStateOf(false) }
    var serial by itemDraft(id, "serial")
    var quantity by remember { mutableStateOf("1") }
    var unit by remember { mutableStateOf("pcs") }
    var status by remember { mutableStateOf("in_stock") }
    var placeId by remember { mutableStateOf<String?>(null) }
    var site by remember { mutableStateOf<Site?>(null) }
    var spot by itemDraft(id, "spot")
    var lowStock by remember { mutableStateOf("") }
    var notes by itemDraft(id, "notes")
    val tags = remember { mutableStateListOf<String>() }
    var newTag by remember { mutableStateOf("") }
    val values = remember { mutableStateMapOf<String, String>() }
    var stockWas by remember { mutableStateOf<Double?>(null) }
    var addingCategory by remember { mutableStateOf(false) }
    var editingCategory by remember { mutableStateOf<InvCategory?>(null) }
    var addingPlace by remember { mutableStateOf(false) }
    var pickingSite by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val photos = remember { mutableStateListOf<android.net.Uri>() }
    var cameraFile by rememberSaveable { mutableStateOf<android.net.Uri?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val takePhoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.TakePicture()) { ok -> if (ok) cameraFile?.let { photos.add(it) } }
    val pickPhoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(5)) { photos.addAll(it) }

    LaunchedEffect(id) {
        try {
            meta = InvCache.get(app, fresh = true)
            if (id != null) {
                val i = app.api.item(id)
                name = i.name; categoryId = i.category?.id; manufacturer = i.manufacturer; model = i.model
                partNumber = i.partNumber; hasSerial = i.serial != null; serial = i.serial ?: ""
                quantity = i.amount.substringBefore(" "); unit = i.unit; status = i.status; placeId = i.stockPlace?.id
                site = i.site?.let { Site(it.id, it.name) }; spot = i.installLocation
                lowStock = i.lowStock?.toString()?.removeSuffix(".0") ?: ""; notes = i.notes
                tags.clear(); tags.addAll(i.tags)
                i.fields.forEach { (k, v) -> v.jsonPrimitive.contentOrNull?.let { values[k] = it } }
                stockWas = i.quantity
                loaded = true
            } else {
                placeId = meta?.stockPlaces?.firstOrNull()?.id
            }
        } catch (e: Exception) { error = e.friendly() }
    }

    val m = meta
    if (addingCategory || editingCategory != null) CategoryEditor(app, m, editingCategory, onDismiss = {
        addingCategory = false; editingCategory = null
    }) { cat ->
        addingCategory = false; editingCategory = null
        categoryId = cat.id
        scope.launch { meta = InvCache.get(app, fresh = true) }
    }
    if (addingPlace) NewPlaceDialog(app, onDismiss = { addingPlace = false }) { p ->
        addingPlace = false; placeId = p.id
        scope.launch { meta = InvCache.get(app, fresh = true) }
    }
    if (pickingSite) SitePicker(app, onPick = { site = it; pickingSite = false }, onDismiss = { pickingSite = false })

    // A new item's text is kept as a draft; changes to an existing one aren't
    val leave = guardedBack(ready = id != null && loaded && m != null, now = listOf(name, categoryId, manufacturer, model, partNumber,
        hasSerial, serial, quantity, unit, status, placeId, site?.id, spot, lowStock, notes, newTag, tags.toList(), values.toMap()), onBack = onBack)
    Page(if (id == null) "Add item" else "Edit item", onBack = leave) {
        DraftHint(restored) {
            name = ""; manufacturer = ""; model = ""; partNumber = ""; serial = ""; spot = ""; notes = ""
            Drafts.clear(*ITEM_DRAFTS.map { "item:new:$it" }.toTypedArray())
        }
        ErrorBox(error)
        if (m == null || !loaded) return@Page Loading()
        if (id == null) {
            // A photo makes it easy to recognise in search results later
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                photos.forEach { uri ->
                    coil3.compose.AsyncImage(uri, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.size(64.dp))
                }
                SecondButton("Take photo", {
                    cameraUri(context, "jpg").also { cameraFile = it; takePhoto.launch(it) }
                }, modifier = Modifier.weight(1f))
                SecondButton("Gallery", {
                    pickPhoto.launch(androidx.activity.result.PickVisualMediaRequest(
                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                }, modifier = Modifier.weight(1f))
            }
        }
        Field(name, { name = it }, "Name", supporting = "e.g. Sunsynk 8kW inverter, 6mm² twin & earth")

        Text("Category", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(categoryId == null, { categoryId = null }, { Text("None") })
            m.categories.forEach { c -> FilterChip(categoryId == c.id, { categoryId = c.id }, { Text(m.path(c.id)) }) }
            FilterChip(false, { addingCategory = true }, { Text("+ New category") })
        }
        val category = m.category(categoryId)
        if (category != null) TextButton(onClick = { editingCategory = category }) { Text("Edit ${category.name}'s fields") }

        Field(manufacturer, { manufacturer = it }, "Manufacturer")
        val makerHints = m.manufacturers.filter { manufacturer.isNotBlank() && it.startsWith(manufacturer, true) && it != manufacturer }
        if (makerHints.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            makerHints.take(5).forEach { h -> FilterChip(false, { manufacturer = h }, { Text(h) }) }
        }
        Field(model, { model = it }, "Model")
        Field(partNumber, { partNumber = it }, "Part number")

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Has a serial number")
                Muted("One device, tracked on its own")
            }
            Switch(checked = hasSerial, onCheckedChange = { hasSerial = it; if (it) quantity = "1" })
        }
        if (hasSerial) Field(serial, { serial = it.trim() }, "Serial number")
        else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(quantity, { quantity = numberText(it) }, label = { Text("Quantity") },
                    singleLine = true, isError = !hasSerial && quantity.toDoubleOrNull() == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                OutlinedTextField(unit, { unit = it.trim().take(20) }, label = { Text("Unit") }, singleLine = true,
                    modifier = Modifier.weight(1f))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                m.units.take(10).forEach { u -> FilterChip(unit == u, { unit = u }, { Text(u) }) }
            }
            OutlinedTextField(lowStock, { lowStock = numberText(it) },
                label = { Text("Warn when stock is at or below (optional)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
        }

        // The category's own fields
        category?.fields?.takeIf { it.isNotEmpty() }?.let { fields ->
            Text(category.name, style = MaterialTheme.typography.titleSmall)
            fields.forEach { f -> FieldInput(f, values[f.key] ?: "") { values[f.key] = it } }
        }

        Text("Where it is", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("in_stock" to "In stock", "installed" to "Installed").forEach { (k, l) ->
                FilterChip(status == k, { status = k }, { Text(l) })
            }
            if (status !in setOf("in_stock", "installed")) FilterChip(true, {}, { Text(m.statusLabel(status)) })
        }
        if (status == "installed") {
            TextButton(onClick = { pickingSite = true }) { Text("Site: ${site?.name ?: "choose…"}") }
            Field(spot, { spot = it }, "Where exactly", supporting = "e.g. DB2, circuit 14")
        } else if (status == "in_stock") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                m.stockPlaces.forEach { p -> FilterChip(placeId == p.id, { placeId = p.id }, { Text(p.name) }) }
                FilterChip(false, { addingPlace = true }, { Text("+ New place") })
            }
        }

        Text("Tags", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tags.forEach { t -> FilterChip(true, { tags.remove(t) }, { Text(t) }, trailingIcon = { Icon(Icons.Outlined.Close, "Remove") }) }
            m.tags.filter { it !in tags }.take(8).forEach { t -> FilterChip(false, { tags.add(t) }, { Text(t) }) }
        }
        Field(newTag, { newTag = it }, "Add a tag", done = { if (newTag.isNotBlank()) { tags.add(newTag.trim()); newTag = "" } })
        LongTextField(notes, { notes = it }, label = "Notes", minLines = 2)
        ErrorBox(error)
        BigButton(if (id == null) "Add to inventory" else "Save", {
            busy = true; error = null
            scope.launch {
                try {
                    if (newTag.isNotBlank()) { tags.add(newTag.trim()); newTag = "" }
                    val body = buildJsonObject {
                        if (id == null) put("id", UUID.randomUUID().toString())
                        put("name", name.trim()); categoryId?.let { put("category_id", it) }
                        put("manufacturer", manufacturer.trim()); put("model", model.trim()); put("part_number", partNumber.trim())
                        if (hasSerial && serial.isNotBlank()) put("serial", serial.trim())
                        put("quantity", if (hasSerial) 1.0 else quantity.toDoubleOrNull() ?: 1.0)
                        // The server says so when someone took stock meanwhile, instead of putting the old amount back
                        stockWas?.let { put("quantity_was", it) }
                        put("unit", if (hasSerial) "pcs" else unit.ifBlank { "pcs" })
                        put("status", status)
                        if (status == "in_stock") placeId?.let { put("stock_place_id", it) }
                        if (status == "installed") { site?.let { put("site_id", it.id) }; put("install_location", spot.trim()) }
                        lowStock.toDoubleOrNull()?.let { put("low_stock", it) }
                        put("notes", notes.trim())
                        put("fields", buildJsonObject {
                            category?.fields?.forEach { f ->
                                val v = values[f.key]?.trim().orEmpty()
                                if (v.isNotEmpty()) put(f.key, if (f.type == "number") v.toDoubleOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(v) else JsonPrimitive(v))
                            }
                        })
                        put("tags", buildJsonArray { tags.distinct().forEach { add(JsonPrimitive(it)) } })
                    }
                    val saved = if (id == null) app.api.createItem(body) else app.api.updateItem(id, body)
                    photos.forEach { app.uploads.addToItem(saved.id, it, video = false) }
                    InvCache.get(app, fresh = true)
                    if (id == null) Drafts.clear(*ITEM_DRAFTS.map { "item:new:$it" }.toTypedArray())
                    onSaved(saved.id)
                } catch (e: Exception) { error = e.friendly() } finally { busy = false }
            }
        }, busy = busy, enabled = name.isNotBlank() &&
            (if (hasSerial) serial.isNotBlank() else quantity.toDoubleOrNull() != null && (lowStock.isBlank() || lowStock.toDoubleOrNull() != null)))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FieldInput(f: FieldDef, value: String, onChange: (String) -> Unit) {
    val label = f.label + if (f.unit.isNotBlank()) " (${f.unit})" else ""
    when (f.type) {
        "choice" -> {
            Text(label)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                f.options.forEach { o -> FilterChip(value == o, { onChange(if (value == o) "" else o) }, { Text(o) }) }
            }
        }
        "yes_no" -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            Switch(checked = value == "true", onCheckedChange = { onChange(if (it) "true" else "false") })
        }
        "number" -> OutlinedTextField(value, { onChange(numberText(it, minus = true)) },
            label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth())
        "date" -> Field(value, onChange, label, supporting = "YYYY-MM-DD")
        else -> Field(value, onChange, label)
    }
}

private val FIELD_TYPES = listOf("text" to "Text", "number" to "Number", "choice" to "Choice", "yes_no" to "Yes/no", "date" to "Date")

/** A new category (or changes to one): its name, what it's inside, and the extra fields its items get. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CategoryEditor(app: WireTrackApp, meta: InvMeta?, existing: InvCategory?, onDismiss: () -> Unit, onSaved: (InvCategory) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var parentId by remember { mutableStateOf(existing?.parentId) }
    val fields = remember { mutableStateListOf<FieldDef>().apply { existing?.fields?.let { addAll(it) } } }
    var newLabel by remember { mutableStateOf("") }
    var newType by remember { mutableStateOf("text") }
    var newOptions by remember { mutableStateOf("") }
    var newUnit by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val checklists = remember { mutableStateListOf<String>().apply { existing?.checklists?.let { addAll(it) } } }
    var templates by remember { mutableStateOf<List<io.github.justinmarxgit.wiretrack.data.ChecklistTemplate>>(emptyList()) }
    LaunchedEffect(Unit) { templates = runCatching { app.api.templates() }.getOrDefault(emptyList()) }
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "New category" else "Edit ${existing.name}") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(name, { name = it }, "Name", supporting = "e.g. Inverters, Cable, Breakers")
                Text("Inside", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(parentId == null, { parentId = null }, { Text("Nothing (top level)") })
                    meta?.categories?.filter { it.id != existing?.id }?.forEach { c ->
                        FilterChip(parentId == c.id, { parentId = c.id }, { Text(meta.path(c.id)) })
                    }
                }
                Text("Extra details for its items", style = MaterialTheme.typography.titleSmall)
                if (fields.isEmpty()) Muted("For example \"Power\" (number, kW) or \"Phase\" (choice: Single, Three).")
                fields.forEachIndexed { idx, f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${f.label} · ${FIELD_TYPES.first { it.first == f.type }.second}" +
                            (if (f.options.isNotEmpty()) ": ${f.options.joinToString(", ")}" else "") +
                            (if (f.unit.isNotBlank()) " (${f.unit})" else ""), Modifier.weight(1f))
                        IconButton(onClick = { fields.removeAt(idx) }) { Icon(Icons.Outlined.Close, "Remove ${f.label}") }
                    }
                }
                Field(newLabel, { newLabel = it }, "New detail's name")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FIELD_TYPES.forEach { (k, l) -> FilterChip(newType == k, { newType = k }, { Text(l) }) }
                }
                if (newType == "choice") Field(newOptions, { newOptions = it }, "Choices, separated by commas")
                if (newType == "number") Field(newUnit, { newUnit = it }, "Unit (optional)", supporting = "e.g. kW, A, mm²")
                TextButton(enabled = newLabel.isNotBlank() && (newType != "choice" || newOptions.isNotBlank()), onClick = {
                    fields.add(FieldDef(label = newLabel.trim(), type = newType,
                        options = newOptions.split(",").map { it.trim() }.filter { it.isNotEmpty() }, unit = newUnit.trim()))
                    newLabel = ""; newOptions = ""; newUnit = ""
                }) { Text("+ Add this detail") }
                if (templates.isNotEmpty()) {
                    Text("Checklists its new items start with", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        templates.forEach { t ->
                            FilterChip(t.id in checklists, { if (t.id in checklists) checklists.remove(t.id) else checklists.add(t.id) },
                                { Text(t.name) })
                        }
                    }
                }
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !busy, onClick = {
                busy = true; error = null
                scope.launch {
                    try {
                        val body = buildJsonObject {
                            if (existing == null) put("id", UUID.randomUUID().toString())
                            put("name", name.trim()); parentId?.let { put("parent_id", it) }
                            put("checklists", buildJsonArray { checklists.forEach { add(JsonPrimitive(it)) } })
                            put("fields", buildJsonArray {
                                fields.forEach { f ->
                                    add(buildJsonObject {
                                        put("key", f.key); put("label", f.label); put("type", f.type); put("unit", f.unit)
                                        put("options", buildJsonArray { f.options.forEach { add(JsonPrimitive(it)) } })
                                    })
                                }
                            })
                        }
                        onSaved(if (existing == null) app.api.createCategory(body) else app.api.updateCategory(existing.id, body))
                    } catch (e: Exception) { error = e.friendly() } finally { busy = false }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NewPlaceDialog(app: WireTrackApp, onDismiss: () -> Unit, onSaved: (io.github.justinmarxgit.wiretrack.data.StockPlace) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var vehicle by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text("New stock place") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(name, { name = it }, "Name", supporting = "e.g. Warehouse, Van 1, Garage shelf")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("It's a vehicle", Modifier.weight(1f)); Switch(checked = vehicle, onCheckedChange = { vehicle = it })
                }
                ErrorBox(error)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                scope.launch {
                    try { onSaved(app.api.createStockPlace(name.trim(), if (vehicle) "vehicle" else "store")) }
                    catch (e: Exception) { error = e.friendly() }
                }
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}


private val ITEM_DRAFTS = listOf("name", "manufacturer", "model", "partNumber", "serial", "spot", "notes")

@Composable
private fun itemDraft(id: String?, field: String): androidx.compose.runtime.MutableState<String> =
    if (id == null) rememberDraft("item:new:$field") else remember { mutableStateOf("") }
