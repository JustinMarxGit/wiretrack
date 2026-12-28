package io.github.justinmarxgit.wiretrack.data

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.justinmarxgit.wiretrack.MainActivity
import io.github.justinmarxgit.wiretrack.R
import io.github.justinmarxgit.wiretrack.WireTrackApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Plan reminders, scheduled on the phone so they come on time even without signal: the morning summary of the
 * day, and "starts in 10 minutes" before each timed to-do. The plan is kept on the phone each time it's loaded.
 */
class PlanAlarms(private val app: WireTrackApp) {
    @Serializable
    data class Kept(val todos: List<Todo> = emptyList(), val due: List<DueTicket> = emptyList())

    private val json = Json { ignoreUnknownKeys = true }
    private val store = app.getSharedPreferences("plan", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val alarms get() = app.getSystemService(AlarmManager::class.java)

    /** Exact timing needs a permission on newer Android; without it reminders can be a few minutes late. */
    fun exact(): Boolean = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()

    fun kept(): Kept = runCatching { json.decodeFromString<Kept>(store.getString("kept", "")!!) }.getOrDefault(Kept())

    /** Fetches the next two days and schedules everything again. */
    fun refresh() = scope.launch {
        if (!app.session.state.value.signedIn) return@launch
        val today = LocalDate.now()
        runCatching { app.api.calendar(today.toString(), today.plusDays(1).toString()) }.getOrNull()?.let {
            store.edit().putString("kept", json.encodeToString(Kept(it.todos, it.due))).apply()
        }
        schedule()
    }

    fun schedule() {
        val settings = app.looks.plan.value
        val kept = kept()
        // Morning summary: the next time it's that time
        cancel(MORNING_ID, ACTION_MORNING)
        settings.morning?.let { m ->
            val at = runCatching { LocalTime.parse(m) }.getOrNull() ?: return@let
            var next = LocalDateTime.of(LocalDate.now(), at)
            if (!next.isAfter(LocalDateTime.now())) next = next.plusDays(1)
            set(MORNING_ID, next, Intent(app, PlanAlarmReceiver::class.java).setAction(ACTION_MORNING))
        }
        // Before each timed to-do (not done yet)
        val old = store.getStringSet("scheduled", emptySet())!!
        old.forEach { cancel(it.hashCode(), ACTION_BEFORE) }
        val now = LocalDateTime.now()
        val ids = mutableSetOf<String>()
        settings.beforeMinutes?.let { before ->
            kept.todos.filter { !it.done && it.day != null && it.startTime != null }.forEach { t ->
                val start = runCatching { LocalDateTime.of(LocalDate.parse(t.day), LocalTime.parse(t.startTime)) }.getOrNull()
                    ?: return@forEach
                val at = start.minusMinutes(before.toLong())
                if (at.isAfter(now)) {
                    set(t.id.hashCode(), at, Intent(app, PlanAlarmReceiver::class.java).setAction(ACTION_BEFORE)
                        .putExtra("id", t.id).putExtra("title", t.title).putExtra("time", t.startTime)
                        .putExtra("where", listOfNotNull(t.site, t.ticketNumber).joinToString(" · ")))
                    ids += t.id
                }
            }
        }
        store.edit().putStringSet("scheduled", ids).apply()
    }

    private fun pending(id: Int, intent: Intent?) = PendingIntent.getBroadcast(app, id,
        intent ?: Intent(app, PlanAlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or
            (if (intent == null) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT))

    private fun set(id: Int, at: LocalDateTime, intent: Intent) {
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val p = pending(id, intent) ?: return
        if (exact()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, p)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, p)
    }

    // Android only finds the alarm again when the action is the one it was set with
    private fun cancel(id: Int, action: String) {
        PendingIntent.getBroadcast(app, id, Intent(app, PlanAlarmReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)?.let { alarms.cancel(it) }
    }

    fun signedOut() {
        cancel(MORNING_ID, ACTION_MORNING)
        store.getStringSet("scheduled", emptySet())!!.forEach { cancel(it.hashCode(), ACTION_BEFORE) }
        store.edit().clear().apply()
    }

    fun notify(id: Int, title: String, text: String, ticketId: String? = null) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Plan", NotificationManager.IMPORTANCE_HIGH)
            .apply { description = "Your morning summary and reminders before planned to-dos" })
        val open = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_PLAN, true).apply { ticketId?.let { putExtra(Alerts.EXTRA_TICKET, it) } }
        val tap = PendingIntent.getActivity(app, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(id, NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_stat_wiretrack)
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(tap).setAutoCancel(true).build())
    }

    companion object {
        const val CHANNEL = "plan"
        const val ACTION_MORNING = "io.github.justinmarxgit.wiretrack.PLAN_MORNING"
        const val ACTION_BEFORE = "io.github.justinmarxgit.wiretrack.PLAN_BEFORE"
        const val EXTRA_PLAN = "open_plan"
        const val MORNING_ID = 4711
    }
}

class PlanAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as WireTrackApp
        val plan = app.planAlarms
        when (intent.action) {
            PlanAlarms.ACTION_BEFORE -> {
                val title = intent.getStringExtra("title") ?: return
                val before = app.looks.plan.value.beforeMinutes ?: 0
                val where = intent.getStringExtra("where").orEmpty()
                plan.notify(intent.getStringExtra("id").hashCode(), "In $before min: $title",
                    listOfNotNull(intent.getStringExtra("time")?.let { "Starts at $it" }, where.ifBlank { null }).joinToString(" · "))
            }
            PlanAlarms.ACTION_MORNING -> {
                val done = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        // Fresh from the server if there's signal, otherwise what the phone kept
                        val today = LocalDate.now()
                        val data = runCatching { app.api.calendar(today.toString(), today.toString()) }.getOrNull()
                            ?: plan.kept().let { k -> CalendarData(k.todos.filter { it.day == today.toString() },
                                k.due.filter { it.dueDate == today.toString() }) }
                        val todos = data.todos.filter { !it.done && it.day == today.toString() }
                        val due = data.due.filter { it.dueDate <= today.toString() }
                        val lines = todos.map { listOfNotNull(it.startTime, it.title, it.site).joinToString(" · ") } +
                            due.map { "Due: ${it.number} ${it.title}" + (it.dueTime?.let { t -> " at $t" } ?: "") }
                        val title = if (lines.isEmpty()) "Nothing planned for today" else
                            "Today: ${todos.size} to-do${if (todos.size == 1) "" else "s"}" +
                                (if (due.isNotEmpty()) ", ${due.size} due" else "")
                        plan.notify(PlanAlarms.MORNING_ID, title, lines.joinToString("\n").ifBlank { "Add to-dos in the Plan tab." })
                        plan.refresh()  // and set up tomorrow's
                    } finally { done.finish() }
                }
            }
            Intent.ACTION_BOOT_COMPLETED, "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" -> plan.schedule()
        }
    }
}
