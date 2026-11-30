package io.github.justinmarxgit.wiretrack.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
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
    var file by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(docId) {
        try {
            file = if (url != null) withContext(Dispatchers.IO) {
                val out = File(File(context.cacheDir, "media").apply { mkdirs() }, "$docId.pdf")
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
                    else Pages(doc)
                }
            }
        }
    }
}

@Composable
private fun Pages(doc: PdfPages) {
    val list = rememberLazyListState()
    var scale by remember { mutableStateOf(1f) }
    var shift by remember { mutableStateOf(0f) }
    val page by remember { derivedStateOf { list.firstVisibleItemIndex + 1 } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth.toFloat()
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
        Surface(color = Color.Black.copy(alpha = 0.6f), shape = MaterialTheme.shapes.small,
            modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp)) {
            Text("Page $page of ${doc.count}", color = Color.White, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
        }
    }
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
