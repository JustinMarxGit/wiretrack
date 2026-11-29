package io.github.justinmarxgit.wiretrack.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.DeviceLogin
import io.github.justinmarxgit.wiretrack.data.Item
import io.github.justinmarxgit.wiretrack.data.ItemDocument
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import java.io.File

/** While a password is on screen, screenshots and screen recording are blocked. */
@Composable
private fun SecureWhileShown() {
    val activity = LocalContext.current as? Activity
    DisposableEffect(Unit) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

// Device logins ------------------------------------------------------------------------------------------

@Composable
fun LoginsSection(app: WireTrackApp, item: Item, canEdit: Boolean, onChanged: () -> Unit) {
    val logins = item.logins ?: return  // no permission: nothing shown at all
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shown by remember { mutableStateOf<DeviceLogin?>(null) }
    var editing by remember { mutableStateOf<DeviceLogin?>(null) }
    var adding by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    shown?.let { l ->
        SecureWhileShown()
        AlertDialog(
            onDismissRequest = { shown = null },
            title = { Text(l.label) },
            text = {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (l.address.isNotBlank()) Text(l.address)
                        if (l.username.isNotBlank()) Text("User: ${l.username}")
                        Text(l.secret ?: "", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.headlineSmall)
                        if (l.note.isNotBlank()) Muted(l.note)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { copy(context, l.label, l.secret ?: ""); shown = null }) { Text("Copy password") } },
            dismissButton = { TextButton(onClick = { shown = null }) { Text("Close") } },
        )
    }
    if (adding || editing != null) LoginDialog(editing, onDismiss = { adding = false; editing = null }) { body ->
        scope.launch {
            try { app.api.saveLogin(item.id, editing?.id, body); adding = false; editing = null; onChanged() }
            catch (e: Exception) { error = e.friendly() }
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Logins and passwords", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (canEdit) TextButton(onClick = { adding = true }) { Text("+ Add") }
    }
    ErrorBox(error)
    if (logins.isEmpty()) Muted("The device's default login, admin page, PIN or Wi-Fi key. Kept encrypted.")
    logins.forEach { l ->
        ListItem(
            headlineContent = { Text(l.label) },
            supportingContent = { Text(listOfNotNull(l.username.ifBlank { null }, l.address.ifBlank { null }, "••••••••".takeIf { l.hasSecret })
                .joinToString(" · ")) },
            leadingContent = { Icon(Icons.Outlined.Key, null) },
            trailingContent = {
                Row {
                    TextButton(onClick = {
                        scope.launch { try { shown = app.api.revealLogin(l.id) } catch (e: Exception) { error = e.friendly() } }
                    }) { Text("Show") }
                    if (canEdit) TextButton(onClick = { editing = l }) { Text("Edit") }
                }
            },
        )
    }
}

@Composable
private fun LoginDialog(existing: DeviceLogin?, onDismiss: () -> Unit, onSave: (kotlinx.serialization.json.JsonObject) -> Unit) {
    var label by remember { mutableStateOf(existing?.label ?: "") }
    var username by remember { mutableStateOf(existing?.username ?: "") }
    var secret by remember { mutableStateOf("") }
    var address by remember { mutableStateOf(existing?.address ?: "") }
    var note by remember { mutableStateOf(existing?.note ?: "") }
    SecureWhileShown()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "New login" else "Edit ${existing.label}") },
        text = {
            Column(Modifier.verticalScrollCompat(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(label, { label = it }, "What it's for", supporting = "e.g. Admin web page, Installer PIN, Wi-Fi")
                Field(username, { username = it }, "Username (optional)")
                PasswordField(secret, { secret = it }, if (existing == null) "Password or PIN" else "New password (blank keeps the old one)")
                Field(address, { address = it }, "Address or IP (optional)", keyboard = KeyboardType.Uri, supporting = "e.g. http://192.168.1.1")
                Field(note, { note = it }, "Note (optional)")
            }
        },
        confirmButton = {
            TextButton(enabled = label.isNotBlank(), onClick = {
                onSave(buildJsonObject {
                    put("label", label.trim()); put("username", username.trim()); put("address", address.trim()); put("note", note.trim())
                    if (existing == null || secret.isNotEmpty()) put("secret", secret)
                })
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// Documents ------------------------------------------------------------------------------------------------

@Composable
fun DocumentsSection(app: WireTrackApp, item: Item, canEdit: Boolean, open: (Sub) -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf<android.net.Uri?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> picked = uri }

    picked?.let { uri ->
        val name = remember(uri) {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && i >= 0) c.getString(i) else null
            } ?: "document"
        }
        var title by remember(uri) { mutableStateOf(name.substringBeforeLast(".")) }
        var share by remember(uri) { mutableStateOf(item.manufacturer.isNotBlank() && item.model.isNotBlank()) }
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text("Add document") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Muted(name)
                    Field(title, { title = it }, "Title", supporting = "e.g. Installer manual, Datasheet, CoC")
                    if (item.manufacturer.isNotBlank() && item.model.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Use for every ${item.manufacturer} ${item.model}")
                            Muted("Upload a manual once for all of them")
                        }
                        Switch(checked = share, onCheckedChange = { share = it })
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    picked = null; progress = 0f; error = null
                    scope.launch {
                        try {
                            val file = withContext(Dispatchers.IO) {
                                File(context.cacheDir, "upload").apply { mkdirs() }.let { dir ->
                                    File(dir, "doc-${System.currentTimeMillis()}").also { f ->
                                        context.contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
                                    }
                                }
                            }
                            try { app.api.uploadDocument(item.id, title.trim(), share, name, file) { progress = it } }
                            finally { file.delete() }
                            onChanged()
                        } catch (e: Exception) { error = e.friendly() } finally { progress = null }
                    }
                }) { Text("Upload") }
            },
            dismissButton = { TextButton(onClick = { picked = null }) { Text("Cancel") } },
        )
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Documents", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (canEdit) TextButton(onClick = { pick.launch(arrayOf("application/pdf", "*/*")) }) { Text("+ Add") }
    }
    ErrorBox(error)
    progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
    if (item.documents.isEmpty()) Muted("Manuals, datasheets and certificates (PDF or any file).")
    item.documents.forEach { d ->
        ListItem(
            headlineContent = { Text(d.title) },
            supportingContent = { Text(listOfNotNull(d.filename, "${d.size / 1024} KB",
                if (d.fromOtherItem) "shared from another ${item.model}" else if (d.shared) "shared with every ${item.model}" else null)
                .joinToString(" · ")) },
            leadingContent = { Icon(if (d.isPdf) Icons.Outlined.PictureAsPdf else Icons.Outlined.Description, null) },
            modifier = Modifier.clickable {
                if (d.isPdf) open(Sub.Pdf(d.id, d.title)) else scope.launch {
                    try { openExternally(context, app, d) } catch (e: Exception) { error = e.friendly() }
                }
            },
        )
    }
}

private suspend fun download(context: android.content.Context, app: WireTrackApp, d: ItemDocument): File = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "media").apply { mkdirs() }
    val out = File(dir, "${d.id}-${d.filename.filter { it.isLetterOrDigit() || it in "._-" }}")
    if (!out.exists() || out.length() != d.size) {
        app.api.client.newCall(Request.Builder().url(app.api.documentUrl(d.id)).build()).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("The document couldn't be loaded (${r.code}).")
            out.outputStream().use { r.body.byteStream().copyTo(it) }
        }
    }
    out
}

private suspend fun openExternally(context: android.content.Context, app: WireTrackApp, d: ItemDocument) {
    val file = download(context, app, d)
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val type = if (d.contentType == "application/octet-stream")
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(d.filename.substringAfterLast('.', "").lowercase()) ?: "*/*"
    else d.contentType
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Open ${d.filename}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** PDFs open right here, drawn by Android's own PDF engine; pinch to zoom. */
@Composable
fun PdfScreen(app: WireTrackApp, docId: String, title: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val pages = remember { mutableStateListOf<Bitmap>() }
    var error by remember { mutableStateOf<String?>(null) }
    var count by remember { mutableStateOf(0) }
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val width = context.resources.displayMetrics.widthPixels

    LaunchedEffect(docId) {
        try {
            val file = download(context, app, ItemDocument(docId, title, contentType = "application/pdf", size = -1))
            withContext(Dispatchers.IO) {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { pdf ->
                        count = pdf.pageCount
                        for (i in 0 until pdf.pageCount) {
                            pdf.openPage(i).use { page ->
                                val w = (width * 1.5f).toInt()  // a little extra for zooming in
                                val h = (w.toFloat() * page.height / page.width).toInt()
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                withContext(Dispatchers.Main) { pages.add(bmp) }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) { error = "This PDF can't be shown: ${e.friendly()}" }
    }
    val zoom = rememberTransformableState { z, pan, _ ->
        scale = (scale * z).coerceIn(1f, 5f)
        offset = if (scale == 1f) androidx.compose.ui.geometry.Offset.Zero else offset + pan
    }
    Page(title, onBack = onBack) {
        ErrorBox(error)
        if (pages.isEmpty() && error == null) Loading()
        if (count > 0) Muted("$count page${if (count == 1) "" else "s"} · pinch to zoom")
        Column(Modifier.fillMaxWidth().transformable(zoom).graphicsLayer(scaleX = scale, scaleY = scale,
            translationX = offset.x, translationY = offset.y), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pages.forEach { bmp ->
                Surface(shape = MaterialTheme.shapes.small, shadowElevation = 2.dp) {
                    Image(bmp.asImageBitmap(), null, Modifier.fillMaxWidth().background(Color.White))
                }
            }
        }
    }
}

