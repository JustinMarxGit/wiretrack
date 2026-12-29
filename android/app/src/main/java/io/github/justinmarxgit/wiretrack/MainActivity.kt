package io.github.justinmarxgit.wiretrack

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import android.graphics.Color
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.justinmarxgit.wiretrack.ui.AppRoot
import io.github.justinmarxgit.wiretrack.ui.WireTrackTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        val app = application as WireTrackApp
        setContent {
            val look by app.looks.look.collectAsState()
            // The navigation bar's buttons follow the app's light/dark choice, not just the phone's
            val dark = when (look.theme) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
            LaunchedEffect(dark) {
                // The bar at the top is dark either way, so its icons are always light
                enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT), navigationBarStyle =
                    if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT))
            }
            WireTrackTheme(look) {
                AppRoot(app)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        if (intent?.getBooleanExtra(io.github.justinmarxgit.wiretrack.data.PlanAlarms.EXTRA_PLAN, false) == true &&
            intent.getStringExtra(io.github.justinmarxgit.wiretrack.data.Alerts.EXTRA_TICKET) == null) {
            (application as WireTrackApp).openPlan.value = true
            return
        }
        intent?.getStringExtra(io.github.justinmarxgit.wiretrack.data.Alerts.EXTRA_TICKET)?.let {
            (application as WireTrackApp).openTicket.value = it
            return
        }
        if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { (application as WireTrackApp).sharedPlace.value = it }
            return
        }
        val uri = intent?.data ?: return
        if (uri.scheme == "wiretrack" && uri.host == "auth") {
            (application as WireTrackApp).ssoReturns.tryEmit(uri)
        }
    }
}
