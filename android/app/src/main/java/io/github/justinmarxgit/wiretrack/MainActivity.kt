package io.github.justinmarxgit.wiretrack

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.justinmarxgit.wiretrack.ui.AppRoot
import io.github.justinmarxgit.wiretrack.ui.WireTrackTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        val app = application as WireTrackApp
        setContent {
            WireTrackTheme {
                AppRoot(app)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "wiretrack" && uri.host == "auth") {
            (application as WireTrackApp).ssoReturns.tryEmit(uri)
        }
    }
}
