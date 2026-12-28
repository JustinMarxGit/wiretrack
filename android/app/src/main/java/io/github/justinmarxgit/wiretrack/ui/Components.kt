package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.composed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Screen with a title bar, an optional back arrow and scrolling content sized for one-handed use. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = { actions() },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

/** Main action: full width, tall enough for gloves, shows progress while busy. */
@Composable
fun BigButton(text: String, onClick: () -> Unit, busy: Boolean = false, enabled: Boolean = true,
              modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        enabled = enabled && !busy,
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
        else Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
fun SecondButton(text: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Text(text, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    keyboard: KeyboardType = KeyboardType.Text,
    done: (() -> Unit)? = null,
    supporting: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        supportingText = supporting?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = if (done != null) ImeAction.Done else ImeAction.Next,
            autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { done?.invoke() }),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun PasswordField(value: String, onChange: (String) -> Unit, label: String = "Password", done: (() -> Unit)? = null,
                  supporting: String? = null) {
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        supportingText = supporting?.let { { Text(it) } },
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { shown = !shown }) {
                Icon(if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = if (shown) "Hide password" else "Show password")
            }
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,
            imeAction = if (done != null) ImeAction.Done else ImeAction.Next),
        keyboardActions = KeyboardActions(onDone = { done?.invoke() }),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun ErrorBox(message: String?) {
    if (message == null) return
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Spacer(Modifier.width(12.dp))
            Text(message, color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

@Composable
fun NoteBox(message: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Text(message, Modifier.fillMaxWidth().padding(14.dp), color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

@Composable
fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun Muted(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}


/** Dialogs stay open when the screen outside them is tapped, so typed text isn't lost by a slip. */
val keepOpen = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false)

/** "Your unsaved text is back", with a way to start over. */
@Composable
fun DraftHint(shown: Boolean, onDiscard: () -> Unit) {
    var gone by remember { mutableStateOf(false) }
    if (!shown || gone) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Your unsaved text from last time is back.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
        androidx.compose.material3.TextButton(onClick = { gone = true; onDiscard() }) { Text("Start over") }
    }
}

/**
 * A stripe on the right while something scrolls: how far down you are and how much there is.
 * Put it before verticalScroll, so it stays put while the content moves.
 */
fun Modifier.scrollbar(state: androidx.compose.foundation.ScrollState, color: androidx.compose.ui.graphics.Color,
                       width: androidx.compose.ui.unit.Dp = 4.dp, inset: androidx.compose.ui.unit.Dp = 0.dp): Modifier =
    composed {
        // Always there when the text is longer than the box; stronger while scrolling
        val alpha by androidx.compose.animation.core.animateFloatAsState(if (state.isScrollInProgress) 0.9f else 0.4f,
            label = "scrollbar")
        drawWithContent {
            drawContent()
            if (state.maxValue > 0 && state.maxValue != Int.MAX_VALUE) {
                val view = size.height
                val bar = (view * view / (view + state.maxValue)).coerceAtLeast(24.dp.toPx())
                val y = (view - bar) * state.value / state.maxValue
                val w = width.toPx()
                drawRoundRect(color.copy(alpha = alpha), topLeft = androidx.compose.ui.geometry.Offset(size.width + inset.toPx() - w, y),
                    size = androidx.compose.ui.geometry.Size(w, bar), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w / 2))
            }
        }
    }

/**
 * A text box for longer text: outlined like the others, a fixed most-height, the text scrolls inside it, and a stripe
 * on the right shows where you are.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LongTextField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, label: String? = null,
                  placeholder: String? = null, minLines: Int = 3, maxHeight: androidx.compose.ui.unit.Dp = 240.dp,
                  textStyle: androidx.compose.ui.text.TextStyle? = null) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val scroll = rememberScrollState()
    val colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors()
    val stripe = MaterialTheme.colorScheme.primary
    androidx.compose.foundation.text.BasicTextField(
        value = value, onValueChange = onChange, minLines = minLines,
        // Its name goes along for screen readers, as in Material's own text boxes
        modifier = modifier.fillMaxWidth().then(if (label != null) Modifier.semantics(mergeDescendants = true) {} else Modifier),
        textStyle = (textStyle ?: MaterialTheme.typography.bodyLarge).copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
        interactionSource = interaction,
        decorationBox = { inner ->
            androidx.compose.material3.OutlinedTextFieldDefaults.DecorationBox(
                value = value,
                innerTextField = {
                    Box(Modifier.heightIn(max = maxHeight).scrollbar(scroll, stripe, inset = 10.dp).verticalScroll(scroll)) { inner() }
                },
                enabled = true, singleLine = false, visualTransformation = VisualTransformation.None,
                interactionSource = interaction, colors = colors,
                label = label?.let { { Text(it) } }, placeholder = placeholder?.let { { Text(it) } },
                container = {
                    androidx.compose.material3.OutlinedTextFieldDefaults.Container(enabled = true, isError = false,
                        interactionSource = interaction, colors = colors)
                },
            )
        },
    )
}

/**
 * What screens last showed, kept while the app runs. Going back to a screen shows it straight away (and at the same
 * scroll position) while it refreshes, instead of starting empty and jumping to the top.
 */
object ScreenCache {
    private val map = object : LinkedHashMap<String, Any?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any?>?) = size > 120
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> get(key: String): T? = synchronized(map) { map[key] as T? }
    fun put(key: String, value: Any?) = synchronized(map) { if (value == null) map.remove(key) else map[key] = value }
    fun clear() = synchronized(map) { map.clear() }
}

/** A state that starts from the last thing shown under [key] and keeps the cache up to date. */
@Composable
fun <T> rememberCached(key: String, initial: T? = null): androidx.compose.runtime.MutableState<T?> {
    val state = remember(key) { mutableStateOf(ScreenCache.get<T>(key) ?: initial) }
    androidx.compose.runtime.LaunchedEffect(key) {
        androidx.compose.runtime.snapshotFlow { state.value }.collect { ScreenCache.put(key, it) }
    }
    return state
}

// Header cards and icon actions (the same on tickets, items and sites) ------------------------------------

/** The top of a page: what it is, apart from everything below. */
@Composable
fun HeaderCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** A row of icon actions under the header, then a clear break before the rest of the page. */
@Composable
fun ActionRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, content = content)
    HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.outlineVariant)
}

