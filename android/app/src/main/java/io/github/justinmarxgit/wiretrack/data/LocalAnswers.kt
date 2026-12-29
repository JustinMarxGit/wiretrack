package io.github.justinmarxgit.wiretrack.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLDecoder
import java.time.LocalDate

/**
 * Answers GET requests from [LocalStore] when there's no signal, the way the server would: one ticket, site or item, or
 * a list filtered and sorted on the phone with the same search and filters the screens send. Returns null for
 * anything it can't answer, so the saved copy of that exact request is used instead.
 */
class LocalAnswers(private val store: LocalStore, private val json: Json) {
    fun answer(pathWithQuery: String): String? {
        if (store.meta("synced_at") == null) return null
        val path = pathWithQuery.substringBefore('?')
        val q = pathWithQuery.substringAfter('?', "").split('&').filter { it.contains('=') }
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val parts = path.trim('/').split('/')
        return when {
            parts == listOf("api", "tickets") -> tickets(q)
            parts.size == 3 && parts[1] == "tickets" && parts[2].length > 30 -> store.get("ticket", parts[2])
            parts == listOf("api", "sites") -> list("site", q["q"]) { it.str("name") + " " + it.str("address") }
                ?.sortedBy { it.str("name").lowercase() }?.let(::encode)
            parts == listOf("api", "items") -> items(q)
            parts.size == 3 && parts[1] == "items" && parts[2].length > 30 -> store.get("item", parts[2])
            parts == listOf("api", "time") -> time(q)
            parts == listOf("api", "todos") && q.isEmpty() -> encode(rows("todo"))
            else -> null
        }
    }

    /** One ticket or item just fetched: newer than the synced copy, so it's what shows when the signal goes. */
    fun keep(path: String, body: String) {
        if (store.meta("synced_at") == null) return
        val parts = path.trim('/').split('/')
        if (parts.size != 3 || parts[2].length <= 30) return
        val type = when (parts[1]) { "tickets" -> "ticket"; "items" -> "item"; else -> return }
        runCatching { store.put(type, listOf(parts[2] to body)) }
    }

    private fun rows(type: String): List<JsonObject> =
        store.all(type).mapNotNull { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }

    private fun list(type: String, query: String?, text: (JsonObject) -> String): List<JsonObject>? {
        val words = query?.trim()?.lowercase()?.split(Regex("\\s+"))?.filter { it.isNotBlank() }.orEmpty()
        return rows(type).filter { r -> words.all { text(r).lowercase().contains(it) } }
    }

    private fun encode(list: List<JsonObject>): String = JsonArray(list).toString()

