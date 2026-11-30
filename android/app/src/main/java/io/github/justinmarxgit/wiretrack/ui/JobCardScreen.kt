package io.github.justinmarxgit.wiretrack.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.JobCard
import io.github.justinmarxgit.wiretrack.data.JobCardData
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.launch

private val SECTIONS = listOf(
    "status" to "Status", "dates" to "Opened and finished dates", "electrician" to "Electrician",
    "site" to "Site and address", "customer" to "Customer name and phone", "notes" to "Work notes",
    "parts" to "Parts and materials", "time" to "Time on the job", "absorbed" to "Included (absorbed) tickets",
    "photos" to "Photos",
)

/**
 * The job card before it becomes a PDF: change the words, leave out notes, photos and parts, add what was done and
 * what's recommended. The edits stay with the ticket, so the next report starts from them.
 */
@Composable
fun JobCardScreen(app: WireTrackApp, ticketId: String, number: String, open: (Sub) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<JobCardData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf("") }
    var recommendations by remember { mutableStateOf("") }
    val show = remember { mutableStateMapOf<String, Boolean>() }
    val hiddenNotes = remember { mutableStateListOf<String>() }
    val noteText = remember { mutableStateMapOf<String, String>() }
    val photos = remember { mutableStateListOf<String>() }
    val hiddenParts = remember { mutableStateListOf<String>() }
    var editingNote by remember { mutableStateOf<String?>(null) }

    fun load(d: JobCardData) {
        data = d
        val c = d.card
        title = c.title; description = c.description; summary = c.summary; recommendations = c.recommendations
        show.clear(); SECTIONS.forEach { (k, _) -> show[k] = c.show[k] ?: true }
        hiddenNotes.clear(); hiddenNotes.addAll(c.hiddenNotes)
        noteText.clear(); noteText.putAll(c.noteText)
        photos.clear(); photos.addAll(c.photos ?: d.photos.map { it.id })
        hiddenParts.clear(); hiddenParts.addAll(c.hiddenParts)
    }
    LaunchedEffect(ticketId) { try { load(app.api.jobCard(ticketId)) } catch (e: Exception) { error = e.friendly() } }

    fun card() = JobCard(title.trim(), description.trim(), summary.trim(), recommendations.trim(), show.toMap(),
        hiddenNotes.toList(), noteText.toMap(), photos.toList(), hiddenParts.toList())

    editingNote?.let { nid ->
        val original = data?.notes?.firstOrNull { it.id == nid }?.body ?: ""
        var text by remember(nid) { mutableStateOf(noteText[nid] ?: original) }
        androidx.compose.material3.AlertDialog(properties = keepOpen, onDismissRequest = { editingNote = null },
            title = { Text("Note on the job card") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Muted("Only the job card changes; the note on the ticket stays as it is.")
                    LongTextField(text, { text = it }, minLines = 4)
                }
            },
            confirmButton = { TextButton(onClick = {
                if (text.trim() == original) noteText.remove(nid) else noteText[nid] = text.trim(); editingNote = null
            }) { Text("Done") } },
            dismissButton = { TextButton(onClick = { editingNote = null }) { Text("Cancel") } })
    }

    Page("Job card $number", onBack = onBack, actions = {
        TextButton(enabled = data?.edited == true && !busy, onClick = {
            scope.launch { try { load(app.api.resetJobCard(ticketId)) } catch (e: Exception) { error = e.friendly() } }
        }) { Text("Reset") }
    }) {
        ErrorBox(error)
        val d = data ?: return@Page Loading()
        Muted("Change anything before the PDF is made. It's kept with the ticket, so next time it starts from here. " +
            "Reset goes back to the ticket as it is.")
        Field(title, { title = it }, "Title on the report", supporting = "The PDF is named after it")
        LongTextField(description, { description = it }, label = "Description", minLines = 2)
        LongTextField(summary, { summary = it }, label = "Work carried out (optional)", minLines = 2)
        LongTextField(recommendations, { recommendations = it }, label = "Recommendations and follow-up (optional)", minLines = 2)

        HorizontalDivider()
        Text("What's on it", style = MaterialTheme.typography.titleSmall)
        SECTIONS.forEach { (k, label) ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { show[k] = !(show[k] ?: true) }) {
                Text(label, Modifier.weight(1f)); Switch(show[k] ?: true, { show[k] = it })
            }
        }

        if (show["notes"] != false && d.notes.isNotEmpty()) {
            HorizontalDivider()
            Text("Work notes", style = MaterialTheme.typography.titleSmall)
            Muted("Untick a note to leave it out; tap its text to change it on the job card.")
            d.notes.forEach { n ->
                val on = n.id !in hiddenNotes
                Row(verticalAlignment = Alignment.Top) {
                    Checkbox(on, { if (it) hiddenNotes.remove(n.id) else hiddenNotes.add(n.id) })
                    Column(Modifier.weight(1f).clickable(enabled = on) { editingNote = n.id }.padding(top = 12.dp)) {
                        Muted("${n.author} · ${shortTime(n.createdAt)}" + if (noteText.containsKey(n.id)) " · changed" else "")
                        Text(noteText[n.id] ?: n.body, color = if (on) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
                    }
                }
            }
        }

        if (show["parts"] != false && d.parts.isNotEmpty()) {
            HorizontalDivider()
            Text("Parts and materials", style = MaterialTheme.typography.titleSmall)
            d.parts.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable {
                    if (p.id in hiddenParts) hiddenParts.remove(p.id) else hiddenParts.add(p.id)
                }) {
                    Checkbox(p.id !in hiddenParts, { if (it) hiddenParts.remove(p.id) else hiddenParts.add(p.id) })
                    Text(p.label)
                }
            }
        }

        if (show["photos"] != false && d.photos.isNotEmpty()) {
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Photos (${photos.size} of ${d.photos.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { photos.clear(); photos.addAll(d.photos.map { it.id }) }) { Text("All") }
                TextButton(onClick = { photos.clear() }) { Text("None") }
            }
            Muted("Tap a photo to leave it in or out.")
            d.photos.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { m ->
                        val on = m.id in photos
                        Box(Modifier.weight(1f).aspectRatio(1f)
                            .border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else Color.Gray, MaterialTheme.shapes.small)
                            .clickable { if (on) photos.remove(m.id) else photos.add(m.id) }) {
                            AsyncImage(app.api.thumbUrl(m.id, MediaRevs.of(m.id, m.rev)), "Photo", contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().padding(3.dp), alpha = if (on) 1f else 0.35f)
                            Surface(color = if (on) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.5f),
                                shape = MaterialTheme.shapes.small, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                                Text(if (on) "✓ in" else "out", color = Color.White, style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                    }
                    repeat(3 - row.size) { Box(Modifier.weight(1f)) }
                }
            }
        }

        HorizontalDivider()
        BigButton("Make the PDF", {
            busy = true; error = null
            scope.launch {
                try {
                    val saved = app.api.saveJobCard(ticketId, card())
                    data = saved
                    open(Sub.Pdf("report-$ticketId-${System.currentTimeMillis()}", saved.filename.removeSuffix(".pdf"),
                        app.api.reportUrl(ticketId, photos = true, notes = true)))
                } catch (e: Exception) { error = e.friendly() } finally { busy = false }
            }
        }, busy = busy, enabled = title.isNotBlank())
    }
}