/** A small rounded label with an icon, on a page's header card; tappable when there's more behind it. */
@Composable
fun InfoChip(icon: ImageVector, text: String, tint: Color? = null,
                     onClick: (() -> Unit)? = null) {
    Surface(onClick = onClick ?: {}, enabled = onClick != null, color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.small) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(16.dp), tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

/** An icon button that says what it does when held. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionIcon(label: String, icon: ImageVector, tint: Color? = null,
                       onClick: () -> Unit) {
    TooltipBox(TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above), tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState()) {
        FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(52.dp)) {
            Icon(icon, label, tint = tint ?: LocalContentColor.current)
        }
    }
}


// Not losing work, and not deleting by accident ---------------------------------------------------------

/**
 * Going back from a form with changes in it asks first. [now]: everything that can be changed; it's compared with how
 * it was when the form became [ready] (and again when [saved] changes), or with [start] when that's given. Returns what the back arrow should do.
 */
@Composable
fun guardedBack(ready: Boolean, now: Any?, saved: Any? = null, start: Any? = null, onBack: () -> Unit): () -> Unit {
    var first by remember { mutableStateOf<Any?>(null) }
    var asking by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(ready, saved) { first = if (ready) start ?: now else null }
    val changed = ready && first != null && first != now
    androidx.activity.compose.BackHandler(enabled = changed) { asking = true }
    if (asking) androidx.compose.material3.AlertDialog(onDismissRequest = { asking = false },
        title = { Text("Leave without saving?") },
        text = { Text("What you changed here will be lost.") },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { asking = false; onBack() }) {
            Text("Leave", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { asking = false }) { Text("Keep editing") } })
    return { if (changed) asking = true else onBack() }
}

/** Deletes on the second tap, so a slip of the thumb doesn't. */
@Composable
fun DeleteButton(label: String, sure: String = "Tap again to delete", enabled: Boolean = true, onDelete: () -> Unit) {
    var asked by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(asked) { if (asked) { kotlinx.coroutines.delay(5000); asked = false } }
    androidx.compose.material3.TextButton(enabled = enabled, onClick = { if (asked) { asked = false; onDelete() } else asked = true }) {
        Text(if (asked) sure else label, color = MaterialTheme.colorScheme.error)
    }
}

/** What's left of typing in a number box. A comma is a decimal point too: many keyboards only offer that one. */
fun numberText(s: String, minus: Boolean = false) =
    s.replace(',', '.').filter { it in '0'..'9' || it == '.' || (minus && it == '-') }

private val COLOUR_NAMES = mapOf("#E8A10F" to "Amber", "#1565C0" to "Blue", "#2E7D32" to "Green", "#8E244D" to "Dark red",
    "#6A1B9A" to "Purple", "#00838F" to "Teal", "#D84315" to "Orange", "#6B6A64" to "Grey")

/** A round colour to pick, big enough for a thumb and named for screen readers. */
@Composable
fun Swatch(hex: String, chosen: Boolean, onPick: () -> Unit) {
    Box(Modifier.size(48.dp).selectable(chosen, role = Role.RadioButton, onClick = onPick)
        .semantics { contentDescription = COLOUR_NAMES[hex.uppercase()] ?: hex }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(32.dp).background(hexColor(hex), CircleShape), contentAlignment = Alignment.Center) {
            if (chosen) Text("✓", color = Color.White)
        }
    }
}
