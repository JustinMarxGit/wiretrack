package io.github.justinmarxgit.wiretrack.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A refusal from the server: [code] is stable for the app, [message] is written for people. */
class ApiException(val status: Int, val code: String, message: String) : Exception(message)

/** The server couldn't be reached at all. */
class OfflineException(cause: Throwable) : Exception("Can't reach the server. Check your connection.", cause)

class Api(private val session: Session, val offline: Offline? = null) {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** Who is signed in now, or null */
    val account: String? get() = session.account.takeIf { session.state.value.signedIn }
    private val jsonType = "application/json".toMediaType()
    private val refreshLock = Any()

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(::authorize)
        .build()

    // Adds the access token; on "expired" swaps the refresh token for new ones and tries once more
    private fun authorize(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.header("X-No-Auth") != null) {
            return chain.proceed(original.newBuilder().removeHeader("X-No-Auth").build())
        }
        val token = session.accessToken ?: return chain.proceed(original)
        val response = chain.proceed(original.withToken(token))
        if (response.code != 401) return response
        val error = errorCode(response.peekBody(4096).string())
        if (error.first != "token_expired") {
            if (error.first == "device_revoked") session.signOut(reasonFor(error.first), if (error.second) SignedOut.WIPED else SignedOut.ENDED)
            return response
        }
        val fresh = synchronized(refreshLock) {
            // Another request may have refreshed while this one waited
            session.accessToken.takeIf { it != token } ?: refreshTokens(chain)
        } ?: return response
        response.close()
        return chain.proceed(original.withToken(fresh))
    }

    private fun refreshTokens(chain: Interceptor.Chain): String? {
        val refresh = session.refreshToken ?: return null
        val body = buildJsonObject { put("refresh_token", refresh); put("keeps_unsent", true) }.toString().toRequestBody(jsonType)
        val request = Request.Builder().url(url("/api/auth/refresh")).post(body).build()
        chain.proceed(request).use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) {
                if (r.code == 401) {
                    val error = errorCode(text)
                    session.signOut(reasonFor(error.first), if (error.second) SignedOut.WIPED else SignedOut.ENDED)
                }
                return null
            }
            val result = json.decodeFromString<LoginResult>(text)
            session.tokensRefreshed(result.accessToken!!, result.refreshToken!!, result.restrictions)
            return result.accessToken
        }
    }

    private fun reasonFor(code: String?) = when (code) {
        "device_revoked" -> "This phone was signed out of WireTrack."
        "invalid_token" -> "Please sign in again."
        else -> null
    }

    private fun errorCode(body: String): Pair<String?, Boolean> = try {
        val o = json.parseToJsonElement(body).jsonObject
        o["error"]?.jsonPrimitive?.contentOrNull to (o["wipe"]?.jsonPrimitive?.booleanOrNull ?: false)
    } catch (e: Exception) {
        null to false
    }

    private fun Request.withToken(token: String) = newBuilder().header("Authorization", "Bearer $token").build()

    fun url(path: String, base: String? = null): String =
        (base ?: session.serverUrl ?: throw IllegalStateException("No server set")).trimEnd('/') + path

    suspend fun call(method: String, path: String, body: JsonElement? = null, base: String? = null,
                     auth: Boolean = true, save: Boolean = true): String = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url(path, base)).header("Accept", "application/json")
        if (!auth) builder.header("X-No-Auth", "1")
        val payload = body?.toString()?.toRequestBody(jsonType)
        builder.method(method, payload ?: if (method in setOf("POST", "PUT", "PATCH")) "{}".toRequestBody(jsonType) else null)
        // Answers are kept for offline use (not ones from a server that isn't set up yet)
        val keep = method == "GET" && auth && base == null && save
        try {
            client.newCall(builder.build()).execute().use { r ->
                val text = r.body.string()
                offline?.markOnline(true)
                if (!r.isSuccessful) {
                    val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    throw ApiException(
                        r.code,
                        o?.get("error")?.jsonPrimitive?.contentOrNull ?: "http_${r.code}",
                        o?.get("message")?.jsonPrimitive?.contentOrNull ?: "The server answered ${r.code}.",
                    )
                }
                if (keep) {
                    offline?.save(path, text)
                    offline?.answers?.keep(path, text)
                }
                text
            }
        } catch (e: IOException) {
            if (base == null) offline?.markOnline(false)
            // No signal: the synced copy on the phone answers what it can, the saved copy of this request the rest
            if (keep) offline?.answers?.answer(path)?.let { return@withContext it }
            if (keep) offline?.saved(path)?.let { return@withContext it }
            throw OfflineException(e)
        }
    }

    /** True when there's no signal: the change was put in the outbox instead. */
    private fun queue(method: String, path: String, body: JsonObject?, label: String, kind: String,
                      owner: String?, id: String = java.util.UUID.randomUUID().toString()): Boolean {
        val o = offline ?: return false
        o.enqueue(Offline.Pending(id, method, path, body, label, kind, owner))
        return true
    }

    /**
     * Sends a change, or puts it in the outbox when there's no signal. Also when earlier changes to the same ticket or
     * checklist still wait there: going first, this one would be undone by them. It carries on when the screen is
     * closed meanwhile, or a note would be gone because someone pressed back while it was looking for signal.
     */
    private suspend inline fun <reified T> sendOrQueue(method: String, path: String, body: JsonObject, label: String,
                                                      kind: String, owner: String?,
                                                      id: String = java.util.UUID.randomUUID().toString(),
                                                      noinline local: suspend () -> T): T = withContext(NonCancellable) {
        if (owner != null && offline?.pendingFor(owner)?.isNotEmpty() == true) {
            queue(method, path, body, label, kind, owner, id)
            offline.flush(this@Api)
            local()
        } else try {
            send<T>(method, path, body)
        } catch (e: OfflineException) {
            if (!queue(method, path, body, label, kind, owner, id)) throw e
            local()
        }
    }

    private fun nowIso(): String = java.time.OffsetDateTime.now().toString()

    suspend inline fun <reified T> get(path: String, base: String? = null, auth: Boolean = true): T =
        json.decodeFromString(call("GET", path, base = base, auth = auth))

    suspend inline fun <reified T> send(method: String, path: String, body: JsonObject = JsonObject(emptyMap()),
                                        auth: Boolean = true): T =
        json.decodeFromString(call(method, path, body, auth = auth))

    // Endpoints ----------------------------------------------------------------------------

    suspend fun status(base: String) = get<ServerStatus>("/api/status", base = base, auth = false)
    suspend fun options() = get<SignInOptions>("/api/auth/options", auth = false)

    suspend fun login(username: String, password: String, device: String) = send<LoginResult>(
        "POST", "/api/auth/login", buildJsonObject {
            put("username", username); put("password", password); put("device_name", device); put("platform", "android")
        }, auth = false)

    suspend fun loginMfa(challenge: String, code: String, recovery: Boolean) = send<LoginResult>(
        "POST", "/api/auth/login/mfa", buildJsonObject {
            put("challenge", challenge); put(if (recovery) "recovery_code" else "code", code)
        }, auth = false)

    suspend fun exchange(code: String, verifier: String) = send<LoginResult>(
        "POST", "/api/auth/oidc/exchange", buildJsonObject { put("code", code); put("code_verifier", verifier) },
        auth = false)

    suspend fun logout() = runCatching { call("POST", "/api/auth/logout") }

    suspend fun me() = get<Me>("/api/me").also { session.setAccount(it.id) }

    suspend fun changePassword(current: String, new: String) = send<Restrictions>(
        "POST", "/api/me/password", buildJsonObject { put("current", current); put("new", new) })

    suspend fun totpSetup() = send<TotpSetup>("POST", "/api/me/2fa/setup")
    suspend fun totpEnable(code: String) = send<RecoveryCodes>("POST", "/api/me/2fa/enable",
        buildJsonObject { put("code", code) })

    suspend fun devices() = get<List<DeviceInfo>>("/api/me/devices")
    suspend fun signOutDevice(id: String) = call("DELETE", "/api/me/devices/$id")

    suspend fun users() = get<List<UserInfo>>("/api/users")
    suspend fun roles() = get<List<RoleInfo>>("/api/roles")
    suspend fun createUser(username: String, displayName: String, email: String, roleId: String) = send<UserInfo>(
        "POST", "/api/users", buildJsonObject {
            put("username", username); put("display_name", displayName)
            if (email.isNotBlank()) put("email", email)
            put("role_id", roleId)
        })
    suspend fun updateUser(id: String, body: JsonObject) = send<UserInfo>("PATCH", "/api/users/$id", body)
    suspend fun resetPassword(id: String) = send<TempPassword>("POST", "/api/users/$id/reset-password")

    // Work --------------------------------------------------------------------------------

    suspend fun meta() = get<Meta>("/api/meta")
    suspend fun people() = get<List<Person>>("/api/people")

    suspend fun tickets(q: String = "", open: Boolean? = true, assignee: String = "", siteId: String? = null,
                        sort: String = "updated", due: String? = null, following: Boolean = false, tag: String? = null,
                        sentToMe: Boolean = false, queue: String? = null, status: String? = null,
                        priority: String? = null): List<Ticket> {
        val params = buildList {
            if (q.isNotBlank()) add("q=" + java.net.URLEncoder.encode(q.trim(), "UTF-8"))
            if (open != null) add("open=$open")
            if (assignee.isNotBlank()) add("assignee=$assignee")
            if (siteId != null) add("site_id=$siteId")
            if (sort != "updated") add("sort=$sort")
            if (due != null) add("due=$due")
            if (following) add("following=true")
            if (sentToMe) add("sent_to_me=true")
            if (!queue.isNullOrBlank()) add("queue=$queue")
            if (!status.isNullOrBlank()) add("status=$status")
            if (!priority.isNullOrBlank()) add("priority=$priority")
            if (!tag.isNullOrBlank()) add("tag=" + java.net.URLEncoder.encode(tag, "UTF-8"))
        }
        val list: List<Ticket> = try {
            get("/api/tickets" + if (params.isEmpty()) "" else "?" + params.joinToString("&"))
        } catch (e: OfflineException) {
            // No saved copy of this search: search the saved full list on the phone
            val all = runCatching { get<List<Ticket>>("/api/tickets") }.getOrNull()
                ?: runCatching { get<List<Ticket>>("/api/tickets?open=true") }.getOrNull() ?: throw e
            val words = q.trim().lowercase()
            all.filter { t ->
                (words.isEmpty() || listOf(t.number, t.title, t.site?.name ?: "").any { it.lowercase().contains(words) }) &&
                    (siteId == null || t.site?.id == siteId) && (assignee.isBlank() || t.assignee?.id == assignee)
            }
        }
        // Tickets made without signal show at the top until the server numbers them
        val waiting = if (open == false) emptyList() else pendingTickets()
            .filter { p -> list.none { it.id == p.id } && (siteId == null || p.site?.id == siteId) }
        // Changes still waiting (a new status) show in the list too
        val edits = offline?.outbox?.value.orEmpty().filter { it.kind == "ticket_edit" }
        return waiting + list.map { t ->
            edits.filter { it.owner == t.id }.fold(t) { acc, p ->
                acc.copy(status = p.body?.get("status")?.jsonPrimitive?.contentOrNull ?: acc.status,
                    priority = p.body?.get("priority")?.jsonPrimitive?.contentOrNull ?: acc.priority,
                    title = p.body?.get("title")?.jsonPrimitive?.contentOrNull ?: acc.title)
            }
        }
    }

    /** How many tickets are in each of the lists everyone has. */
    suspend fun ticketCounts() = get<TicketCounts>("/api/tickets/counts")

    private fun pendingTickets(): List<Ticket> = offline?.outbox?.value.orEmpty().filter { it.kind == "ticket" }.mapNotNull { p ->
        val b = p.body ?: return@mapNotNull null
        Ticket(id = p.owner ?: return@mapNotNull null, number = "PENDING",
            title = b["title"]?.jsonPrimitive?.contentOrNull ?: "", description = b["description"]?.jsonPrimitive?.contentOrNull ?: "",
            status = b["status"]?.jsonPrimitive?.contentOrNull ?: "open", priority = b["priority"]?.jsonPrimitive?.contentOrNull ?: "normal",
            site = b["site_id"]?.jsonPrimitive?.contentOrNull?.let { Ref(it, "") }, createdBy = "you (waiting to send)",
            createdAt = nowIso())
    }

    suspend fun ticket(id: String): Ticket {
        val t = try {
            get<Ticket>("/api/tickets/$id")
        } catch (e: OfflineException) {
            pendingTickets().firstOrNull { it.id == id } ?: throw e
        }
        // Notes and changes still waiting to be sent show straight away
        var out = t
        offline?.pendingFor(id)?.forEach { p ->
            val b = p.body ?: return@forEach
            when (p.kind) {
                "note" -> out = out.copy(notesList = out.notesList + Note(
                    id = b["id"]?.jsonPrimitive?.contentOrNull ?: p.id, author = "You (waiting to send)",
                    body = b["body"]?.jsonPrimitive?.contentOrNull ?: "", createdAt = nowIso()))
                "ticket_edit" -> out = out.copy(
                    status = b["status"]?.jsonPrimitive?.contentOrNull ?: out.status,
                    priority = b["priority"]?.jsonPrimitive?.contentOrNull ?: out.priority,
                    title = b["title"]?.jsonPrimitive?.contentOrNull ?: out.title)
            }
        }
        return out
    }

    suspend fun createTicket(body: JsonObject): Ticket {
        // An id and the day it was made, so a ticket made offline gets that day's number and is never made twice
        val id = body["id"]?.jsonPrimitive?.contentOrNull ?: java.util.UUID.randomUUID().toString()
        val full = JsonObject(body + mapOf("id" to kotlinx.serialization.json.JsonPrimitive(id),
            "created_on" to kotlinx.serialization.json.JsonPrimitive(java.time.LocalDate.now().toString())))
        return sendOrQueue("POST", "/api/tickets", full, "New ticket \"${body["title"]?.jsonPrimitive?.contentOrNull}\"",
            "ticket", id) { pendingTickets().firstOrNull { it.id == id } ?: ticket(id) }
    }

    suspend fun updateTicket(id: String, body: JsonObject): Ticket {
        // A note written with the change gets its own id, so sending it again doesn't add it twice
        val full = if ("note" in body) JsonObject(body + ("note_id" to kotlinx.serialization.json.JsonPrimitive(
            java.util.UUID.randomUUID().toString()))) else body
        return sendOrQueue("PATCH", "/api/tickets/$id", full, "Change to a ticket", "ticket_edit", id) { ticket(id) }
    }
    suspend fun deleteTicket(id: String, number: String) =
        call("DELETE", "/api/tickets/$id?confirm=" + java.net.URLEncoder.encode(number, "UTF-8"))
    suspend fun addNote(ticketId: String, body: String): Note {
        val id = java.util.UUID.randomUUID().toString()
        val payload = buildJsonObject { put("id", id); put("body", body) }
        return sendOrQueue("POST", "/api/tickets/$ticketId/notes", payload, "Note: ${body.take(40)}", "note", ticketId, id) {
            Note(id = id, author = "You (waiting to send)", body = body, createdAt = nowIso())
        }
    }
    suspend fun deleteMedia(id: String) = call("DELETE", "/api/media/$id")
    suspend fun editNote(id: String, body: String) = send<Note>("PATCH", "/api/notes/$id", buildJsonObject { put("body", body) })
    suspend fun deleteNote(id: String) = call("DELETE", "/api/notes/$id")

    // Working together -------------------------------------------------------------------------

    suspend fun sendTicket(id: String, userId: String, message: String) = send<Ticket>("POST", "/api/tickets/$id/send",
        buildJsonObject { put("user_id", userId); put("message", message) })
    suspend fun absorb(id: String, ids: List<String>) = send<Ticket>("POST", "/api/tickets/$id/absorb",
        buildJsonObject { put("ticket_ids", kotlinx.serialization.json.JsonArray(ids.map { kotlinx.serialization.json.JsonPrimitive(it) })) })
    suspend fun merge(ids: List<String>, title: String) = send<Ticket>("POST", "/api/tickets/merge", buildJsonObject {
        put("ticket_ids", kotlinx.serialization.json.JsonArray(ids.map { kotlinx.serialization.json.JsonPrimitive(it) })); put("title", title) })
    suspend fun separate(id: String) = send<Ticket>("POST", "/api/tickets/$id/separate")
    suspend fun linkTicket(id: String, toId: String, kind: String) = send<JsonObject>("POST", "/api/tickets/$id/links",
        buildJsonObject { put("to_id", toId); put("kind", kind) })
    suspend fun unlink(linkId: String) = call("DELETE", "/api/ticket-links/$linkId")
    suspend fun follow(id: String, on: Boolean) = call(if (on) "POST" else "DELETE", "/api/tickets/$id/follow")
    suspend fun bulk(body: JsonObject) = send<BulkResult>("POST", "/api/tickets/bulk", body)
    suspend fun ticketTags() = get<List<String>>("/api/tickets/tags")
    suspend fun ticketStatuses() = get<Meta>("/api/settings/tickets")
    suspend fun saveStatuses(body: JsonObject) = send<Meta>("PUT", "/api/settings/tickets", body)
    fun reportUrl(id: String, photos: Boolean, notes: Boolean) = url("/api/tickets/$id/report.pdf?photos=$photos&notes=$notes")
    suspend fun jobCard(id: String) = get<JobCardData>("/api/tickets/$id/jobcard")
    suspend fun saveJobCard(id: String, card: JobCard) = send<JobCardData>("PUT", "/api/tickets/$id/jobcard",
        json.encodeToJsonElement(JobCard.serializer(), card) as JsonObject)
    suspend fun resetJobCard(id: String) = send<JobCardData>("DELETE", "/api/tickets/$id/jobcard")
    suspend fun reportSettings() = get<ReportSettings>("/api/settings/report")
    suspend fun saveReportSettings(body: JsonObject) = send<ReportSettings>("PUT", "/api/settings/report", body)

    suspend fun inbox(unread: Boolean = false, afterRev: Long = 0) =
        get<List<InboxItem>>("/api/inbox?limit=200" + (if (unread) "&unread=true" else "") + (if (afterRev > 0) "&after_rev=$afterRev" else ""))
    suspend fun inboxCount() = get<InboxCount>("/api/inbox/count")
    suspend fun queues() = get<List<QueueInfo>>("/api/queues")
    suspend fun saveQueue(id: String?, name: String, description: String, color: String, members: List<String>) =
        send<QueueInfo>(if (id == null) "POST" else "PUT", "/api/queues" + (id?.let { "/$it" } ?: ""), buildJsonObject {
            put("name", name); put("description", description); put("color", color)
            put("members", kotlinx.serialization.json.JsonArray(members.map { kotlinx.serialization.json.JsonPrimitive(it) }))
        })
    suspend fun deleteQueue(id: String) = call("DELETE", "/api/queues/$id")
    suspend fun workflow() = get<WorkflowResponse>("/api/settings/workflow")
    suspend fun saveWorkflow(w: WorkflowSettings) = send<WorkflowResponse>("PUT", "/api/settings/workflow",
        json.encodeToJsonElement(WorkflowSettings.serializer(), w) as JsonObject)
    suspend fun notifySettings() = get<NotifySettingsResponse>("/api/inbox/settings")
    suspend fun saveNotifySettings(settings: NotifySettings) = send<NotifySettingsResponse>("PUT", "/api/inbox/settings",
        json.encodeToJsonElement(NotifySettings.serializer(), settings) as JsonObject)
    suspend fun markRead(all: Boolean = false, ticketId: String? = null, ids: List<String> = emptyList()) =
        call("POST", "/api/inbox/read", buildJsonObject {
            if (all) put("all", true)
            ticketId?.let { put("ticket_id", it) }
            if (ids.isNotEmpty()) put("ids", kotlinx.serialization.json.JsonArray(ids.map { kotlinx.serialization.json.JsonPrimitive(it) }))
        })

    suspend fun ticketTemplates() = get<List<TicketTemplate>>("/api/ticket-templates")
    suspend fun saveTicketTemplate(id: String?, body: JsonObject) =
        if (id == null) send<TicketTemplate>("POST", "/api/ticket-templates", body) else send<TicketTemplate>("PUT", "/api/ticket-templates/$id", body)
    suspend fun deleteTicketTemplate(id: String) = call("DELETE", "/api/ticket-templates/$id")
    suspend fun recurring() = get<List<RecurringRule>>("/api/recurring")
    suspend fun saveRecurring(id: String?, body: JsonObject) =
        if (id == null) send<RecurringRule>("POST", "/api/recurring", body) else send<RecurringRule>("PUT", "/api/recurring/$id", body)
    suspend fun deleteRecurring(id: String) = call("DELETE", "/api/recurring/$id")
    suspend fun runRecurringNow(id: String) = send<Ticket>("POST", "/api/recurring/$id/run-now")

    suspend fun sites(q: String = "") = get<List<Site>>("/api/sites" +
        if (q.isBlank()) "" else "?q=" + java.net.URLEncoder.encode(q.trim(), "UTF-8"))
    suspend fun createSite(body: JsonObject) = send<Site>("POST", "/api/sites", body)
    suspend fun updateSite(id: String, body: JsonObject) = send<Site>("PUT", "/api/sites/$id", body)
    suspend fun siteUsage(id: String) = get<SiteUsage>("/api/sites/$id/usage")
    suspend fun deleteSite(id: String, name: String) =
        call("DELETE", "/api/sites/$id?confirm=" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20"))

    suspend fun serverUpdate(refresh: Boolean = false) = get<ServerUpdate>("/api/system/update" + if (refresh) "?refresh=true" else "")
    suspend fun startServerUpdate() = call("POST", "/api/system/update")
    suspend fun storage() = get<StorageStatus>("/api/system/storage")

    // Inventory -----------------------------------------------------------------------------

    suspend fun inventoryMeta() = get<InvMeta>("/api/inventory/meta")

    suspend fun items(filters: Map<String, String?>): List<Item> {
        val active = filters.filterValues { !it.isNullOrBlank() }
        val q = active.map { (k, v) -> k + "=" + java.net.URLEncoder.encode(v, "UTF-8") }.joinToString("&")
        return try {
            get("/api/items" + if (q.isEmpty()) "" else "?$q")
        } catch (e: OfflineException) {
            // No saved copy of this filter: filter the saved full list on the phone (name and status only)
            val all = runCatching { get<List<Item>>("/api/items") }.getOrNull() ?: throw e
            val words = active["q"]?.trim()?.lowercase().orEmpty()
            all.filter { i ->
                (words.isEmpty() || listOfNotNull(i.name, i.serial, i.manufacturer, i.model).any { it.lowercase().contains(words) }) &&
                    (active["status"] == null || i.status == active["status"])
            }
        }
    }
    suspend fun item(id: String) = get<Item>("/api/items/$id")
    suspend fun createItem(body: JsonObject) = send<Item>("POST", "/api/items", body)
    suspend fun updateItem(id: String, body: JsonObject) = send<Item>("PUT", "/api/items/$id", body)
    suspend fun deleteItem(id: String) = call("DELETE", "/api/items/$id")
    suspend fun itemAction(id: String, body: JsonObject) = send<ActionResult>("POST", "/api/items/$id/action", body)
    suspend fun createCategory(body: JsonObject) = send<InvCategory>("POST", "/api/categories", body)
    suspend fun updateCategory(id: String, body: JsonObject) = send<InvCategory>("PUT", "/api/categories/$id", body)
    suspend fun createStockPlace(name: String, kind: String) = send<StockPlace>("POST", "/api/stock-places",
        buildJsonObject { put("id", java.util.UUID.randomUUID().toString()); put("name", name); put("kind", kind) })
    suspend fun saveTextConfig(itemId: String, name: String, body: String, note: String) = send<ItemConfig>(
        "POST", "/api/items/$itemId/configs", buildJsonObject { put("name", name); put("body", body); put("note", note) })
    suspend fun configVersions(itemId: String, name: String) =
        get<List<ItemConfig>>("/api/items/$itemId/configs/" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
    fun configDownloadUrl(configId: String) = url("/api/configs/$configId/download")
    suspend fun ticketParts(ticketId: String) = get<List<Item>>("/api/tickets/$ticketId/parts")

    /** A configuration file picked on the phone. */
    suspend fun saveFileConfig(itemId: String, name: String, note: String, filename: String,
                               bytes: ByteArray): ItemConfig = withContext(Dispatchers.IO) {
        val form = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("name", name).addFormDataPart("note", note)
            .addFormDataPart("file", filename, bytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        val request = Request.Builder().url(url("/api/items/$itemId/configs/file")).post(form).build()
        try {
            client.newCall(request).execute().use { r ->
                val text = r.body.string()
                if (!r.isSuccessful) {
                    val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    throw ApiException(r.code, o?.get("error")?.jsonPrimitive?.contentOrNull ?: "http_${r.code}",
                        o?.get("message")?.jsonPrimitive?.contentOrNull ?: "The upload failed (${r.code}).")
                }
                json.decodeFromString<ItemConfig>(text)
            }
        } catch (e: IOException) {
            throw OfflineException(e)
        }
    }

    // Checklists, logins, documents -------------------------------------------------------

    suspend fun templates() = get<List<ChecklistTemplate>>("/api/checklist-templates")
    suspend fun template(id: String) = get<ChecklistTemplate>("/api/checklist-templates/$id")
    suspend fun saveTemplate(id: String?, body: JsonObject) =
        if (id == null) send<ChecklistTemplate>("POST", "/api/checklist-templates", body)
        else send<ChecklistTemplate>("PUT", "/api/checklist-templates/$id", body)
    suspend fun deleteTemplate(id: String) = call("DELETE", "/api/checklist-templates/$id")
    suspend fun startChecklist(itemId: String, templateId: String) = send<ChecklistRun>(
        "POST", "/api/items/$itemId/checklists", buildJsonObject { put("template_id", templateId) })
    suspend fun checklist(id: String): ChecklistRun {
        var run = get<ChecklistRun>("/api/checklists/$id")
        offline?.pendingFor(id, "answer")?.forEach { p -> run = withAnswer(run, p.body ?: return@forEach) }
        return run
    }

    private fun withAnswer(run: ChecklistRun, b: JsonObject): ChecklistRun {
        val key = b["key"]?.jsonPrimitive?.contentOrNull ?: return run
        val value = b["value"] ?: kotlinx.serialization.json.JsonNull
        val answers = run.answers.toMutableMap()
        if (value is kotlinx.serialization.json.JsonNull) answers.remove(key)
        else answers[key] = Answer(value, "You (waiting to send)", nowIso())
        return run.copy(answers = answers)
    }

    suspend fun answer(id: String, key: String, value: kotlinx.serialization.json.JsonElement): ChecklistRun {
        val payload = buildJsonObject { put("key", key); put("value", value) }
        return sendOrQueue("POST", "/api/checklists/$id/answer", payload, "Checklist answer", "answer", id) { checklist(id) }
    }
    suspend fun deleteChecklist(id: String) = call("DELETE", "/api/checklists/$id")

    suspend fun saveLogin(itemId: String, loginId: String?, body: JsonObject) =
        if (loginId == null) send<DeviceLogin>("POST", "/api/items/$itemId/logins", body)
        else send<DeviceLogin>("PUT", "/api/logins/$loginId", body)
    suspend fun revealLogin(id: String) = send<DeviceLogin>("POST", "/api/logins/$id/reveal")
    suspend fun deleteLogin(id: String) = call("DELETE", "/api/logins/$id")

    fun documentUrl(id: String) = url("/api/documents/$id/file")
    suspend fun deleteDocument(id: String) = call("DELETE", "/api/documents/$id")
    suspend fun uploadDocument(itemId: String, title: String, shareWithModel: Boolean, filename: String,
                               file: java.io.File, progress: (Float) -> Unit): ItemDocument = withContext(Dispatchers.IO) {
        val form = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("title", title).addFormDataPart("share_with_model", shareWithModel.toString())
            .addFormDataPart("file", filename, ProgressBody(file, "application/octet-stream".toMediaType(), progress))
            .build()
        val request = Request.Builder().url(url("/api/items/$itemId/documents")).post(form).build()
        try {
            client.newCall(request).execute().use { r ->
                val text = r.body.string()
                if (!r.isSuccessful) {
                    val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    throw ApiException(r.code, o?.get("error")?.jsonPrimitive?.contentOrNull ?: "http_${r.code}",
                        o?.get("message")?.jsonPrimitive?.contentOrNull ?: "The upload failed (${r.code}).")
                }
                json.decodeFromString<ItemDocument>(text)
            }
        } catch (e: IOException) {
            throw OfflineException(e)
        }
    }

    // Time ---------------------------------------------------------------------------------

    suspend fun timeEntries(userId: String? = null, ticketId: String? = null, start: String? = null,
                            end: String? = null): List<TimeEntry> {
        val params = listOfNotNull(userId?.let { "user_id=$it" }, ticketId?.let { "ticket_id=$it" },
            start?.let { "start=$it" }, end?.let { "end=$it" })
        val list = get<List<TimeEntry>>("/api/time" + if (params.isEmpty()) "" else "?" + params.joinToString("&"))
        val waiting = offline?.outbox?.value.orEmpty().filter { it.kind == "time" && (ticketId == null || it.owner == ticketId) }
            .mapNotNull { p -> p.body?.let { runCatching { json.decodeFromJsonElement<TimeEntry>(it) }.getOrNull() } }
            .map { it.copy(user = "You (waiting to send)") }.filter { w -> list.none { it.id == w.id } }
        return waiting + list
    }

    /** Whose initials are on the account button */
    val myName = kotlinx.coroutines.flow.MutableStateFlow("")

    /** The timer that's running, as last heard: every screen shows it, whichever one started or stopped it. */
    val running = kotlinx.coroutines.flow.MutableStateFlow<TimeEntry?>(null)
    suspend fun timer() = get<TimerState>("/api/time/timer").also { running.value = it.running }
    suspend fun startTimer(ticketId: String?, siteId: String?) = send<TimeEntry>("POST", "/api/time/timer/start",
        buildJsonObject { ticketId?.let { put("ticket_id", it) }; siteId?.let { put("site_id", it) } }).also { running.value = it }
    suspend fun stopTimer() = send<JsonObject>("POST", "/api/time/timer/stop").also { running.value = null }

    /** New entries can be logged offline (they carry their own id); edits need the server. */
    suspend fun saveTimeEntry(id: String?, body: JsonObject, label: String = "Time entry"): TimeEntry {
        if (id != null) return send("PUT", "/api/time/$id", body)
        val newId = java.util.UUID.randomUUID().toString()
        val full = JsonObject(body + ("id" to kotlinx.serialization.json.JsonPrimitive(newId)))
        return sendOrQueue("POST", "/api/time", full, label, "time", body["ticket_id"]?.jsonPrimitive?.contentOrNull, newId) {
            json.decodeFromJsonElement<TimeEntry>(JsonObject(full + mapOf(
                "user_id" to kotlinx.serialization.json.JsonPrimitive(""),
                "minutes" to kotlinx.serialization.json.JsonPrimitive(0))))
        }
    }

    suspend fun deleteTimeEntry(id: String) = call("DELETE", "/api/time/$id")
    suspend fun suggestions(ticketId: String? = null, day: String? = null) = get<List<TimeSuggestion>>(
        "/api/time/suggestions" + listOfNotNull(ticketId?.let { "ticket_id=$it" }, day?.let { "day=$it" })
            .let { if (it.isEmpty()) "" else "?" + it.joinToString("&") })
    suspend fun timeReport(start: String, end: String, group: String, userId: String? = null) = get<TimeReport>(
        "/api/time/report?start=$start&end=$end&group=$group" + (userId?.let { "&user_id=$it" } ?: ""))
    suspend fun saveVisits(visits: List<JsonObject>) = send<JsonObject>("POST", "/api/visits",
        buildJsonObject { put("visits", kotlinx.serialization.json.JsonArray(visits)) })
    suspend fun visits(start: String? = null, end: String? = null) = get<List<Visit>>("/api/visits" +
        listOfNotNull(start?.let { "start=$it" }, end?.let { "end=$it" }).let { if (it.isEmpty()) "" else "?" + it.joinToString("&") })

    // Plan -----------------------------------------------------------------------------------

    suspend fun todos(start: String? = null, end: String? = null, done: Boolean? = null): List<Todo> {
        val params = listOfNotNull(start?.let { "start=$it" }, end?.let { "end=$it" }, done?.let { "done=$it" })
        val list = get<List<Todo>>("/api/todos" + if (params.isEmpty()) "" else "?" + params.joinToString("&"))
        return withPendingTodos(list)
    }

    /** To-dos made or ticked without signal show straight away. */
    private fun withPendingTodos(list: List<Todo>): List<Todo> {
        var out = list
        offline?.outbox?.value.orEmpty().forEach { p ->
            val b = p.body ?: return@forEach
            when (p.kind) {
                "todo" -> runCatching { json.decodeFromJsonElement<Todo>(JsonObject(b + mapOf(
                    "done" to kotlinx.serialization.json.JsonPrimitive(b["done"]?.jsonPrimitive?.booleanOrNull ?: false)))) }
                    .getOrNull()?.let { t -> if (out.none { it.id == t.id }) out = out + t }
                "todo_done" -> out = out.map { if (it.id == p.owner) it.copy(done = b["done"]?.jsonPrimitive?.booleanOrNull ?: true) else it }
            }
        }
        return out
    }

    suspend fun saveTodo(id: String?, body: JsonObject): Todo {
        if (id != null) return send("PUT", "/api/todos/$id", body)
        val newId = java.util.UUID.randomUUID().toString()
        val full = JsonObject(body + ("id" to kotlinx.serialization.json.JsonPrimitive(newId)))
        return sendOrQueue("POST", "/api/todos", full, "To-do: ${body["title"]?.jsonPrimitive?.contentOrNull}", "todo", newId, newId) {
            json.decodeFromJsonElement<Todo>(full)
        }
    }

    suspend fun tickTodo(id: String, done: Boolean): Todo? {
        val body = buildJsonObject { put("done", done) }
        return sendOrQueue<Todo?>("POST", "/api/todos/$id/done", body, if (done) "Ticked off a to-do" else "Unticked a to-do",
            "todo_done", id) { null }
    }

    suspend fun deleteTodo(id: String) = call("DELETE", "/api/todos/$id")
    suspend fun reorderTodos(ids: List<String>) = call("POST", "/api/todos/reorder",
        buildJsonObject { put("ids", kotlinx.serialization.json.JsonArray(ids.map { kotlinx.serialization.json.JsonPrimitive(it) })) })
    suspend fun calendar(start: String, end: String) = get<CalendarData>("/api/calendar?start=$start&end=$end")
    suspend fun ticketSummary(id: String) = get<TicketSummary>("/api/tickets/$id/summary")

    // Preferences ----------------------------------------------------------------------------

    suspend fun prefs() = get<PrefsResponse>("/api/me/prefs")
    suspend fun savePrefs(prefs: JsonObject) = send<JsonObject>("PUT", "/api/me/prefs", buildJsonObject { put("prefs", prefs) })
    suspend fun saveDefaultLook(look: JsonObject) = send<JsonObject>("PUT", "/api/settings/look", look)

    // The version in the address makes a turned (rotated) photo load fresh instead of from the phone's cache
    fun thumbUrl(mediaId: String, rev: Long? = null) = url("/api/media/$mediaId/thumb" + (rev?.takeIf { it > 0 }?.let { "?v=$it" } ?: ""))
    fun fileUrl(mediaId: String, rev: Long? = null) = url("/api/media/$mediaId/file" + (rev?.takeIf { it > 0 }?.let { "?v=$it" } ?: ""))
    suspend fun rotateMedia(id: String, degrees: Int) = send<MediaItem>("POST", "/api/media/$id/rotate",
        buildJsonObject { put("degrees", degrees) })

    /** Multipart upload; the id makes a retry harmless (the server returns what already arrived). */
    suspend fun uploadMedia(target: String, id: String, file: java.io.File, contentType: String,
                            thumb: java.io.File?, fields: Map<String, String>,
                            progress: (Float) -> Unit): MediaItem = withContext(Dispatchers.IO) {
        val form = okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
            .addFormDataPart("id", id)
        fields.forEach { (k, v) -> form.addFormDataPart(k, v) }
        form.addFormDataPart("file", file.name, ProgressBody(file, contentType.toMediaType(), progress))
        if (thumb != null) form.addFormDataPart("thumb", thumb.name, thumb.asRequestBody("image/jpeg".toMediaType()))
        val request = Request.Builder().url(url(target)).post(form.build()).build()
        try {
            client.newCall(request).execute().use { r ->
                val text = r.body.string()
                if (!r.isSuccessful) {
                    val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    throw ApiException(r.code, o?.get("error")?.jsonPrimitive?.contentOrNull ?: "http_${r.code}",
                        o?.get("message")?.jsonPrimitive?.contentOrNull ?: "The upload failed (${r.code}).")
                }
                json.decodeFromString<MediaItem>(text)
            }
        } catch (e: IOException) {
            throw OfflineException(e)
        }
    }
}

/** Streams a file and reports how much has gone. */
private class ProgressBody(private val file: java.io.File, private val type: okhttp3.MediaType,
                           private val progress: (Float) -> Unit) : okhttp3.RequestBody() {
    override fun contentType() = type
    override fun contentLength() = file.length()
    override fun writeTo(sink: okio.BufferedSink) {
        val total = file.length().coerceAtLeast(1)
        var sent = 0L
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                sink.write(buf, 0, n)
                sent += n
                progress(sent.toFloat() / total)
            }
        }
    }
}

/**
 * A plain-language line for any error. A coroutine that was stopped (the screen closed, a newer search started) isn't
 * one: that goes on up, as coroutines expect, instead of showing "The coroutine was canceled…" on the next screen.
 */
fun Throwable.friendly(): String {
    if (this is kotlin.coroutines.cancellation.CancellationException) throw this
    return message ?: "Something went wrong."
}

