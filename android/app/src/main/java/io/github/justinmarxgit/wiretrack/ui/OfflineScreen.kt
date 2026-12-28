package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.Me
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun whenText(ms: Long) = if (ms == 0L) "never" else SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault()).format(Date(ms))

/** What's kept for working without signal, and what's waiting to be sent. */
@Composable
fun OfflineScreen(app: WireTrackApp, me: Me?, onBack: () -> Unit) {
    val online by app.offline.online.collectAsState()
    val outbox by app.offline.outbox.collectAsState()
    val problems by app.offline.problems.collectAsState()
    val held by app.offline.held.collectAsState()
    var deleteHeld by remember { mutableStateOf(false) }
    val lastSync by app.offline.lastSync.collectAsState()
    val syncing by app.sync.running.collectAsState()
    val counts = androidx.compose.runtime.remember(lastSync, syncing) { app.sync.counts() }
    Page("Working offline", onBack = onBack) {
        NoteBox(if (online) "Connected to the server." else "No connection to the server. You can keep working: " +
            "changes wait on this phone and are sent when the connection is back.")
        Text("Tickets, sites, the inventory and checklists are kept on this phone so they open without signal. " +
            "Without signal you can add tickets and notes, change a ticket's status, fill in checklists and log time.")
        Muted("Last synced: ${whenText(lastSync)}. Only what changed is fetched, every 15 minutes while the app is open " +
            "and in the background now and then.")
        Text("On this phone: ${counts["ticket"]} tickets, ${counts["site"]} sites, ${counts["item"]} inventory entries, " +
            "${counts["time"]} time entries, ${counts["todo"]} to-dos.")
        SecondButton(if (syncing) "Syncing…" else "Sync now", onClick = {
            app.offline.prefetch(app.api, me?.can("inventory.view") == true, me?.can("time.track") == true)
        }, enabled = online && !syncing)

        Text("Waiting to send (${outbox.size})", style = MaterialTheme.typography.titleSmall)
        if (outbox.isEmpty()) Muted("Nothing waiting.")
        else SecondButton("Send now", onClick = { app.offline.flush(app.api) }, enabled = online)
        outbox.forEach { p ->
            ListItem(headlineContent = { Text(p.label) },
                supportingContent = { Text(whenText(p.createdAt)) },
                trailingContent = { TextButton(onClick = { app.offline.discard(p) }) { Text("Discard") } })
        }

        if (problems.isNotEmpty()) {
            Text("Couldn't be saved", style = MaterialTheme.typography.titleSmall)
            Muted("The server refused these, e.g. the ticket was deleted meanwhile. Hold the text to copy it.")
            problems.forEach { p ->
                ListItem(headlineContent = { Text(p.label) },
                    supportingContent = {
                        Column {
                            Text(p.message)
                            p.change?.text?.takeIf { it.isNotBlank() }?.let { SelectionContainer { Text(it) } }
                            Row {
                                if (p.change != null) TextButton(onClick = { app.offline.retry(p); app.offline.flush(app.api) }) {
                                    Text("Try again") }
                                TextButton(onClick = { app.offline.dismissProblem(p) }) { Text("Delete") }
                            }
                        }
                    })
            }
        }

        if (held > 0) {
            Text("From someone else", style = MaterialTheme.typography.titleSmall)
            Muted("$held change${if (held == 1) "" else "s"} by someone who was signed in on this phone before. " +
                "They're sent when that person signs in here again.")
            SecondButton("Delete them", onClick = { deleteHeld = true })
        }
        if (deleteHeld) AlertDialog(onDismissRequest = { deleteHeld = false },
            title = { Text("Delete someone else's changes?") },
            text = { Text("They were never sent to the server, so they can't be brought back.") },
            confirmButton = { TextButton(onClick = { deleteHeld = false; app.offline.forgetHeld() }) {
                Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleteHeld = false }) { Text("Keep them") } })
    }
}

/** The thin strip at the top while there's no connection or something is waiting. */
@Composable
fun OfflineStrip(app: WireTrackApp, onClick: () -> Unit) {
    val online by app.offline.online.collectAsState()
    val outbox by app.offline.outbox.collectAsState()
    val problems by app.offline.problems.collectAsState()
    if (online && outbox.isEmpty() && problems.isEmpty()) return
    val text = when {
        !online && outbox.isNotEmpty() -> "Offline · ${outbox.size} change${if (outbox.size == 1) "" else "s"} waiting to send"
        !online -> "Offline · showing what's saved on this phone"
        outbox.isNotEmpty() -> "Sending ${outbox.size} change${if (outbox.size == 1) "" else "s"}…"
        else -> "${problems.size} change${if (problems.size == 1) "" else "s"} couldn't be saved · tap to see"
    }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, onClick = onClick) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.CloudOff, null, Modifier.padding(end = 8.dp))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}
