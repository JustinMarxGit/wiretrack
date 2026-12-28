package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch
import java.net.URI

const val API_VERSION = 1

/** Turns "ticket.example.com" or "https://ticket.example.com/api/docs" into "https://ticket.example.com". */
fun normaliseServer(input: String): String? {
    var s = input.trim().trimEnd('/')
    if (s.isEmpty()) return null
    if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
    return try {
        val u = URI(s)
        if (u.host.isNullOrBlank()) null
        else "${u.scheme}://${u.host}${if (u.port != -1) ":${u.port}" else ""}"
    } catch (e: Exception) {
        null
    }
}

/** On the local network. Whole addresses only: "10.example.com" is a name on the internet. */
internal fun isPrivate(url: String): Boolean {
    val host = try { URI(url).host } catch (e: Exception) { return false } ?: return false
    return host.matches(Regex("""(10\.\d{1,3}|192\.168|172\.(1[6-9]|2\d|3[01]))\.\d{1,3}\.\d{1,3}""")) || host == "localhost" || host.endsWith(".local") || host.endsWith(".lan")
}

@Composable
fun ConnectScreen(app: WireTrackApp) {
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun connect() {
        val url = normaliseServer(address) ?: run { error = "That doesn't look like an address."; return }
        busy = true
        error = null
        scope.launch {
            try {
                val status = app.api.status(url)
                when {
                    status.app != "wiretrack" -> error = "That address answers, but it isn't a WireTrack server."
                    status.apiVersion > API_VERSION -> error = "The server is newer than this app. Update the app."
                    status.apiVersion < API_VERSION -> error = "The server is older than this app. Run wiretrack-update on the server."
                    !status.setupComplete -> error = "The server isn't set up yet. Run wiretrack-setup on it first."
                    url.startsWith("http://") && !isPrivate(url) ->
                        error = "This address isn't encrypted (http). Use the https:// address of your reverse proxy."
                    else -> app.session.setServer(url)
                }
            } catch (e: Exception) {
                error = if (url.startsWith("https://")) "${e.friendly()}\n\nIs the address right, and is the server running?"
                else e.friendly()
            } finally {
                busy = false
            }
        }
    }

    Page(title = "WireTrack") {
        Spacer(Modifier.height(8.dp))
        Text("Connect to your server", style = MaterialTheme.typography.headlineSmall)
        Muted("Enter the address your admin gave you, the one your reverse proxy serves WireTrack on.")
        Field(address, { address = it; error = null }, "Server address", keyboard = KeyboardType.Uri,
            done = ::connect, supporting = "For example ticket.example.com")
        ErrorBox(error)
        BigButton("Connect", ::connect, busy = busy, enabled = address.isNotBlank())
    }
}
