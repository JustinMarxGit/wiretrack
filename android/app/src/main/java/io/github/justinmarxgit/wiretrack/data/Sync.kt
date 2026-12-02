package io.github.justinmarxgit.wiretrack.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.boolean
import java.time.OffsetDateTime

/**
 * Keeps [LocalStore] up to date with only what changed (GET /api/sync/...): tickets with their notes and photos,
 * sites, items, time and to-dos, and what was deleted. Runs when the app opens, comes back online, every 15 minutes
 * while it's open, and in the background with the inbox check.
 */
class Sync(private val api: Api, private val store: LocalStore) {
    private val lock = Mutex()
    private val _last = MutableStateFlow(store.meta("synced_at"))
    /** When the last full sync finished (ISO time), or null if it never has */
    val last: StateFlow<String?> = _last.asStateFlow()
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    val synced get() = store.meta("synced_at") != null

    suspend fun run() {
        if (!lock.tryLock()) return
        _running.value = true
        try {
            // Who I am and which queues I'm in, for filtering on the phone
            runCatching { store.setMeta("me", api.me().id) }
            runCatching { store.setMeta("my_queues", api.meta().queues.filter { it.mine }.joinToString(",") { it.id }) }
            pull("tickets", "ticket")
            prune()
            pull("sites", "site")
            pull("items", "item")
            pull("time", "time")
            pull("todos", "todo")
            deletions()
            val now = OffsetDateTime.now().toString()
            store.setMeta("synced_at", now)
            _last.value = now
        } finally {
            _running.value = false
            lock.unlock()
        }
    }

    private suspend fun page(path: String): JsonObject =
        api.json.parseToJsonElement(api.call("GET", path, save = false)).jsonObject

    /** Everything of one kind changed since its cursor, a page at a time. */
    private suspend fun pull(kind: String, type: String) {
        var since = store.meta("since_$kind")?.toLongOrNull() ?: 0L
        while (true) {
            val p = page("/api/sync/$kind?since=$since")
            val rows = p["rows"]?.jsonArray.orEmpty()
            store.put(type, rows.mapNotNull { r -> r.jsonObject["id"]?.jsonPrimitive?.content?.let { it to r.toString() } })
            val next = p["next"]?.jsonPrimitive?.long ?: since
            store.setMeta("since_$kind", next.toString())
            if (p["more"]?.jsonPrimitive?.boolean != true || next == since) break
            since = next
        }
    }

    /** Tickets I can no longer see go; ones I newly can (followed, put in my queue) come. */
    private suspend fun prune() {
        val visible = (page("/api/sync/ticket-ids")["ids"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet() ?: return
        val have = store.ids("ticket")
        store.delete("ticket", have - visible)
        (visible - have).chunked(100).forEach { ids ->
            val rows = page("/api/sync/tickets?ids=" + ids.joinToString(","))["rows"]?.jsonArray.orEmpty()
            store.put("ticket", rows.mapNotNull { r -> r.jsonObject["id"]?.jsonPrimitive?.content?.let { it to r.toString() } })
        }
    }

    private suspend fun deletions() {
        var since = store.meta("since_deleted")?.toLongOrNull() ?: 0L
        val types = mapOf("tickets" to "ticket", "sites" to "site", "items" to "item", "time_entries" to "time", "todos" to "todo")
        while (true) {
            val p = page("/api/sync/deleted?since=$since")
            p["rows"]?.jsonArray.orEmpty().groupBy({ it.jsonObject["table"]?.jsonPrimitive?.content }, { it.jsonObject["id"]?.jsonPrimitive?.content })
                .forEach { (table, ids) -> types[table]?.let { store.delete(it, ids.filterNotNull()) } }
            val next = p["next"]?.jsonPrimitive?.long ?: since
            store.setMeta("since_deleted", next.toString())
            if (p["more"]?.jsonPrimitive?.boolean != true || next == since) break
            since = next
        }
    }

    fun counts(): Map<String, Int> = listOf("ticket", "site", "item", "time", "todo").associateWith { store.count(it) }

    fun clear() {
        store.clear()
        _last.value = null
    }
}
