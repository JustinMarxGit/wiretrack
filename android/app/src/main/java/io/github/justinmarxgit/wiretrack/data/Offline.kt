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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.security.MessageDigest

/** What a refusal means for something that was waiting to be sent. */
object Refusal {
    /**
     * True when it's about the moment, not about the change: the server has trouble or is busy, or the person has to
     * sign in again or set up two-step sign-in first. It stays in the queue then.
     */
    fun passes(status: Int, code: String): Boolean =
        status >= 500 || status in setOf(401, 408, 425, 429) || (status == 403 && code == "restricted")
}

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
        /** Who made it (Session.account); null in ones from before 0.14 */
        val account: String? = null,
    ) {
        /** What was typed, so it can still be read (and copied) when the server won't take it. */
        val text: String get() = listOf("title", "description", "note", "body").mapNotNull { k ->
            (body?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        }.joinToString("\n")
    }

    /** A change the server refused. It keeps the change itself, so nothing typed is lost. */
    @Serializable
    data class Problem(val label: String, val message: String, val at: Long = System.currentTimeMillis(),
                       val change: Pending? = null)

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val cacheDir get() = File(context.filesDir, "offline/cache").apply { mkdirs() }
    private val outboxFile get() = File(context.filesDir, "offline/outbox.json")
    private val problemsFile get() = File(context.filesDir, "offline/problems.json")

    private val _online = MutableStateFlow(true)
    /** False after a request couldn't reach the server, true again after one could. */
    val online: StateFlow<Boolean> = _online.asStateFlow()

    /** Who is signed in, or null when nobody is (set by the app) */
    var account: () -> String? = { null }

    // Everything on the phone, also what someone else signed in here before left behind; screens only see their own
    private var allPending = load<List<Pending>>(outboxFile) ?: emptyList()
    private var allProblems = load<List<Problem>>(problemsFile) ?: emptyList()

    private val _outbox = MutableStateFlow(allPending.filter { it.account == null })
    val outbox: StateFlow<List<Pending>> = _outbox.asStateFlow()

    private val _problems = MutableStateFlow(allProblems.filter { it.change?.account == null })
    /** Changes the server refused when they were finally sent (e.g. the ticket was deleted meanwhile). */
    val problems: StateFlow<List<Problem>> = _problems.asStateFlow()

    private val _held = MutableStateFlow(0)
    /** Changes of someone who was signed in here before; they're sent when that person signs in again. */
    val held: StateFlow<Int> = _held.asStateFlow()

    private fun mine(p: Pending?) = p?.account == null || p.account == account()

    /** Changes that don't say whose they are (made by 0.13, or before the server said who this is) become [account]'s. */
    fun claim(account: String) = change(
        { list -> list.map { if (it.account == null) it.copy(account = account) else it } },
        { list -> list.map { p -> if (p.change != null && p.change.account == null) p.copy(change = p.change.copy(account = account)) else p } })

    /** After someone signed in: shows their own waiting changes. */
    @Synchronized
    fun publish() {
        _outbox.value = allPending.filter { mine(it) }
        _problems.value = allProblems.filter { mine(it.change) }
        _held.value = allPending.size + allProblems.size - _outbox.value.size - _problems.value.size
    }

    @Synchronized
    private fun change(pending: (List<Pending>) -> List<Pending> = { it }, problems: (List<Problem>) -> List<Problem> = { it }) {
        val before = allPending to allProblems
        allPending = pending(allPending)
        allProblems = problems(allProblems)
        // Problems first: closed in between, a refused change is there twice rather than not at all
        if (allProblems != before.second) store(problemsFile, allProblems)
        if (allPending != before.first) store(outboxFile, allPending)
        publish()
    }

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

    /** Signing out on purpose removes this person's unsent changes too. */
    fun forget() {
        change({ list -> list.filterNot { mine(it) } }, { list -> list.filterNot { mine(it.change) } })
        clearCache()
    }

    fun forgetHeld() = change({ list -> list.filter { mine(it) } }, { list -> list.filter { mine(it.change) } })

    /** A wiped phone keeps nothing, whoever it belonged to. */
    fun wipe() {
        change({ emptyList() }, { emptyList() })
        File(context.filesDir, "offline").deleteRecursively()
        clearCache()
    }

    // Outbox --------------------------------------------------------------------------------------

    fun enqueue(p: Pending) {
        val stamped = if (p.account == null) p.copy(account = account()) else p
        change({ list -> if (list.any { it.id == p.id }) list else list + stamped })
    }

    fun pendingFor(owner: String, kind: String? = null) =
        _outbox.value.filter { it.owner == owner && (kind == null || it.kind == kind) }

    fun dismissProblem(p: Problem) {
        change(problems = { it - p })
    }

    /** Puts a refused change back in the queue. */
    fun retry(p: Problem) {
        val again = p.change ?: return
        change({ list -> if (list.any { it.id == again.id }) list else list + again }, { it - p })
    }

    fun discard(p: Pending) {
        change({ list -> list.filterNot { it.id == p.id } })
    }

    /** Set by the app: something was sent, so uploads that waited for it (photos on a new ticket) can go */
    var onSent: (() -> Unit)? = null

    /** Sends what's waiting, oldest first. Stops at the first one that can't get through (still offline). */
    fun flush(api: Api) = scope.launch {
        lock.withLock {
            var sentAny = false
            while (account() != null) {
                val next = _outbox.value.firstOrNull() ?: break
                var problem: Problem? = null
                try {
                    api.call(next.method, next.path, next.body)
                } catch (e: OfflineException) {
                    break
                } catch (e: ApiException) {
                    if (Refusal.passes(e.status, e.code)) break
                    problem = Problem(next.label, e.friendly(), change = next)
                }
                // By id: it may have been discarded, or another one, while this was on its way
                change({ list -> list.filterNot { it.id == next.id } }, { if (problem != null) it + problem else it })
                sentAny = true
            }
            if (sentAny) {
                _sent.update { it + 1 }
                onSent?.invoke()
            }
        }
    }

    /** Downloads what's needed to keep working offline: lists, open tickets, sites, items, checklists. */
    fun prefetch(api: Api, canInventory: Boolean, canTime: Boolean) = scope.launch {
        if (!lock.tryLock()) return@launch
        try {
            // Each on its own: a role that can't see one of these still gets the rest
            val lists = buildList<suspend () -> Unit> {
                add { api.me() }; add { api.meta() }; add { api.people() }; add { api.sites() }; add { api.prefs() }
                add { api.tickets(open = true) }
                if (canInventory) { add { api.inventoryMeta() }; add { api.templates() } }
                if (canTime) add { api.timer() }
            }
            for (fetch in lists) {
                runCatching { fetch() }
                if (!_online.value) return@launch
            }
            // Every ticket, item, site, time entry and to-do: only what changed since last time
            runCatching { sync?.invoke(); markSynced() }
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
            if (p == null) {  // who is signed in isn't known yet
                delay(1000)
                continue
            }
            if (_online.value) {
                flush(api).join()
                // Coming straight back (from the camera, say) doesn't need everything asked again
                if (System.currentTimeMillis() - _lastSync.value > 60_000) prefetch(api, p.first, p.second).join()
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
