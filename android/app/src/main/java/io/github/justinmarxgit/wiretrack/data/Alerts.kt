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
 */
class Alerts(private val app: WireTrackApp) {
    private val store = app.getSharedPreferences("alerts", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
        if (notify) fresh.take(5).forEach { show(it) }
    }

    private fun allowed() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun show(n: InboxItem) {
        if (!allowed()) return
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Tickets", NotificationManager.IMPORTANCE_DEFAULT)
            .apply { description = "Tickets sent or assigned to you, @mentions, and changes on tickets you follow" })
        val intent = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_TICKET, n.ticketId).putExtra(EXTRA_NOTIFICATION, n.id)
        val tap = PendingIntent.getActivity(app, n.id.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(app, CHANNEL)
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
        const val EXTRA_TICKET = "ticket_id"
        const val EXTRA_NOTIFICATION = "notification_id"
    }
}

class AlertsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as WireTrackApp
        app.alerts.check(notify = true)
        app.planAlarms.refresh().join()  // keeps plan reminders right after changes made on another phone
        return Result.success()
    }
}
