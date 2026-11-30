package io.github.justinmarxgit.wiretrack.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Look
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch

private val TAB_NAMES = mapOf("tickets" to "Tickets", "inventory" to "Inventory", "sites" to "Sites", "plan" to "Plan", "time" to "Time",
    "more" to "More")

/** Colours, text, size and layout for the signed-in person. Changes show straight away and follow them to every phone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LookScreen(app: WireTrackApp, isAdmin: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val look by app.looks.look.collectAsState()
    var importing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var hex by remember(look.primary) { mutableStateOf(look.primary) }
    fun set(change: Look.() -> Look) = app.looks.setLook(look.change())

    if (importing) {
        var text by remember { mutableStateOf("") }
        AlertDialog(properties = keepOpen, onDismissRequest = { importing = false }, title = { Text("Use a shared look") },
            text = { LongTextField(text, { text = it }, label = "Paste the look here", minLines = 4) },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { app.looks.importLook(text) }
                        .onSuccess { importing = false; message = "Look applied." }
                        .onFailure { error = "That isn't a WireTrack look." ; importing = false }
                }) { Text("Use it") }
            },
            dismissButton = { TextButton(onClick = { importing = false }) { Text("Cancel") } })
    }

    Page("Look and layout", onBack = onBack) {
        Preview(look)
        message?.let { NoteBox(it) }
        ErrorBox(error)

        Text("Light or dark", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("auto" to "Like the phone", "light" to "Light", "dark" to "Dark").forEach { (k, label) ->
                FilterChip(selected = look.theme == k, onClick = { set { copy(theme = k) } }, label = { Text(label) })
            }
        }

        Text("Colour", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PALETTES.forEach { (name, color) ->
                Swatch(color, name.replaceFirstChar { it.uppercase() }.replace("Contrast", "High contrast"),
                    look.palette == name) { set { copy(palette = name) } }
            }
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                Swatch(MaterialTheme.colorScheme.primary.takeIf { look.palette == "phone" } ?: Color(0xFF6750A4),
                    "Phone's colours", look.palette == "phone") { set { copy(palette = "phone") } }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(hex, { hex = it }, label = { Text("Your own colour (#RRGGBB)") }, singleLine = true,
                modifier = Modifier.weight(1f))
            Button(enabled = parseColor(hex) != null, onClick = { set { copy(palette = "custom", primary = hex.trim()) } }) {
                Text("Use")
            }
        }
        val scheme = MaterialTheme.colorScheme
        val ratio = minOf(contrast(scheme.primary, scheme.onPrimary), contrast(scheme.primary, scheme.background))
        if (ratio < 3.0) NoteBox("This colour is hard to read on buttons or against the background, especially in sunlight. " +
            "Try a darker one (or a lighter one in dark mode).")

        HorizontalDivider()
        Text("Text", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("system" to "Phone's font", "atkinson" to "Atkinson (easy to read)", "lexend" to "Lexend",
                "mono" to "JetBrains Mono", "serif" to "Serif").forEach { (k, label) ->
                FilterChip(selected = look.font == k, onClick = { set { copy(font = k) } },
                    label = { Text(label, fontFamily = fontFor(k)) })
            }
        }
        Text("Text size: ${(look.textScale * 100).toInt()}%")
        Slider(value = look.textScale, onValueChange = { set { copy(textScale = (it * 20).toInt() / 20f) } },
            valueRange = 0.85f..1.5f, steps = 12)
        ToggleRow("Bolder text", look.boldText) { set { copy(boldText = it) } }

        HorizontalDivider()
        Text("Size of everything", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("compact" to "Compact", "comfortable" to "Comfortable", "large" to "Gloves (extra large)").forEach { (k, label) ->
                FilterChip(selected = look.size == k, onClick = { set { copy(size = k) } }, label = { Text(label) })
            }
        }
        Text("Rounded corners: ${look.corners}")
        Slider(value = look.corners.toFloat(), onValueChange = { set { copy(corners = it.toInt()) } }, valueRange = 0f..28f)

        HorizontalDivider()
        Text("Bottom tabs", style = MaterialTheme.typography.titleSmall)
        Muted("Tick the tabs you use and put them in your order. The first one opens when the app starts.")
        val order = (look.tabs + Look.DEFAULT_TABS.filter { it !in look.tabs }).distinct()
        order.forEachIndexed { i, key ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = key in look.tabs, enabled = key != "more", onCheckedChange = { on ->
                    set { copy(tabs = if (on) order.filter { it in tabs || it == key } else tabs - key) }
                })
                Text(TAB_NAMES[key] ?: key, Modifier.weight(1f))
                IconButton(enabled = i > 0, onClick = {
                    val m = order.toMutableList(); m.add(i - 1, m.removeAt(i)); set { copy(tabs = m.filter { it in tabs }) }
                }) { Icon(Icons.Outlined.ArrowUpward, "Move up") }
                IconButton(enabled = i < order.size - 1, onClick = {
                    val m = order.toMutableList(); m.add(i + 1, m.removeAt(i)); set { copy(tabs = m.filter { it in tabs }) }
                }) { Icon(Icons.Outlined.ArrowDownward, "Move down") }
            }
        }

        HorizontalDivider()
        Text("Lists", style = MaterialTheme.typography.titleSmall)
        ToggleRow("Photos in inventory lists", look.photosInLists) { set { copy(photosInLists = it) } }
        ToggleRow("Site on ticket cards", look.ticketCardSite) { set { copy(ticketCardSite = it) } }
        ToggleRow("Who it's assigned to on ticket cards", look.ticketCardAssignee) { set { copy(ticketCardAssignee = it) } }
        ToggleRow("PDF scroll bar on the left", look.scrollbarLeft) { set { copy(scrollbarLeft = it) } }

        HorizontalDivider()
        Text("Share and reset", style = MaterialTheme.typography.titleSmall)
        OutlinedButton(onClick = {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("WireTrack look", app.looks.exportLook()))
            message = "Copied. Send it to someone; they paste it under Use a shared look."
        }, modifier = Modifier.fillMaxWidth()) { Text("Copy my look") }
        OutlinedButton(onClick = { importing = true }, modifier = Modifier.fillMaxWidth()) { Text("Use a shared look") }
        if (isAdmin) OutlinedButton(onClick = {
            scope.launch {
                try { app.looks.makeDefault(look); message = "Everyone who hasn't picked their own look now gets this one." }
                catch (e: Exception) { error = e.friendly() }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Make this everyone's default") }
        TextButton(onClick = { app.looks.resetLook(); message = "Back to the standard look." }) { Text("Reset to the standard look") }
    }
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { onChange(!value) }) {
        Text(label, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable
private fun Swatch(color: Color, label: String, selected: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable(onClick = onClick)) {
        Box(Modifier.size(48.dp).background(color, CircleShape)
            .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.onSurface else
                MaterialTheme.colorScheme.outlineVariant, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Outlined.Check, null, tint = if (contrast(color, Color.White) > 3) Color.White else Color.Black)
        }
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

/** A small ticket card and button, drawn with the look being edited. */
@Composable
private fun Preview(look: Look) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("20261129-3", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text("DB board tripping", style = MaterialTheme.typography.titleMedium)
            Muted(listOfNotNull("Smith House".takeIf { look.ticketCardSite }, "Sam".takeIf { look.ticketCardAssignee },
                "2 photos").joinToString(" · "))
            Button(onClick = {}) { Text("Start timer") }
        }
    }
}
