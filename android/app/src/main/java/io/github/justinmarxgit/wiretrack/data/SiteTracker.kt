package io.github.justinmarxgit.wiretrack.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import io.github.justinmarxgit.wiretrack.MainActivity
import io.github.justinmarxgit.wiretrack.R
import io.github.justinmarxgit.wiretrack.WireTrackApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Knows which job site the phone is at.
 *
 * With "Time on site" on, a small background service watches the location (no Google services: the phone's own
 * location, GPS only near sites) and records each visit: arrived, left. Visits go to the server, which turns them
 * into suggested time entries. Without it, the app still checks once when opened, so lists can show what's here.
 */
class SiteTracker(private val app: WireTrackApp) {
    @Serializable
    data class Spot(val id: String, val name: String, val lat: Double, val lon: Double, val radius: Int)

    @Serializable
    data class VisitRecord(val id: String, val siteId: String, val enteredAt: String, val leftAt: String? = null,
                           val account: String? = null)

    data class Here(val id: String, val name: String, val since: Long)

    private val json = Json { ignoreUnknownKeys = true }
    private val store = app.getSharedPreferences("tracker", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    private val _here = MutableStateFlow<Here?>(null)
    /** The site the phone is at, or null. */
    val here: StateFlow<Here?> = _here.asStateFlow()

    private val _enabled = MutableStateFlow(store.getBoolean("enabled", false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private var spots: List<Spot> = load("spots") ?: emptyList()
    private var open: VisitRecord? = load("open")
    private var waiting: List<VisitRecord> = load("waiting") ?: emptyList()

    private inline fun <reified T> load(key: String): T? =
        runCatching { store.getString(key, null)?.let { json.decodeFromString<T>(it) } }.getOrNull()

    private inline fun <reified T> keep(key: String, value: T?) =
        store.edit().putString(key, value?.let { json.encodeToString(it) }).apply()

    fun hasForeground(context: Context = app) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackground(context: Context = app) = Build.VERSION.SDK_INT < 29 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun setEnabled(on: Boolean) {
        store.edit().putBoolean("enabled", on).apply()
        _enabled.value = on
        if (on) resume() else {
            app.stopService(Intent(app, TrackerService::class.java))
            leave(System.currentTimeMillis())
        }
    }

    /** Starts the service again (app opened, phone restarted) if it's switched on and allowed. */
    fun resume() {
        if (!_enabled.value || !hasForeground() || !hasBackground() || !app.session.state.value.signedIn) return
        runCatching { ContextCompat.startForegroundService(app, Intent(app, TrackerService::class.java)) }
    }

    /** The session ended: stop looking, but keep the visits that haven't been sent. */
    fun pause() {
        app.stopService(Intent(app, TrackerService::class.java))
        leave(System.currentTimeMillis())
    }

    /** Visits that don't say whose they are yet become [account]'s. */
    fun claim(account: String) {
        waiting = waiting.map { if (it.account == null) it.copy(account = account) else it }
        keep("waiting", waiting)
        open = open?.let { if (it.account == null) it.copy(account = account) else it }
        keep("open", open)
    }

    /** Someone else's phone from here on: they switch this on for themselves. Unsent visits wait for whose they are. */
    fun handOver() = reset { true }

    /** Signed out on purpose: this person's visits go too ([everyone]: a wiped phone). */
    fun forget(everyone: Boolean = false) {
        val account = app.session.account
        reset { !everyone && it.account != null && it.account != account }
    }

    private fun reset(stays: (VisitRecord) -> Boolean) {
        app.stopService(Intent(app, TrackerService::class.java))
        open = null; waiting = waiting.filter(stays); spots = emptyList()
        keep<VisitRecord>("open", null); keep("waiting", waiting); keep("spots", spots)
        store.edit().putBoolean("enabled", false).apply()
        _enabled.value = false
        _here.value = null
    }

    /** Sites with a location, refreshed from the server (or the offline copy). */
    suspend fun refreshSites(): List<Spot> {
        runCatching { app.api.sites() }.getOrNull()?.let { list ->
            spots = list.filter { it.latitude != null && it.longitude != null && !it.archived }
                .map { Spot(it.id, it.name, it.latitude!!, it.longitude!!, it.radiusM.coerceIn(20, 2000)) }
            keep("spots", spots)
        }
        return spots
    }

    fun distanceTo(spot: Spot, loc: Location): Float {
        val out = FloatArray(1)
        Location.distanceBetween(loc.latitude, loc.longitude, spot.lat, spot.lon, out)
        return out[0]
    }

    /** Nearest site's distance in metres (how fast the service should look). */
    fun nearest(loc: Location): Float = spots.minOfOrNull { distanceTo(it, loc) } ?: Float.MAX_VALUE

    /** A new position: arriving somewhere, still there, or gone. */
    fun onLocation(loc: Location, record: Boolean) {
        if (loc.hasAccuracy() && loc.accuracy > 150) return  // too vague to tell sites apart
        val slack = if (loc.hasAccuracy()) minOf(loc.accuracy, 40f) else 25f
        val current = _here.value
        if (current != null) {
            val spot = spots.firstOrNull { it.id == current.id }
            // A little extra before calling it "left", so standing at the edge doesn't flicker
            if (spot != null && distanceTo(spot, loc) <= spot.radius + slack + 50) return
            if (record) leave(loc.time) else _here.value = null
        }
        val arrived = spots.filter { distanceTo(it, loc) <= it.radius + slack }.minByOrNull { distanceTo(it, loc) } ?: return
        _here.value = Here(arrived.id, arrived.name, loc.time)
        if (record) {
            open = VisitRecord(UUID.randomUUID().toString(), arrived.id, iso(loc.time), account = app.session.account)
            keep("open", open)
            queue(open!!)
        }
    }

    private fun leave(at: Long) {
        open?.let { queue(it.copy(leftAt = iso(maxOf(at, System.currentTimeMillis() - 60_000)))) }
        open = null
        keep<VisitRecord>("open", null)
        _here.value = null
    }

    private fun iso(ms: Long) = OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms), java.time.ZoneId.systemDefault()).toString()

    private fun queue(v: VisitRecord) {
        waiting = waiting.filterNot { it.id == v.id } + v
        keep("waiting", waiting)
        flush()
    }

    /** Sends visits waiting on the phone (they wait while there's no signal). */
    fun flush() = scope.launch {
        lock.withLock {
            val account = app.api.account ?: return@withLock
            val batch = waiting.filter { it.account == null || it.account == account }
            if (batch.isEmpty()) return@withLock
            runCatching {
                app.api.saveVisits(batch.map { v ->
                    buildJsonObject {
                        put("id", v.id); put("site_id", v.siteId); put("entered_at", v.enteredAt)
                        v.leftAt?.let { put("left_at", it) }
                    }
                })
            }.onSuccess {
                waiting = waiting.filterNot { w -> batch.any { it.id == w.id && it.leftAt == w.leftAt } }
                keep("waiting", waiting)
            }
        }
    }

    /** One quick look when the app opens (no background tracking needed), for "showing what's here". */
    @android.annotation.SuppressLint("MissingPermission")  // hasForeground() just below checks it
    fun checkOnce() = scope.launch {
        if (!hasForeground()) return@launch
        if (spots.isEmpty()) refreshSites()
        val lm = app.getSystemService(LocationManager::class.java) ?: return@launch
        val last = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 10 * 60_000 }
            .minByOrNull { if (it.hasAccuracy()) it.accuracy else 999f }
        if (last != null && !_enabled.value) onLocation(last, record = false)
        if (Build.VERSION.SDK_INT >= 30 && !_enabled.value) {
            val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) } ?: return@launch
            runCatching {
                lm.getCurrentLocation(provider, null, ContextCompat.getMainExecutor(app)) { loc ->
                    if (loc != null) onLocation(loc, record = false)
                }
            }
        }
    }

    fun restoreOpenVisit() {
        val o = open ?: return
        val spot = spots.firstOrNull { it.id == o.siteId } ?: return
        if (_here.value == null) _here.value = Here(spot.id, spot.name,
            runCatching { OffsetDateTime.parse(o.enteredAt).toInstant().toEpochMilli() }.getOrDefault(System.currentTimeMillis()))
    }
}

