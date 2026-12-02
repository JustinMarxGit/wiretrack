package io.github.justinmarxgit.wiretrack.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Item
import io.github.justinmarxgit.wiretrack.data.ItemDocument
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Serializable
data class PdfText(val pages: List<String> = emptyList())

/** Where the words are on each page (worked out by the server, with OCR for scans). */
@Serializable
data class PdfWords(val status: String = "working", val pages: List<PdfWordPage> = emptyList())

@Serializable
data class PdfWordPage(val w: Float = 0f, val h: Float = 0f, val words: List<JsonArray> = emptyList())

/** A word's box as fractions of its page (0..1 from the top left); words on one line share [line]. */
private class Word(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val text: String, val line: Int)

private fun PdfWordPage.parsed(): List<Word> = words.mapNotNull { a ->
    runCatching {
        Word(a[0].jsonPrimitive.float, a[1].jsonPrimitive.float, a[2].jsonPrimitive.float, a[3].jsonPrimitive.float,
            a[4].jsonPrimitive.content, a[5].jsonPrimitive.int)
    }.getOrNull()
}

/**
 * Selected words, from word [a] on page [ap] (where it started) to word [b] on page [bp] (the end that moves),
 * either way round and over as many pages as you like.
 */
private data class Selection(val ap: Int, val a: Int, val bp: Int, val b: Int) {
    private val forward get() = ap < bp || (ap == bp && a <= b)
    val fromPage get() = if (forward) ap else bp
    val from get() = if (forward) a else b
    val toPage get() = if (forward) bp else ap
    val to get() = if (forward) b else a

    /** The selected words on one page, or null if none of it is there. */
    fun on(page: Int, count: Int): IntRange? =
        if (page < fromPage || page > toPage || count == 0) null
        else (if (page == fromPage) from else 0)..(if (page == toPage) to else count - 1)

    /** Started again from the other end, so [b] is the end being moved. */
    fun movingStart() = Selection(toPage, to, fromPage, from)
    fun movingEnd() = Selection(fromPage, from, toPage, to)
}

/** The word closest to a point on the page (x, y as fractions; ratio = page height / width). */
private fun nearest(words: List<Word>, x: Float, y: Float, ratio: Float): Int {
    var best = 0
    var bestD = Float.MAX_VALUE
    words.forEachIndexed { i, w ->
        val dx = maxOf(w.x0 - x, 0f, x - w.x1)
        val dy = maxOf(w.y0 - y, 0f, y - w.y1) * ratio * 2  // prefer staying on the same line
        val d = dx * dx + dy * dy
        if (d < bestD) { bestD = d; best = i }
    }
    return best
}

private fun textOf(words: List<Word>, from: Int, to: Int): String = buildString {
    for (i in from..to) {
        if (i > from) append(if (words[i].line != words[i - 1].line) "\n" else " ")
        append(words[i].text)
    }
}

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

    /** Part of page [i] drawn [pageW] pixels wide: x and y from 0 to 1 across and down the page. */
    suspend fun slice(i: Int, pageW: Float, x0: Float, y0: Float, x1: Float, y1: Float): Bitmap = lock.withLock {
        withContext(thread) {
            renderer.openPage(i).use { p ->
                val pageH = pageW * p.height / p.width
                val w = ((x1 - x0) * pageW).roundToInt().coerceAtLeast(1)
                val h = ((y1 - y0) * pageH).roundToInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                val m = Matrix().apply { setScale(pageW / p.width, pageH / p.height); postTranslate(-x0 * pageW, -y0 * pageH) }
                p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }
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
 * when zoomed in, press and hold on text to select it. url: a PDF the server makes on request (a job report)
 * instead of a stored document.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfScreen(app: WireTrackApp, docId: String, title: String, onBack: () -> Unit, url: String? = null) {
    val context = LocalContext.current
    // Where the server reads out the text and the words' places: a document, or the job report made on request
    val reportPath = url?.let { "/api" + it.substringAfter("/api").substringBefore("?") }
    val textPath = reportPath?.replace("/report.pdf", "/report.txt") ?: "/api/documents/$docId/text"
    val wordsPath = reportPath?.replace("/report.pdf", "/report.words") ?: "/api/documents/$docId/words"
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
                    else Pages(app, doc, title, textPath, wordsPath)
                }
            }
        }
    }
}

