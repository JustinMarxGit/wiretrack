package io.github.justinmarxgit.wiretrack.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.RotateLeft
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

private val Ink = Color(0xFFF2F2F2)

/** The latest version of photos turned in this session, so every screen loads the turned one, not a cached copy. */
object MediaRevs {
    val map = androidx.compose.runtime.mutableStateMapOf<String, Long>()
    fun of(id: String, rev: Long): Long = maxOf(rev, map[id] ?: 0)
}

/** The bar over a full-screen photo or video: white on a dark fade, so it reads over any picture. */
@Composable
private fun TopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).statusBarsPadding().padding(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = Ink) }
        Text(title, color = Ink, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        actions()
    }
}

/**
 * Photos and videos filling the screen on black; swipe left and right through the others on the same ticket or item.
 * Photos: pinch to zoom, drag to move, double-tap to zoom in and out; turn them left or right (saved for everyone) and
 * draw on them (saved as a new photo).
 */
@Composable
fun MediaScreen(app: WireTrackApp, m: Sub.Media, canEdit: Boolean, open: (Sub) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pages = remember(m) {
        m.group.map { Triple(it.id, it.kind, it.rev) }.takeIf { g -> g.any { it.first == m.id } } ?: listOf(Triple(m.id, m.kind, m.rev))
    }
    val pager = rememberPagerState(initialPage = pages.indexOfFirst { it.first == m.id }.coerceAtLeast(0)) { pages.size }
    val (id, kind, baseRev) = pages[pager.currentPage.coerceIn(0, pages.size - 1)]
    val rev = MediaRevs.of(id, baseRev)
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var bars by remember { mutableStateOf(true) }
    // While a photo is zoomed in, dragging moves it instead of going to the next one
    var zoomed by remember { mutableStateOf(false) }
    val title = "${m.number} · ${if (kind == "video") "Video" else "Photo"}" +
        if (pages.size > 1) " ${pager.currentPage + 1}/${pages.size}" else ""

    fun turn(degrees: Int) {
        busy = true; error = null
        scope.launch {
            try { MediaRevs.map[id] = app.api.rotateMedia(id, degrees).rev }
            catch (e: Exception) { error = e.friendly() } finally { busy = false }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, key = { pages[it].first }) { page ->
            val (pid, pkind, prev) = pages[page]
            if (pkind == "photo") ZoomablePhoto(app, pid, MediaRevs.of(pid, prev),
                onZoom = { if (page == pager.currentPage) zoomed = it }, onTap = { bars = !bars })
            else VideoPlayer(app, pid, Modifier.fillMaxSize(), fullscreen = true, onFullscreen = {},
                playing = page == pager.currentPage)
        }
        LaunchedEffect(pager.currentPage) { zoomed = false; error = null }
        if (bars || kind == "video") Column(Modifier.align(Alignment.TopCenter)) {
            TopBar(title, onBack) {
                if (kind == "photo" && canEdit) {
                    IconButton(enabled = !busy, onClick = { turn(-90) }) {
                        Icon(Icons.AutoMirrored.Outlined.RotateLeft, "Turn left", tint = Ink)
                    }
                    IconButton(enabled = !busy, onClick = { turn(90) }) {
                        Icon(Icons.AutoMirrored.Outlined.RotateRight, "Turn right", tint = Ink)
                    }
                    IconButton(onClick = { open(Sub.Draw(id, rev, m.number, m.ticketId, m.itemId)) }) {
                        Icon(Icons.Outlined.Brush, "Draw on it", tint = Ink)
                    }
                }
                if (kind == "video") IconButton(enabled = !busy, onClick = {
                    busy = true; error = null
                    scope.launch {
                        try {
                            val file = fetch(app, context.cacheDir, id, rev, "mp4")
                            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
                            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        } catch (e: Exception) { error = e.friendly() } finally { busy = false }
                    }
                }) { Icon(Icons.Outlined.OpenInNew, "Open in another app", tint = Ink) }
            }
            error?.let { Box(Modifier.padding(12.dp)) { ErrorBox(it) } }
        }
        if (busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
    }
}

/**
 * One photo that zooms. One finger at normal size is left alone so the pager can swipe; two fingers, or any drag
 * while zoomed in, zoom and move the photo.
 */
@Composable
private fun ZoomablePhoto(app: WireTrackApp, id: String, rev: Long, onZoom: (Boolean) -> Unit, onTap: () -> Unit) {
    val context = LocalContext.current
    var scale by remember(id, rev) { mutableStateOf(1f) }
    var offset by remember(id, rev) { mutableStateOf(Offset.Zero) }
    LaunchedEffect(scale > 1f) { onZoom(scale > 1f) }
    // Loaded wider than the screen, so zooming in (or a tall PDF snip) stays sharp
    val wide = (context.resources.displayMetrics.widthPixels * 3).coerceAtMost(4096)
    val request = remember(id, rev) {
        coil3.request.ImageRequest.Builder(context).data(app.api.fileUrl(id, rev))
            .size(coil3.size.Size(coil3.size.Dimension(wide), coil3.size.Dimension.Undefined)).build()
    }
    AsyncImage(request, contentDescription = "Photo", contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize()
            .pointerInput(id) {
                detectTapGestures(onTap = { onTap() }, onDoubleTap = {
                    if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f
                })
            }
            .pointerInput(id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers >= 2 || scale > 1f) {
                            scale = (scale * event.calculateZoom()).coerceIn(1f, 6f)
                            offset = if (scale == 1f) Offset.Zero else offset + event.calculatePan()
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y))
}

private suspend fun fetch(app: WireTrackApp, dir: File, id: String, rev: Long, ext: String): File = withContext(Dispatchers.IO) {
    val out = File(File(dir, "media").apply { mkdirs() }, "$id-$rev.$ext")
    if (!out.exists()) {
        app.api.client.newCall(Request.Builder().url(app.api.fileUrl(id, rev)).build()).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("It couldn't be loaded (${r.code}).")
            out.outputStream().use { r.body.byteStream().copyTo(it) }
        }
    }
    out
}

