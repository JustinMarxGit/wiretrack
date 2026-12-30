package io.github.justinmarxgit.wiretrack.ui

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.BuildConfig
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.ApiException
import io.github.justinmarxgit.wiretrack.data.LoginResult
import io.github.justinmarxgit.wiretrack.data.Provider
import io.github.justinmarxgit.wiretrack.data.SignInOptions
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.security.SecureRandom

fun deviceName(): String {
    val maker = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
    return if (Build.MODEL.startsWith(maker, ignoreCase = true)) Build.MODEL else "$maker ${Build.MODEL}"
}

private fun randomToken(bytes: Int = 32): String {
    val b = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
    return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}

private fun challengeFor(verifier: String): String = Base64.encodeToString(
    MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
    Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
)

/** Opens single sign-on in the phone's browser; it comes back through wiretrack://auth/callback. */
private fun startSso(context: Context, app: WireTrackApp, provider: Provider) {
    val verifier = randomToken(48)
    val state = randomToken(16)
    app.session.saveSso(verifier, state)
    val url = Uri.parse(app.api.url("/api/auth/oidc/${provider.id}/start")).buildUpon()
        .appendQueryParameter("redirect_uri", "wiretrack://auth/callback")
        .appendQueryParameter("code_challenge", challengeFor(verifier))
        .appendQueryParameter("code_challenge_method", "S256")
        .appendQueryParameter("state", state)
        .appendQueryParameter("device_name", deviceName())
        .appendQueryParameter("platform", "android")
        .build()
    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, url)
}

@Composable
fun LoginScreen(app: WireTrackApp, endedBecause: String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var options by remember { mutableStateOf<SignInOptions?>(null) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var challenge by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    var recovery by remember { mutableStateOf(false) }
    var showAdminLogin by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(endedBecause) }
    var notice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        try {
            options = app.api.options()
        } catch (e: Exception) {
            error = e.friendly()
            options = SignInOptions()
        }
    }

    // The browser came back from single sign-on
    LaunchedEffect(Unit) {
        app.ssoReturns.collect { uri ->
            app.ssoReturns.resetReplayCache()
            val saved = app.session.takeSso()
            val wtError = uri.getQueryParameter("wt_error")
            when {
                wtError == "pending" -> notice = uri.getQueryParameter("error_description")
                uri.getQueryParameter("error") != null ->
                    error = uri.getQueryParameter("error_description") ?: "Single sign-on didn't work. Try again."
                saved == null || saved.second != uri.getQueryParameter("state") ->
                    error = "That sign-in didn't start here. Try again."
                else -> {
                    busy = true
                    try {
                        app.session.signedIn(app.api.exchange(uri.getQueryParameter("code") ?: "", saved.first))
                    } catch (e: Exception) {
                        error = e.friendly()
                    } finally {
                        busy = false
                    }
                }
            }
        }
    }

    fun finish(result: LoginResult) {
        if (result.mfaRequired) {
            challenge = result.challenge
            code = ""
        } else {
            app.session.signedIn(result)
        }
    }

    fun signIn() {
        busy = true; error = null
        scope.launch {
            try {
                finish(app.api.login(username.trim(), password, deviceName()))
            } catch (e: Exception) {
                error = e.friendly()
            } finally {
                busy = false
            }
        }
    }

    fun sendCode() {
        val c = challenge ?: return
        busy = true; error = null
        scope.launch {
            try {
                finish(app.api.loginMfa(c, code.trim(), recovery))
            } catch (e: ApiException) {
                error = e.friendly()
                if (e.code == "challenge_expired") challenge = null
            } catch (e: Exception) {
                error = e.friendly()
            } finally {
                busy = false
            }
        }
    }

    if (challenge != null) {
        Page("Two-step sign-in", onBack = { challenge = null; error = null }) {
            Muted(if (recovery) "Enter one of your recovery codes. Each one works once."
                  else "Enter the 6-digit code from your authenticator app.")
            if (recovery) Field(code, { code = it; error = null }, "Recovery code", keyboard = KeyboardType.Ascii, done = ::sendCode)
            else {
                // Ready to type, and password managers offer the code without a tap
                val here = remember { FocusRequester() }
                LaunchedEffect(Unit) { here.requestFocus() }
                CodeField(code, { code = it; error = null }, "Code", done = ::sendCode, modifier = Modifier.focusRequester(here))
            }
            ErrorBox(error)
            BigButton("Sign in", ::sendCode, busy = busy, enabled = code.isNotBlank())
            TextButton(onClick = { recovery = !recovery; code = ""; error = null }) {
                Text(if (recovery) "Use the authenticator app instead" else "Lost your phone? Use a recovery code")
            }
        }
        return
    }

    Page("Sign in") {
        Muted(app.session.serverUrl ?: "")
        val opts = options
        if (opts == null) {
            Loading()
            return@Page
        }
        notice?.let { NoteBox(it) }
        ErrorBox(error)
        for (p in opts.providers) {
            BigButton("Sign in with ${p.name}", { startSso(context, app, p) }, busy = busy)
        }
        val passwordForm = opts.password || (opts.passwordAdminOnly && showAdminLogin) || opts.providers.isEmpty()
        if (opts.providers.isNotEmpty() && passwordForm) HorizontalDivider(Modifier.padding(vertical = 4.dp))
        if (passwordForm) {
            Field(username, { username = it; error = null }, "Username or email", fill = ContentType.Username)
            PasswordField(password, { password = it; error = null }, done = ::signIn, fill = ContentType.Password)
            if (opts.providers.isEmpty()) {
                BigButton("Sign in", ::signIn, busy = busy, enabled = username.isNotBlank() && password.isNotEmpty())
            } else {
                SecondButton("Sign in with password", ::signIn, enabled = !busy && username.isNotBlank() && password.isNotEmpty())
            }
        } else if (opts.passwordAdminOnly) {
            TextButton(onClick = { showAdminLogin = true }) { Text("Admin sign-in with password") }
        }
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = { app.session.setServer(null) }) { Text("Use a different server") }
        Text("WireTrack ${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