/** The page in the middle of the screen: the one being read (the top one is often only a sliver). */
private fun centerPage(list: LazyListState): Int {
    val info = list.layoutInfo
    val middle = (info.viewportStartOffset + info.viewportEndOffset) / 2
    val hit = info.visibleItemsInfo.firstOrNull { middle >= it.offset && middle < it.offset + it.size + 8 }
        ?: info.visibleItemsInfo.maxByOrNull { item ->
            minOf(item.offset + item.size, info.viewportEndOffset) - maxOf(item.offset, info.viewportStartOffset)
        }
    return (hit?.index ?: list.firstVisibleItemIndex) + 1
}

@Composable
private fun Pages(app: WireTrackApp, doc: PdfPages, title: String, textPath: String, wordsPath: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val look by app.looks.look.collectAsState()
    var scale by remember { mutableStateOf(1f) }
    var shift by remember { mutableStateOf(0f) }
    var choosing by remember { mutableStateOf(false) }
    var showText by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<Int?>(null) }
    var snipping by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<Selection?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    // Where each page is on screen, so a drag can carry on from one page into the next
    val placed = remember { mutableStateMapOf<Int, Rect>() }
    var area by remember { mutableStateOf(Rect.Zero) }
    var dragAt by remember { mutableStateOf<Offset?>(null) }  // the finger moving the selection, on screen
    var handleDragged by remember { mutableStateOf<String?>(null) }
    val page by remember { derivedStateOf { centerPage(list) } }

    // The words' places, for selecting: the server may still be reading a scan, so ask again for a while
    var words by remember { mutableStateOf<List<List<Word>>?>(null) }
    var wordsState by remember { mutableStateOf("working") }
    LaunchedEffect(wordsPath) {
        repeat(200) {
            try {
                val w = app.api.get<PdfWords>(wordsPath)
                wordsState = w.status
                if (w.status != "working") { words = w.pages.map { it.parsed() }; return@LaunchedEffect }
            } catch (e: Exception) { wordsState = "offline" }
            delay(3000)
        }
    }
    LaunchedEffect(hint) { if (hint != null) { delay(3500); hint = null } }

    /** The word under a point on screen: on the page there, or the nearest page. */
    fun wordAt(p: Offset): Pair<Int, Int>? {
        val w = words ?: return null
        val hit = placed.entries.firstOrNull { p.y >= it.value.top && p.y <= it.value.bottom }
            ?: placed.entries.minByOrNull { minOf(kotlin.math.abs(p.y - it.value.top), kotlin.math.abs(p.y - it.value.bottom)) }
            ?: return null
        val pageWords = w.getOrNull(hit.key)?.takeIf { it.isNotEmpty() } ?: return null
        val r = hit.value
        return hit.key to nearest(pageWords, ((p.x - r.left) / r.width).coerceIn(0f, 1f), ((p.y - r.top) / r.height).coerceIn(0f, 1f),
            doc.ratios[hit.key])
    }
    // While a selection is being dragged: follow the finger, and scroll when it's near the top or bottom
    val edge = with(LocalDensity.current) { 64.dp.toPx() }
    val follow by rememberUpdatedState {
        val p = dragAt
        val sel = selection
        if (p != null && sel != null) {
            val delta = when {
                p.y < area.top + edge -> -(area.top + edge - p.y) / 4
                p.y > area.bottom - edge -> (p.y - (area.bottom - edge)) / 4
                else -> 0f
            }
            if (delta != 0f) list.dispatchRawDelta(delta / scale)
            wordAt(p)?.let { (pg, k) -> if (pg != sel.bp || k != sel.b) selection = sel.copy(bp = pg, b = k) }
        }
    }
    LaunchedEffect(Unit) { while (true) { withFrameNanos { }; follow() } }
    BackHandler(enabled = selection != null) { selection = null }

    if (snipping) { SnipPages(app, doc, page, title, onDone = { snipping = false }); return }
    if (choosing) GoToPage(page, doc.count, onDismiss = { choosing = false }) { p ->
        choosing = false; scope.launch { list.scrollToItem(p - 1) }
    }
    if (showText) PageText(app, textPath, page, doc.count, title, onDismiss = { showText = false })
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { c ->
        area = Rect(c.localToRoot(Offset.Zero), c.localToRoot(Offset(c.size.width.toFloat(), c.size.height.toFloat())))
    }) {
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
                            } else if (scale > 1f && event.changes.none { it.isConsumed }) {
                                shift = clampShift(shift + event.calculatePan().x)
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { selection = null }, onDoubleTap = {
                        if (scale > 1f) { scale = 1f; shift = 0f } else scale = 2f
                    })
                }
                .graphicsLayer(scaleX = scale, scaleY = scale, translationX = shift)) {
            items(doc.count) { i ->
                PdfPage(doc, i, words?.getOrNull(i), selection,
                    onPlaced = { r -> if (r == null) placed.remove(i) else placed[i] = r },
                    onStart = { k -> selection = Selection(i, k, i, k) },
                    onDrag = { dragAt = it }, onNoWords = {
                    hint = when {
                        words != null -> "There's no text on this page to select."
                        wordsState == "offline" -> "Selecting text needs a connection to the server."
                        else -> "Still reading this PDF's text (scanned pages take a little while). Try again in a moment."
                    }
                })
            }
        }

        // The scroll bar: drag it to move through the document; it shows the page while dragging
        if (doc.count > 1) {
            val thumbH = (height / doc.count).coerceIn(56f, height / 3)
            val progress = ((page - 1).toFloat() / (doc.count - 1)).coerceIn(0f, 1f)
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

        hint?.let {
            Surface(color = Color.Black.copy(alpha = 0.8f), shape = MaterialTheme.shapes.medium,
                modifier = Modifier.align(Alignment.TopCenter).padding(16.dp)) {
                Text(it, color = Color.White, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
            }
        }

        val sel = selection
        val all = words
        if (sel != null && all != null) {
            // The two handles, above the pages so they keep working while the list scrolls under them
            val mark = MaterialTheme.colorScheme.primary
            fun tip(page: Int, k: Int, start: Boolean): Offset? {
                val r = placed[page] ?: return null
                val w = all.getOrNull(page)?.getOrNull(k) ?: return null
                return Offset(r.left + (if (start) w.x0 else w.x1) * r.width, r.top + w.y1 * r.height) - area.topLeft
            }
            val startAt = if (handleDragged == "start") tip(sel.bp, sel.b, sel.bp < sel.ap || (sel.bp == sel.ap && sel.b <= sel.a))
                else tip(sel.fromPage, sel.from, true)
            val endAt = if (handleDragged == "end") tip(sel.bp, sel.b, !(sel.bp < sel.ap || (sel.bp == sel.ap && sel.b <= sel.a)))
                else tip(sel.toPage, sel.to, false)
            listOf("start" to startAt, "end" to endAt).forEach { (which, at) ->
                if (at != null) key(which) {
                    // Pointing at the text from below: the start's bulb hangs to the left, the end's to the right
                    val leftSide = if (handleDragged == which) sel.bp < sel.ap || (sel.bp == sel.ap && sel.b <= sel.a) else which == "start"
                    Handle(at, leftSide, mark,
                        onStart = { handleDragged = which; selection = if (which == "start") sel.movingStart() else sel.movingEnd() },
                        onMove = { dragAt = it + area.topLeft },
                        onEnd = { handleDragged = null; dragAt = null })
                }
            }
            // Something's selected: copy it, take the whole pages, or let go
            Row(Modifier.align(Alignment.BottomCenter).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Copy") {
                    val text = (sel.fromPage..sel.toPage).mapNotNull { pg ->
                        val w = all.getOrNull(pg) ?: return@mapNotNull null
                        sel.on(pg, w.size)?.let { textOf(w, it.first, it.last) }
                    }.joinToString("\n\n")
                    val pages = if (sel.fromPage == sel.toPage) "page ${sel.fromPage + 1}" else "pages ${sel.fromPage + 1}–${sel.toPage + 1}"
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("$title $pages", text))
                    selection = null
                    hint = "Copied."
                }
                Chip(if (sel.fromPage == sel.toPage) "Whole page" else "Whole pages") {
                    val last = (all.getOrNull(sel.toPage)?.size ?: 1) - 1
                    selection = Selection(sel.fromPage, 0, sel.toPage, last.coerceAtLeast(0))
                }
                Chip("✕") { selection = null }
            }
        } else {
            // Bottom: the page counter (tap to pick a page), Copy text (the page as text) and Snip
            Row(Modifier.align(Alignment.BottomCenter).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Page $page of ${doc.count} ▾") { choosing = true }
                Chip("Copy text") { showText = true }
                Chip("Snip") { snipping = true }
            }
        }
    }
}

