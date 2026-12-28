package io.github.justinmarxgit.wiretrack.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Checklist
import io.github.justinmarxgit.wiretrack.data.ChecklistRun
import io.github.justinmarxgit.wiretrack.data.ChecklistTemplate
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.d(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull

/**
 * Filling in a checklist. Visibility is worked out on the phone as you answer (the same engine
 * as the server), so steps appear and disappear instantly; each answer is then saved.
 * With runId null it's a dry run of a template being built: nothing is saved.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChecklistRunScreen(app: WireTrackApp, runId: String?, preview: Pair<String, JsonArray>? = null, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var run by remember { mutableStateOf<ChecklistRun?>(null) }
    val answers = remember { mutableStateMapOf<String, JsonElement>() }
    val who = remember { mutableStateMapOf<String, String>() }
    var error by remember { mutableStateOf<String?>(null) }
    val pending = remember { mutableMapOf<String, Job>() }
    var photoFor by rememberSaveable { mutableStateOf<String?>(null) }
    var signFor by remember { mutableStateOf<String?>(null) }
    var cameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }

    LaunchedEffect(runId) {
        if (runId == null) return@LaunchedEffect
        try {
            val r = app.api.checklist(runId)
            run = r
            answers.clear(); who.clear()
            r.answers.forEach { (k, a) -> answers[k] = a.value; who[k] = "${a.by} · ${shortTime(a.at)}" }
        } catch (e: Exception) { error = e.friendly() }
    }

    val blocks = preview?.second ?: run?.blocks
    val title = preview?.first ?: run?.name ?: "Checklist"
    val result = remember(blocks, answers.toMap(), run?.item) {
        blocks?.let { Checklist.evaluate(it, run?.item ?: JsonObject(emptyMap()), answers.toMap()) }
    }

    // Typed but not sent yet; one at a time, so a quick second answer never arrives before the first
    val unsent = remember { mutableMapOf<String, JsonElement>() }
    val sending = remember { kotlinx.coroutines.sync.Mutex() }
    // Pressing back straight after typing still saves the last answer
    androidx.compose.runtime.DisposableEffect(runId) {
        onDispose {
            val left = unsent.toMap()
            unsent.clear()
            if (runId != null && left.isNotEmpty()) kotlinx.coroutines.MainScope().launch {
                left.forEach { (k, v) -> sending.withLock { runCatching { app.api.answer(runId, k, v) } } }
            }
        }
    }

    fun save(key: String, value: JsonElement, debounce: Long = 0) {
        if (value is JsonNull || (value is JsonPrimitive && value.isString && value.content.isEmpty()) ||
            (value is JsonArray && value.isEmpty()) || (value is JsonPrimitive && value.booleanOrNull == false)) answers.remove(key)
        else answers[key] = value
        val id = runId ?: return
        pending[key]?.cancel()
        unsent[key] = value
        pending[key] = scope.launch {
            if (debounce > 0) delay(debounce)
            try {
                val r = sending.withLock {
                    unsent.remove(key)
                    app.api.answer(id, key, value)
                }
                run = r
                r.answers[key]?.let { who[key] = "${it.by} · ${shortTime(it.at)}" } ?: who.remove(key)
                error = null
            } catch (e: Exception) { error = e.friendly() }
        }
    }

    // Photo steps: the photo goes on the item, the answer remembers which one
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val key = photoFor
        val uri = cameraUri
        // After Android closed the app behind the camera, the checklist may still be loading
        if (ok && key != null && uri != null) scope.launch {
            while (run == null && error == null) delay(100)
            val r = run ?: return@launch
            app.uploads.addToItem(r.itemId, uri, video = false)
            save(key, JsonPrimitive("photo taken ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())}"))
        }
    }

    signFor?.let { key ->
        SignatureDialog(onDismiss = { signFor = null }) { name, png ->
            signFor = null
            run?.let { r ->
                val f = java.io.File(context.cacheDir, "signature-${System.currentTimeMillis()}.png")
                f.writeBytes(png)
                app.uploads.addToItem(r.itemId, android.net.Uri.fromFile(f), video = false)
            }
            save(key, JsonPrimitive("Signed by $name · ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())}"))
        }
    }

    Page(title, onBack = onBack) {
        if (preview != null) NoteBox("Trying it out: answers here aren't saved.")
        ErrorBox(error)
        val r = result ?: return@Page Loading()
        Row(verticalAlignment = Alignment.CenterVertically) {
            LinearProgressIndicator(progress = { if (r.total == 0) 1f else r.answered.toFloat() / r.total },
                modifier = Modifier.weight(1f))
            Text("  ${r.answered} of ${r.total}", style = MaterialTheme.typography.labelLarge)
        }
        // With nothing marked required, a checklist is done once every step is answered
        val anyRequired = r.rows.any { it.kind == "step" && it.required }
        if (r.complete && r.total > 0 && (anyRequired || r.answered == r.total)) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
            Text(if (anyRequired) "  Everything required is done" else "  All done", color = MaterialTheme.colorScheme.primary)
        }
        for (row in r.rows) {
            val indent = Modifier.padding(start = (row.depth * 16).dp)
            when (row.kind) {
                "heading" -> Text(row.label, style = MaterialTheme.typography.titleMedium, modifier = indent.padding(top = 8.dp))
                "round" -> Text(row.label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                    modifier = indent.padding(top = 6.dp))
                else -> {
                    val block = Checklist.find(blocks!!, row.block) ?: continue
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium, modifier = indent) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            StepInput(row, block, answers[row.key], onPhoto = {
                                photoFor = row.key
                                cameraUri(context, "jpg").also { cameraUri = it; takePhoto.launch(it) }
                            }, onSign = { signFor = row.key }) { v, debounce -> save(row.key, v, debounce) }
                            block.s("help")?.takeIf { it.isNotBlank() }?.let { Muted(it) }
                            who[row.key]?.let { if (answers.containsKey(row.key)) Text(it, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepInput(row: Checklist.Row, block: JsonObject, value: JsonElement?, onPhoto: () -> Unit,
                      onSign: () -> Unit, onChange: (JsonElement, Long) -> Unit) {
    val label = row.label + if (row.required) " *" else ""
    val current = (value as? JsonPrimitive)?.contentOrNull ?: ""
    when (block.s("input")) {
        // One thing to tap and to read out: the box and its text together
        "check" -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable((value as? JsonPrimitive)?.booleanOrNull == true,
                role = androidx.compose.ui.semantics.Role.Checkbox) { onChange(JsonPrimitive(it), 0) }) {
            Checkbox(checked = (value as? JsonPrimitive)?.booleanOrNull == true, onCheckedChange = null)
            Text(label, Modifier.weight(1f))
        }
        "yes_no" -> {
            Text(label)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("yes" to "Yes", "no" to "No").forEach { (k, l) ->
                    FilterChip(current == k, { onChange(if (current == k) JsonNull else JsonPrimitive(k), 0) }, { Text(l) })
                }
            }
        }
        "number" -> {
            var text by remember(row.key) { mutableStateOf(current) }
            val min = block.d("min")
            val max = block.d("max")
            val n = text.toDoubleOrNull()
            fun fits(v: Double?) = v != null && (min == null || v >= min) && (max == null || v <= max)
            val wrong = text.isNotEmpty() && !fits(n)
            OutlinedTextField(text, { t ->
                text = numberText(t, minus = true)
                val v = text.toDoubleOrNull()
                // A number that isn't allowed takes the earlier one away: what's saved is never something else than what's shown
                onChange(if (v != null && fits(v)) JsonPrimitive(v) else JsonNull, 600)
            }, label = { Text(label) }, singleLine = true, isError = wrong,
                suffix = block.s("unit")?.takeIf { it.isNotBlank() }?.let { u -> { Text(u) } },
                supportingText = if (wrong || min != null || max != null) ({
                    Text(listOfNotNull(if (wrong) "Not saved" else null, min?.let { "at least ${it.clean()}" },
                        max?.let { "at most ${it.clean()}" }).joinToString(", "))
                }) else null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
        }
        "choice" -> {
            Text(label)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                block["options"]?.jsonArray?.forEach { o ->
                    val opt = o.jsonPrimitive.content
                    FilterChip(current == opt, { onChange(if (current == opt) JsonNull else JsonPrimitive(opt), 0) }, { Text(opt) })
                }
            }
        }
        "multi" -> {
            val chosen = (value as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet()
            Text(label)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                block["options"]?.jsonArray?.forEach { o ->
                    val opt = o.jsonPrimitive.content
                    FilterChip(opt in chosen, {
                        val next = if (opt in chosen) chosen - opt else chosen + opt
                        onChange(JsonArray(next.map { JsonPrimitive(it) }), 0)
                    }, { Text(opt) })
                }
            }
        }
        "photo" -> Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label)
                if (current.isNotBlank()) Muted("✓ $current (on the item's photos)")
            }
            IconButton(onClick = onPhoto) { Icon(Icons.Outlined.PhotoCamera, "Take the photo") }
        }
        "signature" -> Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label)
                if (current.isNotBlank()) Muted("✓ $current")
            }
            TextButton(onClick = onSign) { Text(if (current.isBlank()) "Sign" else "Sign again") }
        }
        "date" -> {
            var text by remember(row.key) { mutableStateOf(current) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(text, { t ->
                    text = t.take(10)
                    if (Regex("""\d{4}-\d{2}-\d{2}""").matches(text)) onChange(JsonPrimitive(text), 300)
                    else if (text.isEmpty()) onChange(JsonNull, 300)
                }, label = { Text(label) }, placeholder = { Text("YYYY-MM-DD") }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    text = java.time.LocalDate.now().toString(); onChange(JsonPrimitive(text), 0)
                }) { Text("Today") }
            }
        }
        else -> {
            var text by remember(row.key) { mutableStateOf(current) }
            LongTextField(text, { text = it; onChange(if (it.isBlank()) JsonNull else JsonPrimitive(it), 800) },
                label = label, minLines = 1, maxHeight = 200.dp)
        }
    }
}

private fun Double.clean() = if (this % 1.0 == 0.0) toLong().toString() else toString()

// Picking a template for an item ---------------------------------------------------------------------

@Composable
fun TemplatePicker(app: WireTrackApp, canCreate: Boolean, onNew: () -> Unit, onDismiss: () -> Unit,
                   onPick: (ChecklistTemplate) -> Unit) {
    var templates by remember { mutableStateOf<List<ChecklistTemplate>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { try { templates = app.api.templates() } catch (e: Exception) { error = e.friendly() } }
    AlertDialog(properties = keepOpen, 
        onDismissRequest = onDismiss,
        title = { Text("Add a checklist") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScrollCompat()) {
                ErrorBox(error)
                if (canCreate) ListItem(headlineContent = { Text("+ New checklist", color = MaterialTheme.colorScheme.primary) },
                    supportingContent = { Text("Build one now; it's saved for next time too") },
                    modifier = Modifier.clickable { onNew() })
                templates?.forEach { t ->
                    ListItem(headlineContent = { Text(t.name) },
                        supportingContent = t.description.takeIf { it.isNotBlank() }?.let { { Text(it, maxLines = 2) } },
                        modifier = Modifier.clickable { onPick(t) })
                }
                if (templates?.isEmpty() == true) Muted("No checklists yet.")
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** All templates, from More. */
@Composable
fun TemplatesScreen(app: WireTrackApp, canEdit: Boolean, open: (Sub) -> Unit, onBack: () -> Unit) {
    var templates by remember { mutableStateOf<List<ChecklistTemplate>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { try { templates = app.api.templates() } catch (e: Exception) { error = e.friendly() } }
    Page("Checklists", onBack = onBack, actions = {
        if (canEdit) IconButton(onClick = { open(Sub.Template(null, null)) }) { Icon(Icons.Outlined.Add, "New checklist") }
    }) {
        
        ErrorBox(error)
        if (canEdit) BigButton("New checklist", { open(Sub.Template(null, null)) })
        val list = templates ?: return@Page Loading()
        list.forEach { t ->
            ListItem(headlineContent = { Text(t.name) },
                supportingContent = { Text(listOfNotNull(t.description.ifBlank { null }, "version ${t.version}",
                    if (t.used > 0) "used ${t.used}×" else null).joinToString(" · ")) },
                modifier = Modifier.clickable { open(Sub.Template(t.id, null)) })
        }
    }
}



/** A finger signature with the signer's name. Gives back the name and the drawing as a PNG. */
@Composable
private fun SignatureDialog(onDismiss: () -> Unit, onDone: (String, ByteArray) -> Unit) {
    val strokes = remember { androidx.compose.runtime.mutableStateListOf<List<androidx.compose.ui.geometry.Offset>>() }
    var current by remember { mutableStateOf<List<androidx.compose.ui.geometry.Offset>>(emptyList()) }
    var name by remember { mutableStateOf("") }
    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val ink = MaterialTheme.colorScheme.onSurface
    androidx.compose.material3.AlertDialog(properties = keepOpen, onDismissRequest = onDismiss, title = { Text("Signature") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name of the person signing") }, singleLine = true)
                androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(180.dp)
                    .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.medium)
                    .border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
                    .onSizeChanged { size = it }
                    .pointerInput(Unit) {
                        detectDragGestures(onDragStart = { current = listOf(it) },
                            onDragEnd = { strokes.add(current); current = emptyList() }) { change, _ ->
                            current = current + change.position
                        }
                    }) {
                    (strokes + listOf(current)).forEach { pts ->
                        for (i in 1 until pts.size) drawLine(ink, pts[i - 1], pts[i], strokeWidth = 5f,
                            cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    }
                }
                Row {
                    Muted("Sign with a finger above.")
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { strokes.clear() }) { Text("Clear") }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && strokes.isNotEmpty(), onClick = {
                // Black ink on white, whatever the theme, so it prints and reads like paper
                val w = size.width.coerceAtLeast(1); val h = size.height.coerceAtLeast(1)
                val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bmp)
                canvas.drawColor(android.graphics.Color.WHITE)
                val paint = android.graphics.Paint().apply {
                    color = android.graphics.Color.BLACK; strokeWidth = 5f; strokeCap = android.graphics.Paint.Cap.ROUND
                    isAntiAlias = true
                }
                strokes.forEach { pts -> for (i in 1 until pts.size) canvas.drawLine(pts[i - 1].x, pts[i - 1].y, pts[i].x, pts[i].y, paint) }
                val out = java.io.ByteArrayOutputStream()
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                onDone(name.trim(), out.toByteArray())
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