// Drawing -------------------------------------------------------------------------------------------

private class Stroke(val color: Color, val width: Float, val points: List<Offset>)

private val PENS = listOf("Red" to Color(0xFFE53935), "Yellow" to Color(0xFFFFD600), "Green" to Color(0xFF43A047),
    "Blue" to Color(0xFF1E88E5), "White" to Color.White, "Black" to Color.Black)

/**
 * Draw on a photo (circle the fault, an arrow to the breaker). Lines are kept in the photo's own pixels, so they
 * land in the same place at full size. Saving adds a new photo next to the original, which stays as it was.
 */
@Composable
fun DrawScreen(app: WireTrackApp, d: Sub.Draw, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var photo by remember { mutableStateOf<Bitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val strokes = remember { mutableStateListOf<Stroke>() }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var color by remember { mutableStateOf(PENS[0].second) }
    var thick by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    // Two fingers zoom in and move around; one finger draws
    var zoom by remember { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(d.mediaId) {
        try {
            val f = fetch(app, context.cacheDir, d.mediaId, d.rev, "jpg")
            photo = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(f.path) } ?: throw IllegalStateException("The photo can't be read.")
        } catch (e: Exception) { error = e.friendly() }
    }
    fun back() { if (strokes.isEmpty()) onBack() else leaving = true }
    BackHandler { back() }
    if (leaving) androidx.compose.material3.AlertDialog(properties = keepOpen, onDismissRequest = { leaving = false },
        title = { Text("Throw away the drawing?") }, text = { Text("It hasn't been saved.") },
        confirmButton = { TextButton(onClick = onBack) { Text("Throw away", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text("Keep drawing") } })

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val bmp = photo
        if (bmp != null) BoxWithConstraints(Modifier.fillMaxSize().padding(top = 64.dp, bottom = 120.dp)) {
            // Where the photo sits on screen (fitted, centred), to turn finger positions into photo pixels
            val boxW = constraints.maxWidth.toFloat()
            val boxH = constraints.maxHeight.toFloat()
            val fit = minOf(boxW / bmp.width, boxH / bmp.height)
            val left = (boxW - bmp.width * fit) / 2
            val top = (boxH - bmp.height * fit) / 2
            val middle = Offset(boxW / 2, boxH / 2)
            // Screen → unzoomed view → photo pixels
            fun unzoom(o: Offset) = middle + (o - middle - pan) / zoom
            fun toPhoto(o: Offset) = unzoom(o).let { Offset((it.x - left) / fit, (it.y - top) / fit) }
            // Lines stay the same size on screen, so zoomed-in drawing is finer
            val penWidth = (if (thick) 0.012f else 0.005f) * maxOf(bmp.width, bmp.height) / zoom
            Box(Modifier.fillMaxSize().clipToBounds().pointerInput(bmp) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    var drawing = true
                    current = listOf(toPhoto(down.position))
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.filter { it.pressed }
                        if (fingers.size > 1) {
                            // A second finger: this is a zoom, not a line
                            drawing = false; current = emptyList()
                            val c = event.calculateCentroid()
                            val before = middle + (c - event.calculatePan() - middle - pan) / zoom
                            zoom = (zoom * event.calculateZoom()).coerceIn(1f, 8f)
                            pan = c - middle - (before - middle) * zoom
                            // Keep the photo on screen
                            val maxX = boxW * (zoom - 1) / 2; val maxY = boxH * (zoom - 1) / 2
                            pan = Offset(pan.x.coerceIn(-maxX, maxX), pan.y.coerceIn(-maxY, maxY))
                        } else if (drawing) {
                            event.changes.firstOrNull { it.id == down.id }?.let { current = current + toPhoto(it.position) }
                        }
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    if (drawing && current.size > 1) strokes.add(Stroke(color, penWidth, current))
                    current = emptyList()
                }
            }) {
                Box(Modifier.fillMaxSize().graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y)) {
                    Image(bmp.asImageBitmap(), "Photo", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    Canvas(Modifier.fillMaxSize()) {
                        fun draw(c: Color, w: Float, pts: List<Offset>) {
                            for (i in 1 until pts.size) drawLine(c, Offset(left + pts[i - 1].x * fit, top + pts[i - 1].y * fit),
                                Offset(left + pts[i].x * fit, top + pts[i].y * fit), strokeWidth = w * fit, cap = StrokeCap.Round)
                        }
                        strokes.forEach { draw(it.color, it.width, it.points) }
                        draw(color, penWidth, current)
                    }
                }
            }
        } else if (error == null) CircularProgressIndicator(Modifier.align(Alignment.Center))

        Column(Modifier.align(Alignment.TopCenter)) {
            TopBar("Draw on ${d.number}", ::back) {
                IconButton(enabled = strokes.isNotEmpty(), onClick = { strokes.removeAt(strokes.size - 1) }) {
                    Icon(Icons.AutoMirrored.Outlined.Undo, "Undo", tint = if (strokes.isEmpty()) Ink.copy(alpha = 0.4f) else Ink)
                }
                TextButton(enabled = strokes.isNotEmpty() && !saving && photo != null, onClick = {
                    saving = true; error = null
                    scope.launch {
                        try {
                            val file = withContext(Dispatchers.IO) { render(context.cacheDir, photo!!, strokes.toList()) }
                            val uri = Uri.fromFile(file)
                            when {
                                d.ticketId != null -> app.uploads.add(d.ticketId, uri, video = false)
                                d.itemId != null -> app.uploads.addToItem(d.itemId, uri, video = false)
                            }
                            onBack()
                        } catch (e: Exception) { error = e.friendly(); saving = false }
                    }
                }) { Text("Save as new photo", color = if (strokes.isEmpty()) Ink.copy(alpha = 0.4f) else Ink) }
            }
            error?.let { Box(Modifier.padding(12.dp)) { ErrorBox(it) } }
        }

        // Pens: colour and thickness, within thumb reach
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.55f))
            .navigationBarsPadding().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PENS.forEach { (name, c) ->
                Box(Modifier.size(44.dp).semantics { contentDescription = "$name pen" }.background(c, CircleShape)
                    .border(if (c == color) 3.dp else 1.dp, if (c == color) Color(0xFFE8A10F) else Color.Gray, CircleShape)
                    .selectable(c == color, role = androidx.compose.ui.semantics.Role.RadioButton) { color = c })
            }
            Spacer(Modifier.width(4.dp))
            TextButton(onClick = { thick = !thick }) { Text(if (thick) "Thick" else "Thin", color = Ink) }
            if (zoom > 1.01f) TextButton(onClick = { zoom = 1f; pan = Offset.Zero }) { Text("Fit", color = Ink) }
        }
    }
}

/** The photo with the lines drawn in, at full size, as a JPEG ready to upload. */
private fun render(dir: File, photo: Bitmap, strokes: List<Stroke>): File {
    val out = photo.copy(Bitmap.Config.ARGB_8888, true)
    val canvas = android.graphics.Canvas(out)
    strokes.forEach { s ->
        val paint = android.graphics.Paint().apply {
            color = android.graphics.Color.argb((s.color.alpha * 255).toInt(), (s.color.red * 255).toInt(),
                (s.color.green * 255).toInt(), (s.color.blue * 255).toInt())
            strokeWidth = s.width; strokeCap = android.graphics.Paint.Cap.ROUND; isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE; strokeJoin = android.graphics.Paint.Join.ROUND
        }
        val path = android.graphics.Path()
        s.points.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
        canvas.drawPath(path, paint)
    }
    val file = File(File(dir, "drawn").apply { mkdirs() }, "drawn-${System.currentTimeMillis()}.jpg")
    file.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    return file
}
