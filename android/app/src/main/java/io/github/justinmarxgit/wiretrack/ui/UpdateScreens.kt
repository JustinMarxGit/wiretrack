package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.BuildConfig
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.AppUpdates
import io.github.justinmarxgit.wiretrack.data.ServerUpdate
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AppUpdateScreen(app: WireTrackApp, onBack: () -> Unit) {
    val updates = app.appUpdates
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(true) }
    var release by remember { mutableStateOf<AppUpdates.Release?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var testBuilds by remember { mutableStateOf(updates.includeTestBuilds) }
    var recheck by remember { mutableStateOf(0) }

    LaunchedEffect(recheck) {
        if (!updates.enabled) { checking = false; return@LaunchedEffect }
        checking = true; error = null
        try { release = updates.check() } catch (e: Exception) { error = "Couldn't check for updates: ${e.friendly()}" }
        finally { checking = false }
    }

    Page("App updates", onBack = onBack) {
        Text("WireTrack ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleLarge)
        if (!updates.enabled) {
            NoteBox("This copy of WireTrack is updated by the app store it came from (for example F-Droid).")
            return@Page
        }
        ErrorBox(error)
        val r = release
        when {
            checking -> Muted("Checking for a newer version…")
            r == null && error == null -> NoteBox("You have the newest version.")
            r != null -> {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
                    Text("${r.name.ifBlank { r.tag }} is available" + if (r.prerelease) " (test build)" else "",
                        Modifier.fillMaxWidth().padding(14.dp), color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.titleMedium)
                }
                if (r.body.isNotBlank()) Text(r.body.take(1500))
                val p = progress
                if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                BigButton(if (p == null) "Download and install" else "Downloading…", {
                    progress = 0f; error = null
                    scope.launch {
                        try { updates.install(r) { progress = it } } catch (e: Exception) { error = e.friendly() }
                        finally { progress = null }
                    }
                }, busy = p != null)
                Muted("Android asks to confirm. The first time, allow WireTrack to install apps.")
            }
        }
        SecondButton("Check again", { recheck++ }, enabled = !checking)
        ListItem(
            headlineContent = { Text("Include test builds") },
            supportingContent = { Text("Get new features earlier. They're tried out, but may have rough edges.") },
            trailingContent = { Switch(checked = testBuilds, onCheckedChange = { testBuilds = it; updates.includeTestBuilds = it; recheck++ }) },
        )
    }
}

private val STEPS = listOf(
    "backup" to "Backing up the database",
    "download" to "Downloading",
    "install" to "Installing",
    "restart" to "Restarting",
)

@Composable
fun ServerScreen(app: WireTrackApp, isAdmin: Boolean, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<ServerUpdate?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<String?>(null) }   // set while an update we started runs
    var outcome by remember { mutableStateOf<String?>(null) }
    var unreachable by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(false) }
    var storage by remember { mutableStateOf<io.github.justinmarxgit.wiretrack.data.StorageStatus?>(null) }

    LaunchedEffect(isAdmin) {
        if (isAdmin) storage = runCatching { app.api.storage() }.getOrNull()
    }
    LaunchedEffect(Unit) {
        while (true) {
            try {
                val now = app.api.serverUpdate(refresh)
                refresh = false
                info = now
                unreachable = false
                error = null
                val t = target
                if (t != null) {
                    when {
                        "v${now.version}" == t || now.version == t.removePrefix("v") -> {
                            outcome = "The server is now on WireTrack ${now.version}."; target = null
                        }
                        now.progress?.state == "failed" -> { outcome = now.progress.message; target = null }
                    }
                }
            } catch (e: io.github.justinmarxgit.wiretrack.data.ApiException) {
                error = if (e.status == 404) "This server is older than in-app updates. Run wiretrack-update on the " +
                    "server once; after that it can be updated from here." else e.friendly()
            } catch (e: Exception) {
                // The server restarts part-way through an update; keep trying quietly
                if (target != null) unreachable = true else error = e.friendly()
            }
            delay(if (target != null || info?.checking == true) 1500 else 30000)
        }
    }

    Page("Server", onBack = onBack) {
        Muted(app.session.serverUrl ?: "")
        ErrorBox(error)
        val i = info ?: return@Page Loading()
        Text("WireTrack ${i.version}", style = MaterialTheme.typography.titleLarge)
        outcome?.let { NoteBox(it) }
        if (!isAdmin) {
            Muted("Your admin keeps the server up to date.")
            return@Page
        }
        val running = target != null || i.requested || (i.progress?.state == "running" &&
            System.currentTimeMillis() / 1000 - i.progress.at < 900)
        when {
            running -> {
                Text("Updating${target?.let { " to $it" } ?: ""}", style = MaterialTheme.typography.titleMedium)
                val step = i.progress?.step
                STEPS.forEach { (key, label) ->
                    val index = STEPS.indexOfFirst { it.first == step }
                    val mine = STEPS.indexOfFirst { it.first == key }
                    val mark = when {
                        index < 0 -> "○"
                        mine < index -> "✓"
                        mine == index -> "●"
                        else -> "○"
                    }
                    Row { Text("$mark  $label") }
                }
                if (step == "rollback") ErrorBox(i.progress.message)
                if (unreachable) Muted("The server is restarting…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Muted("Phones keep working; WireTrack is unavailable for about a minute.")
            }
            !i.canUpdate -> NoteBox("This server wasn't installed with the WireTrack installer, so update it the way it was installed.")
            i.updateAvailable && i.latest != null -> {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
                    Text("${i.latest.name.ifBlank { i.latest.tag }} is available", Modifier.fillMaxWidth().padding(14.dp),
                        color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.titleMedium)
                }
                if (i.latest.notes.isNotBlank()) Text(i.latest.notes.take(2000))
                BigButton("Update server", {
                    outcome = null; error = null
                    scope.launch {
                        try { app.api.startServerUpdate(); target = i.latest.tag } catch (e: Exception) { error = e.friendly() }
                    }
                })
                Muted("A backup of the database is made first. If the new version doesn't start, the server goes back to " +
                    "the old one by itself.")
            }
            i.checking -> Muted("Checking for updates…")
            else -> {
                NoteBox("The server has the newest version.")
                SecondButton("Check again", { refresh = true; info = i.copy(checking = true) })
            }
        }
        storage?.let { st ->
            Text("Storage", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            st.warnings.forEach { ErrorBox(it) }
            StorageRow("Photos and videos", st.media)
            StorageRow("Backups", st.backups)
            st.backups.last?.let { Muted("Last backup: ${shortTime(it)}") }
        }
    }
}

private fun bytes(n: Long?): String = when {
    n == null -> "?"
    n >= 1L shl 40 -> "%.1f TB".format(n / (1L shl 40).toDouble())
    n >= 1L shl 30 -> "%.1f GB".format(n / (1L shl 30).toDouble())
    else -> "%d MB".format(n / (1L shl 20))
}

@Composable
private fun StorageRow(label: String, place: io.github.justinmarxgit.wiretrack.data.StoragePlace) {
    val where = when (place.kind) {
        "smb" -> "NAS (Samba): ${place.source}"
        "nfs" -> "NAS (NFS): ${place.source}"
        "s3" -> "S3: ${place.source}"
        "path" -> "Folder: ${place.source}"
        "none" -> "Turned off"
        else -> "The server's own disk"
    }
    val state = when {
        place.connected == false -> "not connected"
        place.free != null -> "${bytes(place.free)} free"
        else -> ""
    }
    ListItem(headlineContent = { Text(label) }, supportingContent = { Text(where + if (state.isNotBlank()) " · $state" else "") })
}