@Composable
private fun Chip(label: String, onClick: () -> Unit) {
    Surface(color = Color.Black.copy(alpha = 0.7f), shape = MaterialTheme.shapes.small, onClick = onClick) {
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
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
                    pages != null && text.isBlank() -> Muted("This page has no text to copy yet. If it's a scan, the " +
                        "server is probably still reading it; try again in a moment.")
                    else -> {
                        Muted("Press and hold to select part of it, or copy the whole page.")
                        SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("$title page $page", text))
                copied = true
            }) { Text(if (copied) "Copied" else "Copy page") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}

/**
 * One page. Press and hold on a word to select it, keep dragging to select more (on into the next pages); the
 * handles change where the selection starts and ends.
 */
@Composable
private fun PdfPage(doc: PdfPages, i: Int, words: List<Word>?, selection: Selection?, onPlaced: (Rect?) -> Unit,
                    onStart: (Int) -> Unit, onDrag: (Offset?) -> Unit, onNoWords: () -> Unit) {
    val bmp by produceState<Bitmap?>(null, i) { value = runCatching { doc.page(i) }.getOrNull() }
    val haptic = LocalHapticFeedback.current
    val ratio = doc.ratios[i]
    val range = selection?.on(i, words?.size ?: 0)
    val start by rememberUpdatedState(onStart)
    val drag by rememberUpdatedState(onDrag)
    val noWords by rememberUpdatedState(onNoWords)
    val placed by rememberUpdatedState(onPlaced)
    var coords by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    // Kept while a drag that started here goes on, even when the page scrolls out of view
    val pinnable = androidx.compose.ui.layout.LocalPinnableContainer.current
    var pin by remember { mutableStateOf<androidx.compose.ui.layout.PinnableContainer.PinnedHandle?>(null) }
    DisposableEffect(Unit) { onDispose { placed(null); pin?.release() } }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val mark = MaterialTheme.colorScheme.primary
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).aspectRatio(1f / ratio).background(Color.White)
        .onGloballyPositioned { c ->
            coords = c
            placed(Rect(c.localToRoot(Offset.Zero), c.localToRoot(Offset(c.size.width.toFloat(), c.size.height.toFloat()))))
        }
        .pointerInput(words) {
            var at = Offset.Zero
            fun end() { drag(null); pin?.release(); pin = null }
            detectDragGesturesAfterLongPress(
                onDragStart = { o ->
                    val w = words
                    if (w.isNullOrEmpty()) { noWords(); return@detectDragGesturesAfterLongPress }
                    val k = nearest(w, o.x / size.width, o.y / size.height, ratio)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    start(k)
                    pin = pinnable?.pin()
                    at = o
                }, onDragEnd = { end() }, onDragCancel = { end() }) { change, amount ->
                if (words.isNullOrEmpty()) return@detectDragGesturesAfterLongPress
                change.consume()
                at += amount
                coords?.takeIf { it.isAttached }?.let { drag(it.localToRoot(at)) }
            }
        }
        .onSizeChanged { size = it },
        contentAlignment = Alignment.Center) {
        val b = bmp
        if (b == null) CircularProgressIndicator()
        else Image(b.asImageBitmap(), "Page ${i + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        if (range != null && words != null) {
            Canvas(Modifier.fillMaxSize()) {
                for (k in range) {
                    val w = words[k]
                    drawRect(mark.copy(alpha = 0.3f), Offset(w.x0 * size.width, w.y0 * size.height),
                        Size((w.x1 - w.x0) * size.width, (w.y1 - w.y0) * size.height))
                }
            }
        }
    }
}