/** The background part of "Time on site": a quiet notification while it runs, as Android requires. */
class TrackerService : Service(), LocationListener {
    private val tracker get() = (application as WireTrackApp).tracker
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var band = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("tracking", "Time on site", NotificationManager.IMPORTANCE_LOW)
            .apply { description = "Shown while WireTrack notices which job site you're at" })
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(1, notification(null))
        } catch (e: Exception) {
            stopSelf()  // not allowed right now (permission taken away): try again when the app opens
            return START_NOT_STICKY
        }
        tracker.restoreOpenVisit()
        scope.launch {
            tracker.refreshSites()
            listen(2)
            tracker.here.collect { here -> nm.notify(1, notification(here)) }
        }
        return START_STICKY
    }

    private fun notification(here: SiteTracker.Here?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = here?.let {
            "At ${it.name} since " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it.since))
        } ?: "Not at a job site"
        return Notification.Builder(this, "tracking")
            .setSmallIcon(R.drawable.ic_stat_wiretrack)
            .setContentTitle("Time on site")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    // 0: near a site (GPS, often) · 1: within a couple of km (GPS, now and then) · 2: far (network, rarely)
    private fun listen(newBand: Int) {
        if (newBand == band) return
        band = newBand
        val lm = getSystemService(LocationManager::class.java) ?: return
        runCatching { lm.removeUpdates(this) }
        val (provider, ms, metres) = when (newBand) {
            0 -> Triple(LocationManager.GPS_PROVIDER, 20_000L, 10f)
            1 -> Triple(LocationManager.GPS_PROVIDER, 60_000L, 50f)
            else -> Triple(LocationManager.NETWORK_PROVIDER, 180_000L, 150f)
        }
        val use = if (runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)) provider
            else listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
                .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) } ?: return
        try {
            lm.requestLocationUpdates(use, ms, metres, this, Looper.getMainLooper())
            // The passive provider adds fixes other apps asked for, for free
            lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 30_000L, 20f, this, Looper.getMainLooper())
        } catch (e: SecurityException) {
            stopSelf()
        }
    }

    override fun onLocationChanged(location: Location) {
        tracker.onLocation(location, record = true)
        val d = tracker.nearest(location)
        listen(when { d < 400 || tracker.here.value != null -> 0; d < 2500 -> 1; else -> 2 })
    }

    @Deprecated("Needed for older Android")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    override fun onDestroy() {
        runCatching { getSystemService(LocationManager::class.java)?.removeUpdates(this) }
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onDestroy()
    }
}

/** After a restart (or an update) the tracker comes back on if it was on. */
class TrackerBoot : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as WireTrackApp).tracker.resume()
    }
}
