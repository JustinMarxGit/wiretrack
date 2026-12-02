package io.github.justinmarxgit.wiretrack.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.justinmarxgit.wiretrack.MainActivity
import io.github.justinmarxgit.wiretrack.R
import io.github.justinmarxgit.wiretrack.WireTrackApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * The inbox badge and phone notifications. There are no Google services (F-Droid), so the phone asks the server:
 * every 30 seconds while the app is open, and about every 15 minutes in the background (WorkManager).
 *
 * What each person wants is kept on the server (More → Notifications): the server leaves out the kinds they turned
 * off and marks the inbox-only ones; the phone keeps a copy for quiet hours and pausing, which only it can act on.
 * Each kind has its own Android channel, so sounds and importance can be set per kind in Android's settings too.
 */
class Alerts(private val app: WireTrackApp) {
    private val store = app.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _settings = MutableStateFlow(runCatching {
        store.getString("settings", null)?.let { app.api.json.decodeFromString(NotifySettings.serializer(), it) }
    }.getOrNull() ?: NotifySettings())
    val settings: StateFlow<NotifySettings> = _settings.asStateFlow()

    /** Keeps the phone's copy, so quiet hours and pausing work in the background and without signal. */
    fun keep(s: NotifySettings) {
        _settings.value = s
        store.edit().putString("settings", app.api.json.encodeToString(NotifySettings.serializer(), s)).apply()
    }

    private val _unread = MutableStateFlow(0)
    val unread: StateFlow<Int> = _unread.asStateFlow()

    /** Asks the server for the count, and shows phone notifications for anything new. */
    fun refresh() = scope.launch { check(notify = true) }

    suspend fun check(notify: Boolean) {
        if (!app.session.state.value.signedIn) return
        val count = runCatching { app.api.inboxCount() }.getOrNull() ?: return
        _unread.value = count.unread
        val seen = store.getLong("seen_rev", -1)
        if (seen < 0) {
            store.edit().putLong("seen_rev", count.latestRev).apply()  // first run: don't replay the whole inbox
            return
        }
        if (count.latestRev <= seen) return
        val fresh = runCatching { app.api.inbox(unread = true, afterRev = seen) }.getOrNull() ?: return
        store.edit().putLong("seen_rev", count.latestRev).apply()
        runCatching { app.api.notifySettings() }.getOrNull()?.let { keep(it.settings) }
        if (!notify) return
        val now = java.time.ZonedDateTime.now()
        val s = _settings.value
        if (paused(s, now)) return
        val quiet = quiet(s.quiet, now)
        if (quiet && s.quiet.mode == "hide") return
        fresh.filter { it.push }.take(5).forEach { show(it, silent = quiet) }
    }

    private fun allowed() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** A channel per kind, in a "Tickets" group, so Android's own settings can set each one's sound. */
    fun channels() {
        val nm = app.getSystemService(NotificationManager::class.java)
        if (KIND_CHANNELS.all { nm.getNotificationChannel(channel(it.first)) != null }) return
        nm.createNotificationChannelGroup(android.app.NotificationChannelGroup("tickets", "Tickets"))
        KIND_CHANNELS.forEach { (kind, name, about) ->
            nm.createNotificationChannel(NotificationChannel(channel(kind), name, NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = about; group = "tickets" })
        }
        nm.deleteNotificationChannel(CHANNEL)  // the single channel from before 0.9
    }

    private fun show(n: InboxItem, silent: Boolean) {
        if (!allowed()) return
        val nm = app.getSystemService(NotificationManager::class.java)
        channels()
        val intent = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_TICKET, n.ticketId).putExtra(EXTRA_NOTIFICATION, n.id)
        val tap = PendingIntent.getActivity(app, n.id.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val kind = n.kind.takeIf { k -> KIND_CHANNELS.any { it.first == k } } ?: "note"
        val notification = NotificationCompat.Builder(app, channel(kind))
            .setSilent(silent)
            .setSmallIcon(R.drawable.ic_stat_wiretrack)
            .setContentTitle(n.title)
            .setContentText(n.body.ifBlank { n.actor })
            .setStyle(NotificationCompat.BigTextStyle().bigText(n.body.ifBlank { n.title }))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setGroup("tickets")
            .build()
        runCatching { nm.notify(n.id.hashCode(), notification) }
    }

    /** While the app is open: the badge stays current and new things pop up straight away. */
    fun watch() = scope.launch {
        channels()  // so Android's settings list each kind from the start
        while (true) {
            check(notify = true)
            delay(30_000)
        }
    }

    /** In the background: WorkManager wakes the app about every 15 minutes (when there's a connection). */
    fun schedule() {
        val request = PeriodicWorkRequestBuilder<AlertsWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork("inbox", ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun signedOut() {
        WorkManager.getInstance(app).cancelUniqueWork("inbox")
        store.edit().clear().apply()
        _unread.value = 0
    }

    companion object {
        const val CHANNEL = "tickets"
        fun channel(kind: String) = "ticket_$kind"
        val KIND_CHANNELS = listOf(
            Triple("sent", "Sent to me", "Someone sends you a ticket"),
            Triple("assigned", "Assigned to me", "A ticket is assigned to you"),
            Triple("mention", "@mentions", "Someone writes @you in a note"),
            Triple("note", "New notes", "Notes on tickets you follow"),
            Triple("status", "Status changes", "Status changes on tickets you follow"),
            Triple("absorbed", "Absorbed tickets", "A ticket you follow is absorbed into another"),
            Triple("due_today", "Due today", "Your tickets due today"),
            Triple("overdue", "Overdue", "Your tickets past their due day"),
            Triple("queue", "In my queues", "A ticket lands in a queue you're in"),
            Triple("recurring", "Recurring tickets", "A recurring ticket is made for you"),
        )

        fun paused(s: NotifySettings, now: java.time.ZonedDateTime): Boolean = s.pausedUntil?.let {
            runCatching { java.time.OffsetDateTime.parse(it).toInstant().isAfter(now.toInstant()) }.getOrDefault(false)
        } ?: false

        /** In quiet hours now? A span over midnight (19:00–07:00) belongs to the day it starts on. */
        fun quiet(q: QuietHours, now: java.time.ZonedDateTime): Boolean {
            if (!q.on) return false
            val start = runCatching { java.time.LocalTime.parse(q.start) }.getOrNull() ?: return false
            val end = runCatching { java.time.LocalTime.parse(q.end) }.getOrNull() ?: return false
            val t = now.toLocalTime()
            val day = now.dayOfWeek.value
            return when {
                start == end -> day in q.days
                start < end -> t >= start && t < end && day in q.days
                t >= start -> day in q.days
                t < end -> (if (day == 1) 7 else day - 1) in q.days
                else -> false
            }
        }
        const val EXTRA_TICKET = "ticket_id"
        const val EXTRA_NOTIFICATION = "notification_id"
    }
}

class AlertsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as WireTrackApp
        app.alerts.check(notify = true)
        runCatching { app.sync.run() }  // so the phone's copy is current even if the app isn't opened
        app.planAlarms.refresh().join()  // keeps plan reminders right after changes made on another phone
        return Result.success()
    }
}