/**
 * A selection handle whose point touches the text at [tip] (below the first or last letter). The bulb hangs below,
 * to the left for the start and to the right for the end, so it never covers the words; a big area to grab.
 */
@Composable
private fun Handle(tip: Offset, leftSide: Boolean, color: Color, onStart: () -> Unit, onMove: (Offset) -> Unit, onEnd: () -> Unit) {
    val density = LocalDensity.current
    val r = with(density) { 9.dp.toPx() }
    val box = with(density) { 44.dp.toPx() }
    val aim = with(density) { 6.dp.toPx() }
    val start by rememberUpdatedState(onStart)
    val move by rememberUpdatedState(onMove)
    val end by rememberUpdatedState(onEnd)
    val tipNow by rememberUpdatedState(tip)
    // The bulb's centre, and the 44dp grab box around it
    val bulb = Offset(tip.x + if (leftSide) -r else r, tip.y + r)
    Box(Modifier.offset { IntOffset((bulb.x - box / 2).roundToInt(), (bulb.y - box / 2).roundToInt()) }
        .size(with(density) { box.toDp() })
        .pointerInput(Unit) {
            var at = Offset.Zero
            detectDragGestures(onDragStart = { at = tipNow; start() }, onDragEnd = { end() }, onDragCancel = { end() }) { change, d ->
                change.consume()
                at += d
                // Aim just above the point, at the line of text
                move(Offset(at.x, at.y - aim))
            }
        }) {
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2, size.height / 2)
            drawCircle(color, r, c)
            // The square corner reaching up to the text
            drawRect(color, Offset(if (leftSide) c.x else c.x - r, c.y - r), Size(r, r))
        }
    }
}

