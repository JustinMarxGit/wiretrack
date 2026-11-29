package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.justinmarxgit.wiretrack.WireTrackApp

/** Picks the screen from the session: connect → sign in → required security steps → the app. */
@Composable
fun AppRoot(app: WireTrackApp) {
    val state by app.session.state.collectAsState()
    when {
        state.serverUrl == null -> ConnectScreen(app)
        !state.signedIn -> LoginScreen(app, state.endedBecause)
        "password_change" in state.restrictions -> ChangePasswordScreen(app, forced = true, onDone = {})
        "mfa_setup" in state.restrictions -> TwoFactorScreen(app, forced = true, onDone = {})
        else -> HomeScreen(app)
    }
}
