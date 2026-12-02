package io.github.justinmarxgit.wiretrack.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.security.MessageDigest

/**
 * Working without signal.
 *
 * Every answer the server gives is kept on the phone, and screens fall back to that copy when the server can't be
 * reached. Changes made meanwhile (new tickets, notes, status, checklist answers, time) wait in the outbox and are
 * sent, in order, as soon as the connection is back. Each one carries its own id, so sending twice is harmless.
 */
class Offline(private val context: Context) {
    @Serializable
    data class Pending(
        val id: String,
        val method: String,
        val path: String,
        val body: JsonObject? = null,
        /** What it is, for people: "Note on 20261129-3" */
        val label: String,
        val kind: String = "",
        /** The ticket, item or checklist it belongs to, so its screen can show it straight away */
        val owner: String? = null,
        val createdAt: Long = System.currentTimeMillis(),
    )

    @Serializable
    data class Problem(val label: String, val message: String, val at: Long = System.currentTimeMillis())

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val cacheDir get() = File(context.filesDir, "offline/cache").apply { mkdirs() }
    private val outboxFile get() = File(context.filesDir, "offline/outbox.json")
    private val problemsFile get() = File(context.filesDir, "offline/problems.json")

    private val _online = MutableStateFlow(true)
    /** False after a request couldn't reach the server, true again after one could. */
    val online: StateFlow<Boolean> = _online.asStateFlow()

    private val _outbox = MutableStateFlow(load<List<Pending>>(outboxFile) ?: emptyList())
    val outbox: StateFlow<List<Pending>> = _outbox.asStateFlow()

    private val _problems = MutableStateFlow(load<List<Problem>>(problemsFile) ?: emptyList())
    /** Changes the server refused when they were finally sent (e.g. the ticket was deleted meanwhile). */
    val problems: StateFlow<List<Problem>> = _problems.asStateFlow()

    /** Bumped after the outbox sent something, so open screens reload. */
    private val _sent = MutableStateFlow(0)
    val sent: StateFlow<Int> = _sent.asStateFlow()

    private val _lastSync = MutableStateFlow(context.getSharedPreferences("offline", 0).getLong("last_sync", 0))
    /** When everything was last downloaded for offline use (0 = never). */
    val lastSync: StateFlow<Long> = _lastSync.asStateFlow()

    fun markOnline(value: Boolean) {
        val was = _online.value
        _online.value = value
        if (value && !was) onReconnect?.invoke()
    }

    /** Set by the app: send the outbox, retry uploads, refresh the offline copy. */
    var onReconnect: (() -> Unit)? = null

    fun watchNetwork() {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) onReconnect?.invoke()
            }
        })
    }

    // Saved copies --------------------------------------------------------------------------------

    private fun keyFile(path: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(path.toByteArray())
        return File(cacheDir, digest.joinToString("") { "%02x".format(it) } + ".json")
    }

    fun save(path: String, body: String) {
        runCatching {
            val f = keyFile(path)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(body)
            tmp.renameTo(f)
        }
    }

    fun saved(path: String): String? = runCatching { keyFile(path).takeIf { it.exists() }?.readText() }.getOrNull()

    /** Answers from the synced copy (set by the app) */
    var answers: LocalAnswers? = null

    /** The delta sync, run after the small lists are fetched (set by the app) */
    var sync: (suspend () -> Unit)? = null

    fun markSynced() {
        val t = System.currentTimeMillis()
        _lastSync.value = t
        context.getSharedPreferences("offline", 0).edit().putLong("last_sync", t).apply()
    }

    /** Saved copies go when someone signs out, so the next person never sees them. */
    fun clearCache() {
        File(context.filesDir, "offline/cache").deleteRecursively()
        _lastSync.value = 0
        context.getSharedPreferences("offline", 0).edit().remove("last_sync").apply()
    }

    /** A wiped phone (or signing out on purpose) removes everything, unsent changes included. */
    fun wipe() {
        File(context.filesDir, "offline").deleteRecursively()
        _outbox.value = emptyList()
        _problems.value = emptyList()
        _lastSync.value = 0
        context.getSharedPreferences("offline", 0).edit().clear().apply()
    }

    // Outbox --------------------------------------------------------------------------------------

    fun enqueue(p: Pending) {
        _outbox.update { list -> if (list.any { it.id == p.id }) list else list + p }
        store(outboxFile, _outbox.value)
    }

    fun pendingFor(owner: String, kind: String? = null) =
        _outbox.value.filter { it.owner == owner && (kind == null || it.kind == kind) }

    fun dismissProblem(p: Problem) {
        _problems.update { it - p }
        store(problemsFile, _problems.value)
    }

    fun discard(p: Pending) {
        _outbox.update { it - p }
        store(outboxFile, _outbox.value)
    }

    /** Sends what's waiting, oldest first. Stops at the first one that can't get through (still offline). */
    fun flush(api: Api) = scope.launch {
        lock.withLock {
            var sentAny = false
            while (true) {
                val next = _outbox.value.firstOrNull() ?: break
                try {
                    api.call(next.method, next.path, next.body)
                } catch (e: OfflineException) {
                    break
                } catch (e: ApiException) {
                    if (e.status >= 500) break  // the server is having trouble: try again later
                    _problems.update { it + Problem(next.label, e.friendly()) }
                    store(problemsFile, _problems.value)
                }
                _outbox.update { it.drop(1) }
                store(outboxFile, _outbox.value)
                sentAny = true
            }
            if (sentAny) _sent.update { it + 1 }
        }
    }

    /** Downloads what's needed to keep working offline: lists, open tickets, sites, items, checklists. */
    fun prefetch(api: Api, canInventory: Boolean, canTime: Boolean) = scope.launch {
        if (!lock.tryLock()) return@launch
        try {
            runCatching {
                api.me(); api.meta(); api.people(); api.sites(); api.prefs()
                api.tickets(open = true)
                if (canInventory) { api.inventoryMeta(); api.templates() }
                if (canTime) api.timer()
                // Every ticket, item, site, time entry and to-do: only what changed since last time
                sync?.invoke()
                markSynced()
            }
        } finally {
            lock.unlock()
        }
    }

    /** Keeps the offline copy fresh while the app is open. */
    fun keepFresh(api: Api, perms: () -> Pair<Boolean, Boolean>?) = scope.launch {
        // While offline, a quick knock every 20 seconds notices when the server is back (same Wi-Fi, server restarted)
        launch {
            while (true) {
                delay(20_000)
                if (!_online.value) runCatching { api.call("GET", "/api/status", auth = false) }
            }
        }
        while (true) {
            val p = perms()
            if (p != null && _online.value) {
                flush(api).join()
                prefetch(api, p.first, p.second).join()
            }
            delay(15 * 60 * 1000L)
        }
    }

    private inline fun <reified T> load(f: File): T? =
        runCatching { if (f.exists()) json.decodeFromString<T>(f.readText()) else null }.getOrNull()

    private inline fun <reified T> store(f: File, value: T) {
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(json.encodeToString(value))
            tmp.renameTo(f)
        }
    }
}