// Snipping ------------------------------------------------------------------------------------------

/** What a drag in the snip view does, decided by where the finger lands. */
private enum class Grab { Scroll, Rail, Move, Left, Right, Top, Bottom, TopLeft, TopRight, BottomLeft, BottomRight }

/** The most pixels a snip can have; a taller one is made narrower (sharp enough to read, small enough to send). */
private const val SNIP_MAX_PIXELS = 12_000_000f

/**
 * Cut a part out of the PDF and attach it as a photo to a ticket or an item, e.g. the wiring diagram from a manual
 * onto the job. The box starts on the page being read; drag inside it to move it, near an edge or corner to resize
 * it (no need to hit the corner exactly), and anywhere else to scroll. Two fingers scroll anywhere, even inside the
 * box, and the handle on the right edge jumps through the PDF. It can go over as many pages as you like, up to the
 * whole PDF.
 */
@Composable
private fun SnipPages(app: WireTrackApp, doc: PdfPages, startPage: Int, title: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var target by remember { mutableStateOf<String?>(null) }  // "ticket" or "item"
    var saved by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    BackHandler { onDone() }

    // Everything below is in pixels of a view as wide as the screen, pages stacked with a gap
    var viewW by remember { mutableStateOf(0f) }
    var viewH by remember { mutableStateOf(0f) }
    val gap = with(density) { 12.dp.toPx() }
    val pad = with(density) { 16.dp.toPx() }
    val pageW = (viewW - 2 * pad).coerceAtLeast(1f)
    val tops = remember(pageW) { doc.ratios.runningFold(gap) { y, r -> y + r * pageW + gap }.dropLast(1) }
    val total = (tops.lastOrNull() ?: 0f) + (doc.ratios.lastOrNull() ?: 1f) * pageW + gap
    var scroll by remember { mutableStateOf(0f) }
    var box by remember { mutableStateOf<Rect?>(null) }
    var grab by remember { mutableStateOf(Grab.Scroll) }
    var autoScroll by remember { mutableStateOf(0f) }
    var fling by remember { mutableStateOf(0f) }  // px per second, slowing down after a one-finger scroll
    fun clampScroll(v: Float) = v.coerceIn(0f, (total - viewH).coerceAtLeast(0f))
    fun pageRect(i: Int) = Rect(pad, tops[i], pad + pageW, tops[i] + doc.ratios[i] * pageW)
    fun pageAtView(): Int {
        val mid = scroll + viewH / 2
        return tops.indexOfLast { it <= mid }.coerceAtLeast(0)
    }

    // Start on the page that was being read, with a box over the top half of it
    LaunchedEffect(pageW, viewH) {
        // (pageW and viewH as they were when this started: wait until the view has its size)
        if (pageW <= 1f || viewH <= 0f || box != null) return@LaunchedEffect
        val i = (startPage - 1).coerceIn(0, doc.count - 1)
        val r = pageRect(i)
        scroll = clampScroll(r.top - gap)
        box = Rect(r.left + r.width * 0.08f, r.top + r.height * 0.1f, r.right - r.width * 0.08f, r.top + r.height * 0.45f)
    }

    val minSize = with(density) { 32.dp.toPx() }
    fun change(g: Grab, dx: Float, dy: Float) {
        val r = box ?: return
        var (l, t, rt, b) = listOf(r.left, r.top, r.right, r.bottom)
        when (g) {
            Grab.Move -> {
                val mx = dx.coerceIn(pad - l, pad + pageW - rt); val my = dy.coerceIn(gap - t, total - gap - b)
                l += mx; rt += mx; t += my; b += my
            }
            Grab.Scroll -> return
            else -> {
                if (g in setOf(Grab.Left, Grab.TopLeft, Grab.BottomLeft)) l = (l + dx).coerceIn(pad, rt - minSize)
                if (g in setOf(Grab.Right, Grab.TopRight, Grab.BottomRight)) rt = (rt + dx).coerceIn(l + minSize, pad + pageW)
                if (g in setOf(Grab.Top, Grab.TopLeft, Grab.TopRight)) t = (t + dy).coerceIn(gap, b - minSize)
                if (g in setOf(Grab.Bottom, Grab.BottomLeft, Grab.BottomRight)) b = (b + dy).coerceIn(t + minSize, total - gap)
            }
        }
        box = Rect(l, t, rt, b)
    }

    // Holding the box's edge near the top or bottom of the screen keeps scrolling, for tall snips
    // (Read through rememberUpdatedState: the loop below starts before the view has its size, and the limits change)
    val step by rememberUpdatedState { dt: Float ->
        if (autoScroll != 0f && grab != Grab.Scroll) {
            val before = scroll
            scroll = clampScroll(scroll + autoScroll)
            change(grab, 0f, scroll - before)
        }
        if (fling != 0f) {
            val before = scroll
            scroll = clampScroll(scroll + fling * dt)
            fling *= exp(-4f * dt)
            if (abs(fling) < 30f || (scroll == before && dt > 0f)) fling = 0f
        }
    }
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            val now = withFrameNanos { it }
            val dt = if (last == 0L) 0f else (now - last) / 1e9f
            last = now
            step(dt)
        }
    }

    // The pages in view, drawn small enough to keep a few
    val shown = remember { mutableStateMapOf<Int, ImageBitmap>() }
    val visible by remember(tops) {
        derivedStateOf {
            if (viewH <= 0f) emptyList()
            else (0 until doc.count).filter { i -> val r = pageRect(i); r.bottom >= scroll - viewH / 2 && r.top <= scroll + viewH * 1.5f }
        }
    }
    LaunchedEffect(visible) {
        shown.keys.filter { it !in visible }.forEach { shown.remove(it) }
        visible.forEach { i -> if (i !in shown) runCatching { doc.page(i) }.getOrNull()?.let { shown[i] = it.asImageBitmap() } }
    }

    suspend fun cut(): File? = withContext(Dispatchers.Default) {
        val r = box ?: return@withContext null
        val fx0 = ((r.left - pad) / pageW).coerceIn(0f, 1f); val fx1 = ((r.right - pad) / pageW).coerceIn(0f, 1f)
        // Each page's part of the box, as fractions down the page
        val parts = (0 until doc.count).mapNotNull { i ->
            val p = pageRect(i)
            val y0 = ((r.top - p.top) / p.height).coerceIn(0f, 1f); val y1 = ((r.bottom - p.top) / p.height).coerceIn(0f, 1f)
            if (y1 - y0 > 0.002f) Triple(i, y0, y1) else null
        }
        if (parts.isEmpty() || fx1 - fx0 < 0.01f) return@withContext null
        // As sharp as a 1600-pixel-wide page, unless that makes it too big
        var drawW = 1600f
        fun heightAt(w: Float) = parts.sumOf { (i, y0, y1) -> ((y1 - y0) * doc.ratios[i] * w).toDouble() }.toFloat()
        val area = (fx1 - fx0) * drawW * heightAt(drawW)
        if (area > SNIP_MAX_PIXELS) drawW *= sqrt(SNIP_MAX_PIXELS / area)
        val outW = ((fx1 - fx0) * drawW).roundToInt().coerceAtLeast(1)
        val outH = heightAt(drawW).roundToInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        canvas.drawColor(android.graphics.Color.WHITE)
        var y = 0f
        parts.forEach { (i, y0, y1) ->
            val piece = doc.slice(i, drawW, fx0, y0, fx1, y1)
            canvas.drawBitmap(piece, 0f, y, null)
            y += piece.height
            piece.recycle()
        }
        val file = File(File(context.cacheDir, "drawn").apply { mkdirs() }, "snip-${System.currentTimeMillis()}.jpg")
        file.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        out.recycle()
        file
    }
    fun attach(kind: String, id: String, name: String) {
        busy = true
        scope.launch {
            try {
                val f = cut() ?: run { error = "Make the box a bit bigger first."; return@launch }
                val uri = android.net.Uri.fromFile(f)
                if (kind == "ticket") app.uploads.add(id, uri, video = false) else app.uploads.addToItem(id, uri, video = false)
                saved = "Added to $name as a photo."
            } catch (e: OutOfMemoryError) {
                error = "That's too big for this phone to cut in one go. Try fewer pages."
            } catch (e: Exception) { error = e.friendly() } finally { busy = false }
        }
    }
    if (target == "ticket") TicketPickDialog(app, "Attach to which ticket?", onDismiss = { target = null }) { t ->
        target = null
        if (t == null) error = "Pick a ticket." else attach("ticket", t.id, t.number)
    }
    if (target == "item") ItemPickDialog(app, onDismiss = { target = null }) { i -> target = null; attach("item", i.id, i.name) }

    val r = box
    val covered = r?.let { b -> (0 until doc.count).filter { i -> val p = pageRect(i); b.bottom > p.top + 1 && b.top < p.bottom - 1 } }
        .orEmpty()
    Column(Modifier.fillMaxSize().background(Color(0xFF3A3A3A))) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(when {
                    covered.isEmpty() -> "Snip"
                    covered.size == 1 -> "Snip from page ${covered[0] + 1}"
                    else -> "Snip from pages ${covered.first() + 1}–${covered.last() + 1}"
                }, style = MaterialTheme.typography.titleMedium)
                Muted("Drag near the box's edges or corners to resize it, inside a small box to move it, anywhere else to " +
                    "scroll. Two fingers always scroll; the handle on the right jumps through the PDF.")
                saved?.let { NoteBox(it) }
                ErrorBox(error)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        val p = pageRect(pageAtView()); box = Rect(p.left, p.top, p.right, p.bottom); saved = null
                    }) { Text("This page") }
                    TextButton(onClick = {
                        box = Rect(pad, tops.first(), pad + pageW, pageRect(doc.count - 1).bottom); saved = null
                    }) { Text("Whole PDF") }
                    if (busy) CircularProgressIndicator(Modifier.size(20.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = r != null && !busy, onClick = { error = null; target = "ticket" }) { Text("Attach to a ticket") }
                    TextButton(enabled = r != null && !busy, onClick = { error = null; target = "item" }) { Text("To an item") }
                    TextButton(onClick = onDone) { Text("Done") }
                }
            }
        }
        val shade = Color.Black.copy(alpha = 0.45f)
        val edge = MaterialTheme.colorScheme.primary
        val reach = with(density) { 36.dp.toPx() }
        val edgeZone = with(density) { 56.dp.toPx() }
        val stroke = with(density) { 3.dp.toPx() }
        val knob = with(density) { 7.dp.toPx() }
        val rail = with(density) { 22.dp.toPx() }
        val thumbH = with(density) { 56.dp.toPx() }
        fun thumbTop() = if (total <= viewH) 0f else scroll / (total - viewH) * (viewH - thumbH)
        Canvas(Modifier.fillMaxSize().clipToBounds()
            .onSizeChanged { viewW = it.width.toFloat(); viewH = it.height.toFloat() }
            .pointerInput(pageW, total) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fling = 0f
                    val b = box
                    val p = down.position + Offset(0f, scroll)
                    // Generous grab zones: inside and outside each edge, and bigger at the corners
                    grab = if (total > viewH && down.position.x > size.width - rail) Grab.Rail
                    else if (b == null) Grab.Scroll else {
                        val inX = minOf(reach, b.width / 3); val inY = minOf(reach, b.height / 3)
                        val nearL = p.x in (b.left - reach)..(b.left + inX)
                        val nearR = p.x in (b.right - inX)..(b.right + reach)
                        val nearT = p.y in (b.top - reach)..(b.top + inY)
                        val nearB = p.y in (b.bottom - inY)..(b.bottom + reach)
                        val spanX = p.x in (b.left - reach)..(b.right + reach)
                        val spanY = p.y in (b.top - reach)..(b.bottom + reach)
                        when {
                            nearT && nearL -> Grab.TopLeft
                            nearT && nearR -> Grab.TopRight
                            nearB && nearL -> Grab.BottomLeft
                            nearB && nearR -> Grab.BottomRight
                            nearL && spanY -> Grab.Left
                            nearR && spanY -> Grab.Right
                            nearT && spanX -> Grab.Top
                            nearB && spanX -> Grab.Bottom
                            // A box taller than most of the screen (a page, the whole PDF) can't usefully be dragged
                            // around: inside it scrolls instead
                            b.contains(p) && b.height < size.height * 0.8f -> Grab.Move
                            else -> Grab.Scroll
                        }
                    }
                    if (grab != Grab.Scroll && grab != Grab.Rail) saved = null
                    val speed = androidx.compose.ui.input.pointer.util.VelocityTracker()
                    speed.addPosition(down.uptimeMillis, down.position)
                    var twoFingers = false
                    do {
                        val event = awaitPointerEvent()
                        val c = event.changes.firstOrNull { it.id == down.id } ?: break
                        val d = c.position - c.previousPosition
                        if (event.changes.count { it.pressed } >= 2) {
                            // A second finger always scrolls, whatever the first one was doing
                            if (!twoFingers) { twoFingers = true; autoScroll = 0f; grab = Grab.Scroll }
                            scroll = clampScroll(scroll - event.calculatePan().y)
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        if (twoFingers) { c.consume(); continue }
                        if (grab == Grab.Rail) {
                            val f = ((c.position.y - thumbH / 2) / (size.height - thumbH)).coerceIn(0f, 1f)
                            scroll = clampScroll(f * (total - viewH))
                        } else if (grab == Grab.Scroll) {
                            scroll = clampScroll(scroll - d.y)
                            speed.addPosition(c.uptimeMillis, c.position)
                        } else {
                            change(grab, d.x, d.y)
                            autoScroll = when {
                                c.position.y < edgeZone -> -(edgeZone - c.position.y) / 6
                                c.position.y > size.height - edgeZone -> (c.position.y - (size.height - edgeZone)) / 6
                                else -> 0f
                            }
                        }
                        c.consume()
                    } while (c.pressed)
                    if (grab == Grab.Scroll && !twoFingers) fling = -speed.calculateVelocity().y.coerceIn(-12000f, 12000f)
                    autoScroll = 0f
                    grab = Grab.Scroll
                }
            }) {
            for (i in visible) {
                val pr = pageRect(i).translate(0f, -scroll)
                drawRect(Color.White, pr.topLeft, pr.size)
                shown[i]?.let { img ->
                    drawImage(img, srcSize = IntSize(img.width, img.height), dstOffset = IntOffset(pr.left.roundToInt(), pr.top.roundToInt()),
                        dstSize = IntSize(pr.width.roundToInt(), pr.height.roundToInt()))
                }
            }
            box?.translate(0f, -scroll)?.let { b ->
                // Darken everything but the box
                drawRect(shade, size = Size(size.width, b.top.coerceAtLeast(0f)))
                drawRect(shade, topLeft = Offset(0f, b.bottom), size = Size(size.width, (size.height - b.bottom).coerceAtLeast(0f)))
                drawRect(shade, topLeft = Offset(0f, b.top), size = Size(b.left, b.height))
                drawRect(shade, topLeft = Offset(b.right, b.top), size = Size(size.width - b.right, b.height))
                drawRect(edge, topLeft = b.topLeft, size = b.size, style = Stroke(width = stroke))
                // Knobs at the corners and the middle of each edge, to show they can be pulled
                listOf(b.topLeft, b.topRight, b.bottomLeft, b.bottomRight, b.topCenter, b.bottomCenter, b.centerLeft, b.centerRight)
                    .forEach { drawCircle(edge, knob, it); drawCircle(Color.White, knob / 2, it) }
            }
            // The scroll handle on the right edge: drag it to jump through the PDF
            if (total > size.height) {
                val w = rail * 0.45f
                drawRoundRect(Color.White.copy(alpha = 0.18f), Offset(size.width - w - 4f, 0f), Size(w, size.height),
                    androidx.compose.ui.geometry.CornerRadius(w / 2))
                drawRoundRect(if (grab == Grab.Rail) edge else Color.White.copy(alpha = 0.85f),
                    Offset(size.width - w - 4f, thumbTop()), Size(w, thumbH), androidx.compose.ui.geometry.CornerRadius(w / 2))
            }
        }
    }
}

/** Pick any inventory item (to attach a snip to). */
@Composable
private fun ItemPickDialog(app: WireTrackApp, onDismiss: () -> Unit, onPick: (Item) -> Unit) {
    var q by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<Item>>(emptyList()) }
    LaunchedEffect(q) {
        if (q.isNotEmpty()) delay(200)
        items = runCatching { app.api.items(mapOf("q" to q)) }.getOrDefault(emptyList()).take(40)
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Attach to which item?") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(q, { q = it }, label = { Text("Search items") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                items.forEach { i ->
                    ListItem(headlineContent = { Text(i.name) },
                        supportingContent = { Text(listOfNotNull(i.amount, i.serial?.let { "SN $it" }).joinToString(" · ")) },
                        modifier = Modifier.clickable { onPick(i) })
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
