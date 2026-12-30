package io.github.justinmarxgit.wiretrack.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.PersistableBundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.TotpSetup
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch

/** For passwords, recovery codes and keys: Android 13 and newer then doesn't show them in its "copied" preview. */
fun copy(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    cm.setPrimaryClip(clip)
}

private fun qr(text: String, size: Int = 512): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
fun ChangePasswordScreen(app: WireTrackApp, forced: Boolean, onDone: () -> Unit) {
    var current by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun save() {
        if (new != repeat) { error = "The new passwords don't match."; return }
        busy = true; error = null
        scope.launch {
            try {
                val r = app.api.changePassword(current, new)
                app.session.setRestrictions(r.restrictions)
                onDone()
            } catch (e: Exception) {
                error = e.friendly()
            } finally {
                busy = false
            }
        }
    }

    Page(if (forced) "Choose your password" else "Change password", onBack = if (forced) null else onDone) {
        if (forced) Muted("Your admin gave you a temporary password. Pick your own to carry on.")
        PasswordField(current, { current = it; error = null }, if (forced) "Temporary password" else "Current password", fill = ContentType.Password)
        PasswordField(new, { new = it; error = null }, "New password", supporting = "At least 10 characters", fill = ContentType.NewPassword)
        PasswordField(repeat, { repeat = it; error = null }, "Repeat new password", done = ::save, fill = ContentType.NewPassword)
        ErrorBox(error)
        BigButton("Save password", ::save, busy = busy, enabled = current.isNotEmpty() && new.length >= 10 && repeat.isNotEmpty())
        if (forced) TextButton(onClick = { app.session.signOut() }) { Text("Sign out") }
    }
}

@Composable
fun TwoFactorScreen(app: WireTrackApp, forced: Boolean, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var setup by remember { mutableStateOf<TotpSetup?>(null) }
    var code by remember { mutableStateOf("") }
    var codes by remember { mutableStateOf<List<String>?>(null) }
    var restrictionsAfter by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showQr by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try { setup = app.api.totpSetup() } catch (e: Exception) { error = e.friendly() }
    }

    val saved = codes
    if (saved != null) {
        Page("Save your recovery codes") {
            Muted("If you lose your phone, each of these codes gets you in once. Keep them somewhere safe, " +
                "like a password manager. They won't be shown again.")
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
                SelectionContainer {
                    Text(saved.joinToString("\n"), Modifier.fillMaxWidth().padding(16.dp),
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium)
                }
            }
            SecondButton("Copy all", { copy(context, "WireTrack recovery codes", saved.joinToString("\n")) })
            BigButton("I've saved them", {
                app.session.setRestrictions(restrictionsAfter)
                onDone()
            })
        }
        return
    }

    fun enable() {
        busy = true; error = null
        scope.launch {
            try {
                val r = app.api.totpEnable(code.trim())
                restrictionsAfter = r.restrictions
                codes = r.codes
            } catch (e: Exception) {
                error = e.friendly()
            } finally {
                busy = false
            }
        }
    }

    Page("Two-step sign-in", onBack = if (forced) null else onDone) {
        if (forced) Muted("Your role needs two-step sign-in: a code from an authenticator app on top of your password.")
        val s = setup
        if (s == null) {
            ErrorBox(error)
            if (error == null) Loading()
            return@Page
        }
        Text("1. Add WireTrack to your authenticator app", style = MaterialTheme.typography.titleMedium)
        Muted("Any app works, for example Aegis or 2FAS (both free on F-Droid).")
        BigButton("Open in authenticator app", {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.uri)))
            } catch (e: ActivityNotFoundException) {
                error = "No authenticator app is installed. Install one, or type the key below into it."
            }
        })
        TextButton(onClick = { showQr = !showQr }) { Text(if (showQr) "Hide QR code" else "Show a QR code (for another device)") }
        if (showQr) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Image(remember(s.uri) { qr(s.uri).asImageBitmap() }, "QR code for your authenticator app",
                    Modifier.size(220.dp).background(Color.White).padding(8.dp))
            }
        }
        Muted("Or type this key into the app:")
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
            SelectionContainer {
                Text(s.secret.chunked(4).joinToString(" "), Modifier.fillMaxWidth().padding(14.dp),
                    fontFamily = FontFamily.Monospace)
            }
        }
        TextButton(onClick = { copy(context, "WireTrack key", s.secret) }) { Text("Copy key") }
        Text("2. Enter the code it shows", style = MaterialTheme.typography.titleMedium)
        CodeField(code, { code = it; error = null }, "6-digit code", done = ::enable)
        ErrorBox(error)
        BigButton("Turn on two-step sign-in", ::enable, busy = busy, enabled = code.trim().length == 6)
        if (forced) TextButton(onClick = { app.session.signOut() }) { Text("Sign out") }
    }
}
