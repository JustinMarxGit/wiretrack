package io.github.justinmarxgit.wiretrack.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.justinmarxgit.wiretrack.WireTrackApp
import io.github.justinmarxgit.wiretrack.data.FollowInfo
import io.github.justinmarxgit.wiretrack.data.KindChoice
import io.github.justinmarxgit.wiretrack.data.NotifyKindInfo
import io.github.justinmarxgit.wiretrack.data.NotifySettings
import io.github.justinmarxgit.wiretrack.data.friendly
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private val DAYS = listOf(1 to "Mon", 2 to "Tue", 3 to "Wed", 4 to "Thu", 5 to "Fri", 6 to "Sat", 7 to "Sun")
private val PAUSED_AT = DateTimeFormatter.ofPattern("EEE HH:mm")

/**
 * What to be told about, kind by kind: on the phone and in the inbox, in the inbox only, or not at all. Notes and
 * changes can be limited to tickets assigned to you; following can be switched off per reason; quiet hours and
 * pausing keep the phone still. Kept on the server, so it's the same on every phone; saved as you change it.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(app: WireTrackApp, open: (Sub) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var kinds by remember { mutableStateOf<List<NotifyKindInfo>>(emptyList()) }
    var follow by remember { mutableStateOf<List<FollowInfo>>(emptyList()) }
    val kept by app.alerts.settings.collectAsState()
    var settings by remember { mutableStateOf(kept) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf<Job?>(null) }
    var picking by remember { mutableStateOf<String?>(null) }  // "start" or "end" of quiet hours
    var refresh by remember { mutableStateOf(0) }
    val allowed = remember(refresh) {
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    LaunchedEffect(Unit) { while (true) { delay(1500); refresh++ } }  // permission changed in Android's settings

    LaunchedEffect(Unit) {
        try {
            val r = app.api.notifySettings()
            kinds = r.kinds; follow = r.follow; settings = r.settings; app.alerts.keep(r.settings); loaded = true
        } catch (e: Exception) { error = e.friendly() }
    }

    // Saved a moment after the last change, so flicking through options is one save
    fun change(s: NotifySettings) {
        settings = s
        saving?.cancel()
        saving = scope.launch {
            delay(600)
            try { app.alerts.keep(app.api.saveNotifySettings(s).settings); error = null }
            catch (e: Exception) { error = "Not saved: " + e.friendly() }
        }
    }
    fun kind(key: String) = settings.kinds[key] ?: KindChoice()

    picking?.let { which ->
        val now = runCatching { LocalTime.parse(if (which == "start") settings.quiet.start else settings.quiet.end) }
            .getOrNull() ?: LocalTime.of(19, 0)
        val state = rememberTimePickerState(now.hour, now.minute, is24Hour = true)
        AlertDialog(properties = keepOpen, onDismissRequest = { picking = null }, text = { TimePicker(state) },
            confirmButton = { TextButton(onClick = {
                val t = "%02d:%02d".format(state.hour, state.minute)
                change(settings.copy(quiet = if (which == "start") settings.quiet.copy(start = t) else settings.quiet.copy(end = t)))
                picking = null
            }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { picking = null }) { Text("Cancel") } })
    }

    Page("Notifications", onBack = onBack) {
        ErrorBox(error)
        if (!allowed) Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Android is blocking WireTrack's notifications, so only the inbox gets them.",
                    color = MaterialTheme.colorScheme.onErrorContainer)
                OutlinedButton(onClick = {
                    if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                }) { Text("Allow notifications") }
            }
        }

        // Pause -------------------------------------------------------------------------------------------
        val paused = io.github.justinmarxgit.wiretrack.data.Alerts.paused(settings, ZonedDateTime.now())
        Text("Pause", style = MaterialTheme.typography.titleMedium)
        Muted(if (paused) "Phone notifications are paused until " + runCatching {
            java.time.OffsetDateTime.parse(settings.pausedUntil).atZoneSameInstant(java.time.ZoneId.systemDefault()).format(PAUSED_AT)
        }.getOrDefault("later") + ". Everything still goes to the inbox."
            else "Keep the phone still for a while; everything still goes to the inbox.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            fun until(t: ZonedDateTime) = change(settings.copy(pausedUntil = t.toOffsetDateTime().toString()))
            val now = ZonedDateTime.now()
            FilterChip(false, { until(now.plusHours(1)) }, { Text("1 hour") })
            FilterChip(false, { until(now.plusHours(3)) }, { Text("3 hours") })
            FilterChip(false, { until(now.toLocalDate().plusDays(1).atTime(7, 0).atZone(now.zone)) }, { Text("Until 07:00") })
            if (paused) FilterChip(true, { change(settings.copy(pausedUntil = null)) }, { Text("Resume now") })
        }

        HorizontalDivider()
        Text("What to be told about", style = MaterialTheme.typography.titleMedium)
        Muted("Phone: a notification and the inbox. Inbox: only in the inbox. Off: not at all.")
        if (!loaded && error == null) Loading()
        kinds.forEach { k ->
            val c = kind(k.key)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(k.label, style = MaterialTheme.typography.titleSmall)
                if (k.about.isNotBlank()) Muted(k.about)
                val levels = listOf("phone" to "Phone", "inbox" to "Inbox", "off" to "Off")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    levels.forEachIndexed { i, (key, label) ->
                        SegmentedButton(selected = c.level == key, shape = SegmentedButtonDefaults.itemShape(i, levels.size),
                            onClick = { change(settings.copy(kinds = settings.kinds + (k.key to c.copy(level = key)))) }) {
                            Text(label)
                        }
                    }
                }
                if (k.follower && c.level != "off") FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(c.scope == "following", {
                        change(settings.copy(kinds = settings.kinds + (k.key to c.copy(scope = "following"))))
                    }, { Text("Tickets I follow") })
                    FilterChip(c.scope == "mine", {
                        change(settings.copy(kinds = settings.kinds + (k.key to c.copy(scope = "mine"))))
                    }, { Text("Only tickets assigned to me") })
                }
            }
        }

        HorizontalDivider()
        Text("Follow automatically", style = MaterialTheme.typography.titleMedium)
        Muted("Following a ticket is what brings its notes and changes. Choose when that happens by itself; " +
            "the bell on a ticket still follows or stops following it.")
        follow.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(f.label, Modifier.weight(1f))
                Switch(settings.follow[f.key] ?: true, { on -> change(settings.copy(follow = settings.follow + (f.key to on))) })
            }
        }

        HorizontalDivider()
        val q = settings.quiet
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Quiet hours", style = MaterialTheme.typography.titleMedium)
                Muted("No buzzing after work. The inbox still gets everything.")
            }
            Switch(q.on, { change(settings.copy(quiet = q.copy(on = it))) })
        }
        if (q.on) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("From")
                OutlinedButton(onClick = { picking = "start" }) { Text(q.start) }
                Text("to")
                OutlinedButton(onClick = { picking = "end" }) { Text(q.end) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DAYS.forEach { (d, label) ->
                    FilterChip(d in q.days, {
                        change(settings.copy(quiet = q.copy(days = if (d in q.days) q.days - d else (q.days + d).sorted())))
                    }, { Text(label) })
                }
            }
            Text("During quiet hours", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(q.mode == "silent", { change(settings.copy(quiet = q.copy(mode = "silent"))) },
                    { Text("Show them silently") })
                FilterChip(q.mode == "hide", { change(settings.copy(quiet = q.copy(mode = "hide"))) },
                    { Text("Don't show them") })
            }
        }

        HorizontalDivider()
        Text("On this phone", style = MaterialTheme.typography.titleMedium)
        MenuRow("Plan reminders", "The morning summary and reminders before to-dos",
            Icons.Outlined.Alarm) { open(Sub.PlanSettings) }
        MenuRow("Sounds and vibration", "Android's settings: a sound per kind, pop-ups, the lock screen",
            Icons.Outlined.NotificationsActive) {
            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
        Muted("Time on site shows a quiet notification while it's on; Android needs it. Turn it off in Time on site.")
    }
}