    private fun tickets(q: Map<String, String>): String? {
        // Lists only the server knows (sent to me, following) use the saved copy
        if (q["following"] == "true" || q["sent_to_me"] == "true") return null
        val me = store.meta("me")
        val myQueues = store.meta("my_queues")?.split(',')?.filter { it.isNotBlank() }?.toSet().orEmpty()
        val today = LocalDate.now().toString()
        var list = list("ticket", q["q"]) { it.str("number") + " " + it.str("title") + " " + it.str("description") +
            " " + it.obj("site")?.str("name").orEmpty() } ?: return null
        q["open"]?.let { open -> list = list.filter { (it["closed_at"].isNull()) == (open == "true") } }
        q["status"]?.let { s -> val keys = s.split(','); list = list.filter { it.str("status") in keys } }
        q["priority"]?.let { s -> val keys = s.split(','); list = list.filter { it.str("priority") in keys } }
        q["site_id"]?.let { id -> list = list.filter { it.obj("site")?.str("id") == id } }
        q["tag"]?.let { tag -> list = list.filter { t -> t["tags"]?.jsonArray?.any { it.jsonPrimitive.content == tag } == true } }
        when (val a = q["assignee"]) {
            null, "" -> {}
            "me" -> list = list.filter { it.obj("assignee")?.str("id") == me }
            "none" -> list = list.filter { it["assignee"].isNull() }
            else -> list = list.filter { it.obj("assignee")?.str("id") == a }
        }
        when (val qu = q["queue"]) {
            null, "" -> {}
            "mine" -> list = list.filter { it.obj("queue")?.str("id") in myQueues }
            "none" -> list = list.filter { it["queue"].isNull() }
            else -> list = list.filter { it.obj("queue")?.str("id") == qu }
        }
        when (q["due"]) {
            "overdue" -> list = list.filter { it["closed_at"].isNull() && it.str("overdue") == "true" }
            "today" -> list = list.filter { it["closed_at"].isNull() && it.str("due_date") == today }
            "week" -> list = list.filter { it["closed_at"].isNull() && it.str("due_date").let { d -> d.isNotEmpty() && d >= today &&
                d <= LocalDate.now().plusDays(7).toString() } }
        }
        val priority = mapOf("urgent" to 0, "high" to 1, "normal" to 2, "low" to 3)
        list = when (q["sort"] ?: "updated") {
            "created" -> list.sortedByDescending { it.str("created_at") }
            "number" -> list.sortedWith(compareByDescending<JsonObject> { it.str("number").substringBefore('-') }
                .thenByDescending { it.str("number").substringAfter('-').toIntOrNull() ?: 0 })
            "due" -> list.sortedWith(compareBy<JsonObject> { it.str("due_date").ifEmpty { "9999" } }.thenBy { it.str("due_time").ifEmpty { "99" } })
            "priority" -> list.sortedWith(compareBy<JsonObject> { priority[it.str("priority")] ?: 2 }.thenByDescending { it.str("updated_at") })
            else -> list.sortedByDescending { it.str("updated_at") }
        }
        // As the list shows them: counts instead of the whole notes and photos
        return encode(list.take((q["limit"]?.toIntOrNull() ?: 100)).map { t ->
            JsonObject(t + mapOf("notes" to JsonPrimitive(t["notes_list"]?.jsonArray?.size ?: 0),
                "media" to JsonPrimitive(t["media_list"]?.jsonArray?.size ?: 0)))
        })
    }

    private fun items(q: Map<String, String>): String? {
        var list = list("item", q["q"]) { listOf("name", "serial", "part_number", "model", "manufacturer", "notes",
            "install_location").joinToString(" ") { k -> it.str(k) } } ?: return null
        q["status"]?.takeIf { it.isNotBlank() }?.let { s -> val keys = s.split(','); list = list.filter { it.str("status") in keys } }
        q["category_id"]?.takeIf { it.isNotBlank() }?.let { s ->
            val keys = s.split(',')
            list = list.filter { i -> i.obj("category")?.str("id")?.let { it in keys } ?: ("none" in keys) }
        }
        q["stock_place_id"]?.let { id -> list = list.filter { it.obj("stock_place")?.str("id") == id } }
        q["site_id"]?.let { id -> list = list.filter { it.obj("site")?.str("id") == id } }
        q["tag"]?.let { tag -> list = list.filter { i -> i["tags"]?.jsonArray?.any { it.jsonPrimitive.content == tag } == true } }
        if (q["low"] == "true") list = list.filter { it.str("is_low") == "true" }
        list = when (q["sort"]) {
            "name" -> list.sortedBy { it.str("name").lowercase() }
            else -> list.sortedByDescending { it.str("updated_at") }
        }
        return encode(list)
    }

    private fun time(q: Map<String, String>): String {
        var list = rows("time")
        q["ticket_id"]?.let { id -> list = list.filter { it.str("ticket_id") == id } }
        q["user_id"]?.let { id -> list = list.filter { it.str("user_id") == id } }
        q["start"]?.let { d -> list = list.filter { it.str("started_at").take(10) >= d } }
        q["end"]?.let { d -> list = list.filter { it.str("started_at").take(10) <= d } }
        return encode(list.sortedByDescending { it.str("started_at") })
    }

    private fun JsonObject.str(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonElement?.isNull() = this == null || this is JsonNull
}
