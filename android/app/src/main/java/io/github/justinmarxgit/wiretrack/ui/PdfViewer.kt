package io.github.justinmarxgit.wiretrack.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import io.github.justinmarxgit.wiretrack.ui.keepOpen
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.ItemDocument
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.util.concurrent.Executors

@kotlinx.serialization.Serializable
data class PdfText(val pages: List<String> = emptyList())

/**
 * Draws PDF pages only when they come into view, a few at a time, and keeps the last few ready.
 * Android's PDF engine can only do one page at a time, so everything goes through one thread.
 */
private class PdfPages(file: File, val width: Int) {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(fd)
    private val lock = Mutex()
    private val cache = object : LruCache<Int, Bitmap>(4) {}
    val count = renderer.pageCount
    /** Each page's height divided by its width, read once up front (cheap: no drawing). */
    val ratios: List<Float> = (0 until count).map { i -> renderer.openPage(i).use { it.height.toFloat() / it.width } }

    suspend fun page(i: Int): Bitmap = cache.get(i) ?: lock.withLock {
        cache.get(i) ?: withContext(thread) {
            renderer.openPage(i).use { p ->
                val bmp = Bitmap.createBitmap(width, (width * p.height.toFloat() / p.width).toInt().coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }.also { cache.put(i, it) }
    }

    /** On the drawing thread, so it waits for a page that's still being drawn. */
    fun close() = executor.execute {
        runCatching { renderer.close() }
        runCatching { fd.close() }
        cache.evictAll()
    }

    companion object {
        private val executor = Executors.newSingleThreadExecutor()
        val thread = executor.asCoroutineDispatcher()
    }
}

/**
 * PDFs open right here: scroll through the pages, pinch with two fingers (or double-tap) to zoom, drag sideways
 * when zoomed in. url: a PDF the server makes on request (a job report) instead of a stored document.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfScreen(app: WireTrackApp, docId: String, title: String, onBack: () -> Unit, url: String? = null) {
    val context = LocalContext.current
    // Where the server reads out the text: a document, or the job report made on request
    val textPath = if (url == null) "/api/documents/$docId/text"
        else "/api" + url.substringAfter("/api").replace("/report.pdf", "/report.txt")
    var file by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(docId) {
        try {
            file = if (url != null) withContext(Dispatchers.IO) {
                // Named after the title (the job report: "Job 20261130-1 - DB board tripping"), so sharing keeps the name
                val safe = title.filter { it.isLetterOrDigit() || it in " -_.,()" }.trim().ifBlank { "document" }
                val out = File(File(context.cacheDir, "media/$docId").apply { mkdirs() }, "$safe.pdf")
                app.api.client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("The PDF couldn't be made (${r.code}).")
                    out.outputStream().use { r.body.byteStream().copyTo(it) }
                }
                out
            } else download(context, app, ItemDocument(docId, title, contentType = "application/pdf", size = -1))
        } catch (e: Exception) { error = "This PDF can't be shown: ${e.friendly()}" }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text(title) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            actions = {
                file?.let { f ->
                    IconButton(onClick = {
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/pdf")
                            .putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, title)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Send $title"))
                    }) { Icon(Icons.Outlined.Share, "Send") }
                }
            })
    }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().background(Color(0xFF3A3A3A))) {
            val f = file
            when {
                error != null -> Box(Modifier.padding(16.dp)) { ErrorBox(error) }
                f == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                    // Drawn a bit wider than the screen so text stays sharp when zoomed in
                    val px = (constraints.maxWidth * 3 / 2).coerceAtMost(1800)
                    val pages by produceState<PdfPages?>(null, f) {
                        value = runCatching { withContext(PdfPages.thread) { PdfPages(f, px) } }
                            .onFailure { error = "This PDF can't be shown: ${it.friendly()}" }.getOrNull()
                    }
                    val doc = pages
                    DisposableEffect(doc) { onDispose { doc?.close() } }
                    if (doc == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                    else Pages(app, doc, title, textPath)
                }
            }
        }
    }
}

@Composable
private fun Pages(app: WireTrackApp, doc: PdfPages, title: String, textPath: String) {
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val look by app.looks.look.collectAsState()
    var scale by remember { mutableStateOf(1f) }
    var shift by remember { mutableStateOf(0f) }
    var choosing by remember { mutableStateOf(false) }
    var showText by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<Int?>(null) }
    var snipping by remember { mutableStateOf(false) }
    val page by remember { derivedStateOf { list.firstVisibleItemIndex + 1 } }
    if (snipping) { SnipPage(app, doc, page, title, onDone = { snipping = false }); return }
    if (choosing) GoToPage(page, doc.count, onDismiss = { choosing = false }) { p ->
        choosing = false; scope.launch { list.scrollToItem(p - 1) }
    }
    if (showText) PageText(app, textPath, page, doc.count, title, onDismiss = { showText = false })
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth.toFloat()
        val height = constraints.maxHeight.toFloat()
        fun clampShift(x: Float) = x.coerceIn(-(width * (scale - 1)) / 2, (width * (scale - 1)) / 2)
        LazyColumn(state = list, contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize()
                // Two fingers zoom; one finger is left to the list (scrolling), and moves sideways when zoomed in
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.size > 1) {
                                scale = (scale * event.calculateZoom()).coerceIn(1f, 4f)
                                shift = clampShift(shift + event.calculatePan().x)
                                event.changes.forEach { it.consume() }
                            } else if (scale > 1f) {
                                shift = clampShift(shift + event.calculatePan().x)
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        if (scale > 1f) { scale = 1f; shift = 0f } else scale = 2f
                    })
                }
                .graphicsLayer(scaleX = scale, scaleY = scale, translationX = shift)) {
            items(doc.count) { i -> PdfPage(doc, i) }
        }

        // The scroll bar: drag it to move through the document; it shows the page while dragging
        if (doc.count > 1) {
            val thumbH = (height / doc.count).coerceIn(56f, height / 3)
            val progress = if (doc.count > 1) (list.firstVisibleItemIndex.toFloat() / (doc.count - 1)).coerceIn(0f, 1f) else 0f
            val thumbY = (dragging?.let { (it - 1f) / (doc.count - 1) } ?: progress) * (height - thumbH)
            val side = if (look.scrollbarLeft) Alignment.TopStart else Alignment.TopEnd
            Box(Modifier.align(side).width(28.dp).fillMaxHeight()
                .pointerInput(doc.count) {
                    fun pageAt(y: Float) = (((y - thumbH / 2) / (size.height - thumbH)).coerceIn(0f, 1f) * (doc.count - 1)).roundToInt() + 1
                    detectVerticalDragGestures(
                        onDragStart = { o -> dragging = pageAt(o.y); scope.launch { list.scrollToItem(dragging!! - 1) } },
                        onDragEnd = { dragging = null }, onDragCancel = { dragging = null }) { change, _ ->
                        val p = pageAt(change.position.y)
                        if (p != dragging) { dragging = p; scope.launch { list.scrollToItem(p - 1) } }
                        change.consume()
                    }
                }) {
                Box(Modifier.align(if (look.scrollbarLeft) Alignment.TopStart else Alignment.TopEnd)
                    .padding(horizontal = 4.dp).offset { IntOffset(0, thumbY.roundToInt()) }
                    .width(if (dragging != null) 10.dp else 6.dp).height(with(LocalDensity.current) { thumbH.toDp() })
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = if (dragging != null) 1f else 0.75f), MaterialTheme.shapes.small))
            }
            dragging?.let { p ->
                Surface(color = Color.Black.copy(alpha = 0.75f), shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.align(if (look.scrollbarLeft) Alignment.TopStart else Alignment.TopEnd)
                        .padding(horizontal = 40.dp).offset { IntOffset(0, (thumbY + thumbH / 2 - 60).roundToInt().coerceAtLeast(0)) }) {
                    Text("Page $p", color = Color.White, style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                }
            }
        }

        // Bottom: the page counter (tap to pick a page) and Text (to copy from this page)
        Row(Modifier.align(Alignment.BottomCenter).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(color = Color.Black.copy(alpha = 0.7f), shape = MaterialTheme.shapes.small, onClick = { choosing = true }) {
                Text("Page $page of ${doc.count} ▾", color = Color.White, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            }
            Surface(color = Color.Black.copy(alpha = 0.7f), shape = MaterialTheme.shapes.small, onClick = { showText = true }) {
                Text("Copy text", color = Color.White, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            }
            Surface(color = Color.Black.copy(alpha = 0.7f), shape = MaterialTheme.shapes.small, onClick = { snipping = true }) {
                Text("Snip", color = Color.White, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            }
        }
    }
}

/** Jump to a page: slide, or type its number. */
@Composable
private fun GoToPage(current: Int, count: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var pick by remember { mutableStateOf(current.toFloat()) }
    var typed by remember { mutableStateOf(current.toString()) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Go to page") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Page ${pick.roundToInt()} of $count", style = MaterialTheme.typography.titleMedium)
                Slider(value = pick, onValueChange = { pick = it; typed = it.roundToInt().toString() }, valueRange = 1f..count.toFloat(),
                    steps = (count - 2).coerceIn(0, 200))
                OutlinedTextField(typed, { v -> typed = v.filter(Char::isDigit).take(5)
                    typed.toIntOrNull()?.takeIf { it in 1..count }?.let { pick = it.toFloat() } },
                    label = { Text("Page number") }, singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            }
        },
        confirmButton = { TextButton(onClick = { onGo(pick.roundToInt().coerceIn(1, count)) }) { Text("Go") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** The text of one page, to select and copy (or copy all of it). Read by the server, so it needs signal. */
@Composable
private fun PageText(app: WireTrackApp, path: String, start: Int, count: Int, title: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var pages by remember { mutableStateOf<List<String>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf(start) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(path) {
        try { pages = app.api.get<PdfText>(path).pages } catch (e: Exception) { error = e.friendly() }
    }
    val text = pages?.getOrNull(page - 1).orEmpty()
    AlertDialog(onDismissRequest = onDismiss, properties = keepOpen,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Page $page", Modifier.weight(1f))
                IconButton(enabled = page > 1, onClick = { page--; copied = false }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Previous page") }
                IconButton(enabled = page < count, onClick = { page++; copied = false }) { Icon(Icons.AutoMirrored.Outlined.ArrowForward, "Next page") }
            }
        },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                ErrorBox(error)
                when {
                    pages == null && error == null -> CircularProgressIndicator()
                    pages != null && text.isBlank() -> Muted("This page has no text to copy. It's probably a scan (a picture of the page).")
                    else -> {
                        Muted("Press and hold to select part of it, or copy the whole page.")
                        SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("$title page $page", text))
                copied = true
            }) { Text(if (copied) "Copied" else "Copy page") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}

@Composable
private fun PdfPage(doc: PdfPages, i: Int) {
    val bmp by produceState<Bitmap?>(null, i) { value = runCatching { doc.page(i) }.getOrNull() }
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).aspectRatio(1f / doc.ratios[i]).background(Color.White),
        contentAlignment = Alignment.Center) {
        val b = bmp
        if (b == null) CircularProgressIndicator()
        else Image(b.asImageBitmap(), "Page ${i + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}


/**
 * Cut a part out of a page (drag a box over it, any width or height) and attach it as a photo to a ticket or an
 * item, e.g. the wiring diagram from a manual onto the job.
 */
@Composable
private fun SnipPage(app: WireTrackApp, doc: PdfPages, page: Int, title: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bmp by produceState<Bitmap?>(null, page) { value = runCatching { doc.page(page - 1) }.getOrNull() }
    var a by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    var b by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    var target by remember { mutableStateOf<String?>(null) }  // "ticket" or "item"
    var saved by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler { onDone() }

    fun cut(): File? {
        val src = bmp ?: return null
        val p = a ?: return null
        val q = b ?: return null
        val x0 = minOf(p.x, q.x).coerceIn(0f, src.width - 1f).toInt(); val x1 = maxOf(p.x, q.x).coerceIn(1f, src.width.toFloat()).toInt()
        val y0 = minOf(p.y, q.y).coerceIn(0f, src.height - 1f).toInt(); val y1 = maxOf(p.y, q.y).coerceIn(1f, src.height.toFloat()).toInt()
        if (x1 - x0 < 8 || y1 - y0 < 8) return null
        val out = Bitmap.createBitmap(src, x0, y0, x1 - x0, y1 - y0)
        val file = File(File(context.cacheDir, "drawn").apply { mkdirs() }, "snip-${System.currentTimeMillis()}.jpg")
        file.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        return file
    }
    fun attach(kind: String, id: String, name: String) {
        val f = cut() ?: run { error = "Drag a box over the part you want first."; return }
        val uri = android.net.Uri.fromFile(f)
        if (kind == "ticket") app.uploads.add(id, uri, video = false) else app.uploads.addToItem(id, uri, video = false)
        saved = "Added to $name as a photo."
        a = null; b = null
    }
    if (target == "ticket") TicketPickDialog(app, "Attach to which ticket?", onDismiss = { target = null }) { t ->
        target = null
        if (t == null) error = "Pick a ticket." else attach("ticket", t.id, t.number)
    }
    if (target == "item") ItemPickDialog(app, onDismiss = { target = null }) { i -> target = null; attach("item", i.id, i.name) }

    Column(Modifier.fillMaxSize().background(Color(0xFF3A3A3A))) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Snip from page $page", style = MaterialTheme.typography.titleMedium)
                Muted("Drag across the part you want. Drag again to redo it.")
                saved?.let { NoteBox(it) }
                ErrorBox(error)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = a != null && b != null, onClick = { error = null; target = "ticket" }) { Text("Attach to a ticket") }
                    TextButton(enabled = a != null && b != null, onClick = { error = null; target = "item" }) { Text("Attach to an item") }
                    TextButton(onClick = onDone) { Text("Done") }
                }
            }
        }
        val src = bmp
        if (src == null) Box(Modifier.fillMaxSize()) { CircularProgressIndicator(Modifier.align(Alignment.Center)) }
        else BoxWithConstraints(Modifier.fillMaxSize().padding(8.dp)) {
            // Where the page sits on screen, to turn finger positions into page pixels
            val boxW = constraints.maxWidth.toFloat(); val boxH = constraints.maxHeight.toFloat()
            val fit = minOf(boxW / src.width, boxH / src.height)
            val left = (boxW - src.width * fit) / 2; val top = (boxH - src.height * fit) / 2
            fun toPage(o: androidx.compose.ui.geometry.Offset) = androidx.compose.ui.geometry.Offset((o.x - left) / fit, (o.y - top) / fit)
            Image(src.asImageBitmap(), "Page $page", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            val shade = Color.Black.copy(alpha = 0.45f)
            val edge = MaterialTheme.colorScheme.primary
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize().pointerInput(src) {
                detectDragGestures(onDragStart = { o -> a = toPage(o); b = toPage(o); saved = null }) { change, _ ->
                    b = toPage(change.position)
                }
            }) {
                val p = a; val q = b
                if (p != null && q != null) {
                    val r = androidx.compose.ui.geometry.Rect(left + minOf(p.x, q.x) * fit, top + minOf(p.y, q.y) * fit,
                        left + maxOf(p.x, q.x) * fit, top + maxOf(p.y, q.y) * fit)
                    // Darken everything but the box
                    drawRect(shade, size = androidx.compose.ui.geometry.Size(size.width, r.top))
                    drawRect(shade, topLeft = androidx.compose.ui.geometry.Offset(0f, r.bottom),
                        size = androidx.compose.ui.geometry.Size(size.width, size.height - r.bottom))
                    drawRect(shade, topLeft = androidx.compose.ui.geometry.Offset(0f, r.top), size = androidx.compose.ui.geometry.Size(r.left, r.height))
                    drawRect(shade, topLeft = androidx.compose.ui.geometry.Offset(r.right, r.top),
                        size = androidx.compose.ui.geometry.Size(size.width - r.right, r.height))
                    drawRect(edge, topLeft = r.topLeft, size = r.size, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.dp.toPx()))
                }
            }
        }
    }
}

/** Pick any inventory item (to attach a snip to). */
@Composable
private fun ItemPickDialog(app: WireTrackApp, onDismiss: () -> Unit, onPick: (io.github.justinmarxgit.wiretrack.data.Item) -> Unit) {
    var q by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<io.github.justinmarxgit.wiretrack.data.Item>>(emptyList()) }
    LaunchedEffect(q) {
        if (q.isNotEmpty()) kotlinx.coroutines.delay(200)
        items = runCatching { app.api.items(mapOf("q" to q)) }.getOrDefault(emptyList()).take(40)
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Attach to which item?") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(q, { q = it }, label = { Text("Search items") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                items.forEach { i ->
                    androidx.compose.material3.ListItem(headlineContent = { Text(i.name) },
                        supportingContent = { Text(listOfNotNull(i.amount, i.serial?.let { "SN $it" }).joinToString(" · ")) },
                        modifier = Modifier.clickable { onPick(i) })
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
