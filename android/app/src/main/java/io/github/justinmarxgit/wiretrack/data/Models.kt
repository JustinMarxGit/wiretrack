package io.github.justinmarxgit.wiretrack.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ServerStatus(
    val app: String = "",
    val version: String = "",
    @SerialName("api_version") val apiVersion: Int = 0,
    @SerialName("setup_complete") val setupComplete: Boolean = false,
)

@Serializable
data class Provider(val id: String, val name: String, val preset: String = "generic")

@Serializable
data class SignInOptions(
    val password: Boolean = true,
    @SerialName("password_admin_only") val passwordAdminOnly: Boolean = false,
    val providers: List<Provider> = emptyList(),
)

/** Either tokens, or a request for the two-step code. */
@Serializable
data class LoginResult(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("user_id") val userId: String? = null,
    val restrictions: List<String> = emptyList(),
    @SerialName("mfa_required") val mfaRequired: Boolean = false,
    val challenge: String? = null,
)

@Serializable
data class NamedRef(val id: String, val name: String)

@Serializable
data class SsoLink(val provider: String, val email: String = "")

@Serializable
data class Me(
    val id: String,
    val username: String,
    @SerialName("display_name") val displayName: String = "",
    val email: String? = null,
    val role: NamedRef,
    @SerialName("is_global_admin") val isGlobalAdmin: Boolean = false,
    val permissions: List<String> = emptyList(),
    val restrictions: List<String> = emptyList(),
    @SerialName("has_password") val hasPassword: Boolean = true,
    @SerialName("totp_enabled") val totpEnabled: Boolean = false,
    @SerialName("recovery_codes_left") val recoveryCodesLeft: Int = 0,
    val sso: List<SsoLink> = emptyList(),
    @SerialName("device_id") val deviceId: String = "",
) {
    fun can(permission: String) = permission in permissions
    val name get() = displayName.ifBlank { username }
}

@Serializable
data class TotpSetup(val secret: String, val uri: String)

@Serializable
data class RecoveryCodes(
    @SerialName("recovery_codes") val codes: List<String>,
    val restrictions: List<String> = emptyList(),
)

@Serializable
data class Restrictions(val restrictions: List<String> = emptyList())

@Serializable
data class DeviceInfo(
    val id: String,
    val name: String,
    val platform: String = "",
    val method: String = "",
    @SerialName("last_seen_at") val lastSeenAt: String? = null,
    @SerialName("last_ip") val lastIp: String = "",
    val current: Boolean = false,
)

@Serializable
data class UserInfo(
    val id: String,
    val username: String,
    @SerialName("display_name") val displayName: String = "",
    val email: String? = null,
    val role: NamedRef,
    @SerialName("is_global_admin") val isGlobalAdmin: Boolean = false,
    val disabled: Boolean = false,
    @SerialName("totp_enabled") val totpEnabled: Boolean = false,
    @SerialName("has_password") val hasPassword: Boolean = true,
    val locked: Boolean = false,
    @SerialName("last_login_at") val lastLoginAt: String? = null,
    @SerialName("temporary_password") val temporaryPassword: String? = null,
) {
    val name get() = displayName.ifBlank { username }
}

@Serializable
data class RoleInfo(
    val id: String,
    val name: String,
    val description: String = "",
    val permissions: List<String> = emptyList(),
    @SerialName("require_2fa") val require2fa: Boolean = false,
    val builtin: Boolean = false,
    val users: Int = 0,
)

@Serializable
data class TempPassword(@SerialName("temporary_password") val temporaryPassword: String)

// Work ------------------------------------------------------------------------------------------

@Serializable
data class Ref(val id: String, val name: String)

@Serializable
data class StatusDef(val key: String = "", val label: String, val closed: Boolean = false, val color: String = "#6B6A64")

@Serializable
data class Meta(val statuses: List<StatusDef> = emptyList(), val priorities: List<String> = emptyList(),
                val queues: List<QueueRef> = emptyList(), val workflow: MetaWorkflow = MetaWorkflow())

/** A team queue; mine: I'm in it */
@Serializable
data class QueueRef(val id: String, val name: String, val color: String = "#1565C0", val mine: Boolean = false)

/** What the workflow allows, so the app can say so before trying; bypass: I'm an admin who isn't held to it */
@Serializable
data class MetaWorkflow(val statuses: Map<String, StatusLimits> = emptyMap(), val bypass: Boolean = false)

/** Per status: who can set it (roles or queues), what can come next, and what's needed first */
@Serializable
data class StatusLimits(val roles: List<String> = emptyList(), val queues: List<String> = emptyList(),
                        val next: List<String> = emptyList(), val requires: List<String> = emptyList())

/**
 * What happens by itself: when a ticket is set to a status (from any or some), when a new ticket is made, or when a
 * ticket has waited in a status for some hours; only for tickets that fit the conditions.
 */
@Serializable
data class WorkflowRule(val id: String? = null, val name: String = "", val on: Boolean = true,
                        val `when`: String = "status", val hours: Double? = null,
                        @SerialName("title_words") val titleWords: List<String> = emptyList(),
                        val tags: List<String> = emptyList(), val priorities: List<String> = emptyList(),
                        @SerialName("site_id") val siteId: String? = null, val status: String? = null,
                        @SerialName("notify_assignee") val notifyAssignee: Boolean = false, val message: String = "",
                        val from: List<String> = emptyList(), val to: String? = null, val queue: String? = null,
                        val assign: String = "keep", val priority: String? = null,
                        @SerialName("add_tags") val addTags: List<String> = emptyList(),
                        @SerialName("remove_tags") val removeTags: List<String> = emptyList(), val notify: Boolean = true)

@Serializable
data class WorkflowSettings(val statuses: Map<String, StatusLimits> = emptyMap(), val rules: List<WorkflowRule> = emptyList(),
                            @SerialName("admins_bypass") val adminsBypass: Boolean = true)

@Serializable
data class WorkflowResponse(val workflow: WorkflowSettings = WorkflowSettings(), val roles: List<NamedRef> = emptyList(),
                            val requirements: Map<String, String> = emptyMap())

@Serializable
data class QueueInfo(val id: String, val name: String, val description: String = "", val color: String = "#1565C0",
                     val waiting: Int = 0, val members: List<NamedRef> = emptyList())

@Serializable
data class Person(val id: String, val name: String, val username: String = "")

@Serializable
data class Site(
    val id: String,
    val name: String,
    val address: String = "",
    @SerialName("customer_name") val customerName: String = "",
    @SerialName("customer_phone") val customerPhone: String = "",
    val notes: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    @SerialName("radius_m") val radiusM: Int = 100,
    val archived: Boolean = false,
    @SerialName("tickets_open") val ticketsOpen: Int = 0,
)

@Serializable
data class Note(
    val id: String,
    val author: String = "",
    @SerialName("author_id") val authorId: String? = null,
    val body: String,
    val visibility: String = "internal",
    /** The part this note was written with (added to or installed on the ticket) */
    val part: NotePart? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("edited_at") val editedAt: String? = null,
)

@Serializable
data class NotePart(val id: String, val name: String, val amount: String = "", val installed: Boolean = false,
                    val spot: String? = null, val serial: String? = null)

@Serializable
data class MediaItem(
    val id: String,
    val kind: String,
    @SerialName("content_type") val contentType: String = "",
    val size: Long = 0,
    val width: Int? = null,
    val height: Int? = null,
    @SerialName("duration_ms") val durationMs: Int? = null,
    val caption: String = "",
    @SerialName("has_thumb") val hasThumb: Boolean = false,
    @SerialName("created_at") val createdAt: String = "",
    val rev: Long = 0,
)

@Serializable
data class Ticket(
    val id: String,
    val number: String,
    val title: String,
    val description: String = "",
    val status: String = "open",
    val priority: String = "normal",
    val site: Ref? = null,
    val assignee: Ref? = null,
    @SerialName("created_by") val createdBy: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("closed_at") val closedAt: String? = null,
    val notes: Int = 0,
    val media: Int = 0,
    @SerialName("due_date") val dueDate: String? = null,
    @SerialName("due_time") val dueTime: String? = null,
    val overdue: Boolean = false,
    val tags: List<String> = emptyList(),
    @SerialName("absorbed_into") val absorbedInto: TicketBrief? = null,
    /** The team queue it's waiting in */
    val queue: QueueRef? = null,
    val absorbed: List<TicketBrief> = emptyList(),
    val links: List<TicketLinkInfo> = emptyList(),
    val history: List<TicketEvent> = emptyList(),
    val following: Boolean = false,
    val followers: List<String> = emptyList(),
    @SerialName("notes_list") val notesList: List<Note> = emptyList(),
    @SerialName("media_list") val mediaList: List<MediaItem> = emptyList(),
)

@Serializable
data class TicketCounts(val open: Int = 0, val mine: Int = 0, val unassigned: Int = 0, val overdue: Int = 0, val today: Int = 0,
                        val queues: Map<String, Int> = emptyMap())

@Serializable
data class TicketBrief(val id: String, val number: String, val title: String = "", val status: String = "")

@Serializable
data class TicketLinkInfo(val id: String, val kind: String, val ticket: TicketBrief)

@Serializable
data class TicketEvent(val id: String, val action: String, val actor: String = "",
                       val details: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
                       @SerialName("created_at") val createdAt: String = "")

@Serializable
data class InboxItem(val id: String, val kind: String, val title: String, val body: String = "", val actor: String = "",
                     @SerialName("ticket_id") val ticketId: String? = null,
                     @SerialName("ticket_number") val ticketNumber: String? = null,
                     @SerialName("created_at") val createdAt: String = "", val read: Boolean = false,
                     /** False: the person wants this kind in the inbox only, not on the phone */
                     val push: Boolean = true, val rev: Long = 0)

/** One kind of inbox line: phone and inbox, inbox only, or off; about followed tickets, maybe only ones assigned to me. */
@Serializable
data class KindChoice(val level: String = "phone", val scope: String = "following")

/** Phone notifications come silently, or not at all, in these hours (days 1 = Monday … 7 = Sunday). */
@Serializable
data class QuietHours(val on: Boolean = false, val start: String = "19:00", val end: String = "07:00",
                      val days: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7), val mode: String = "silent")

@Serializable
data class NotifySettings(val kinds: Map<String, KindChoice> = emptyMap(), val follow: Map<String, Boolean> = emptyMap(),
                          val quiet: QuietHours = QuietHours(), @SerialName("paused_until") val pausedUntil: String? = null)

@Serializable
data class NotifyKindInfo(val key: String, val label: String, val about: String = "", val follower: Boolean = false)

@Serializable
data class FollowInfo(val key: String, val label: String)

@Serializable
data class NotifySettingsResponse(val settings: NotifySettings = NotifySettings(), val kinds: List<NotifyKindInfo> = emptyList(),
                                  val follow: List<FollowInfo> = emptyList())

@Serializable
data class InboxCount(val unread: Int = 0, @SerialName("latest_rev") val latestRev: Long = 0)

@Serializable
data class TicketTemplate(val id: String, val name: String, val title: String, val description: String = "",
                          val priority: String = "normal", val tags: List<String> = emptyList())

@Serializable
data class RecurringRule(
    val id: String, val name: String, val title: String, val description: String = "", val priority: String = "normal",
    val tags: List<String> = emptyList(), @SerialName("site_id") val siteId: String? = null, val site: String? = null,
    @SerialName("assignee_id") val assigneeId: String? = null, val assignee: String? = null, val every: Int = 1,
    val unit: String = "month", @SerialName("next_on") val nextOn: String, val active: Boolean = true,
    @SerialName("last_ticket_id") val lastTicketId: String? = null,
)

@Serializable
data class ReportSettings(val company: String = "", val address: String = "", val phone: String = "",
                          val email: String = "", val footer: String = "")

@Serializable
data class BulkResult(val changed: Int = 0, val results: List<kotlinx.serialization.json.JsonObject> = emptyList())

// Server updates --------------------------------------------------------------------------------

@Serializable
data class LatestRelease(val tag: String = "", val name: String = "", val notes: String = "", val url: String = "")

@Serializable
data class UpdateProgress(val state: String = "", val step: String = "", val message: String = "",
                          val from: String = "", val to: String = "", val at: Long = 0)

@Serializable
data class StoragePlace(val path: String = "", val kind: String = "local", val source: String = "",
                        val connected: Boolean? = null, val writable: Boolean = false, val free: Long? = null,
                        val total: Long? = null, val last: String? = null)

@Serializable
data class StorageStatus(val media: StoragePlace, val backups: StoragePlace, val warnings: List<String> = emptyList())

@Serializable
data class ServerUpdate(
    val version: String,
    val checking: Boolean = false,
    val latest: LatestRelease? = null,
    @SerialName("update_available") val updateAvailable: Boolean = false,
    val requested: Boolean = false,
    val progress: UpdateProgress? = null,
    @SerialName("can_update") val canUpdate: Boolean = false,
)

// Inventory -------------------------------------------------------------------------------------

@Serializable
data class FieldDef(val key: String = "", val label: String, val type: String = "text",
                    val options: List<String> = emptyList(), val unit: String = "")

@Serializable
data class InvCategory(val id: String, val name: String, @SerialName("parent_id") val parentId: String? = null,
                       val fields: List<FieldDef> = emptyList(), val items: Int = 0,
                       val checklists: List<String> = emptyList())

@Serializable
data class StockPlace(val id: String, val name: String, val kind: String = "store", val archived: Boolean = false)

@Serializable
data class KeyLabel(val key: String, val label: String)

@Serializable
data class InvMeta(
    val categories: List<InvCategory> = emptyList(),
    @SerialName("stock_places") val stockPlaces: List<StockPlace> = emptyList(),
    val statuses: List<KeyLabel> = emptyList(),
    val units: List<String> = emptyList(),
    val manufacturers: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
) {
    fun category(id: String?) = categories.firstOrNull { it.id == id }
    /** "Solar › Inverters" */
    fun path(id: String?): String {
        val parts = mutableListOf<String>()
        var cur = category(id)
        var guard = 0
        while (cur != null && guard++ < 10) { parts.add(0, cur.name); cur = category(cur.parentId) }
        return parts.joinToString(" › ")
    }
    fun statusLabel(key: String) = statuses.firstOrNull { it.key == key }?.label ?: key
}

@Serializable
data class TicketRef(val id: String, val number: String, val title: String = "")

@Serializable
data class HistoryEntry(val at: String, val by: String = "", val action: String,
                        val details: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()))

@Serializable
data class ItemConfig(
    val id: String, val name: String, val version: Int, val kind: String, val body: String = "",
    val filename: String = "", val size: Long = 0, val note: String = "", val by: String = "",
    @SerialName("created_at") val createdAt: String = "", val versions: Int = 1,
)

@Serializable
data class Item(
    val id: String,
    val name: String,
    val category: Ref? = null,
    val manufacturer: String = "",
    val model: String = "",
    @SerialName("part_number") val partNumber: String = "",
    val serial: String? = null,
    val quantity: Double = 1.0,
    val unit: String = "pcs",
    val status: String = "in_stock",
    @SerialName("stock_place") val stockPlace: Ref? = null,
    val site: Ref? = null,
    val ticket: TicketRef? = null,
    @SerialName("install_location") val installLocation: String = "",
    @SerialName("installed_at") val installedAt: String? = null,
    @SerialName("low_stock") val lowStock: Double? = null,
    @SerialName("is_low") val isLow: Boolean = false,
    val notes: String = "",
    val fields: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
    val tags: List<String> = emptyList(),
    @SerialName("updated_at") val updatedAt: String = "",
    val history: List<HistoryEntry> = emptyList(),
    @SerialName("media_list") val mediaList: List<MediaItem> = emptyList(),
    val configs: List<ItemConfig>? = null,
    val photo: String? = null,
    @SerialName("photo_rev") val photoRev: Long? = null,
    val checklists: List<RunSummary> = emptyList(),
    val logins: List<DeviceLogin>? = null,
    val documents: List<ItemDocument> = emptyList(),
) {
    /** "100 m", "1 pcs" → "1", "2.5 m" */
    val amount get() = (if (quantity % 1.0 == 0.0) quantity.toLong().toString() else "%.2f".format(quantity).trimEnd('0').trimEnd('.')) +
        if (unit == "pcs" && quantity == 1.0) "" else " $unit"
    val where get() = when (status) {
        "allocated" -> ticket?.let { "On ${it.number}" } ?: "Allocated"
        "installed" -> listOfNotNull(site?.name, installLocation.ifBlank { null }).joinToString(" · ").ifBlank { "Installed" }
        else -> stockPlace?.name ?: site?.name ?: ""
    }
}

@Serializable
data class ActionResult(val item: Item, val rest: Item? = null)

// Checklists, logins, documents -------------------------------------------------------------------

@Serializable
data class ChecklistTemplate(
    val id: String, val name: String, val description: String = "",
    val blocks: kotlinx.serialization.json.JsonArray = kotlinx.serialization.json.JsonArray(emptyList()),
    val version: Int = 1, val used: Int = 0,
)

@Serializable
data class RunSummary(val id: String, val name: String, val status: String = "open", val answered: Int = 0,
                      val total: Int = 0, val complete: Boolean = false, @SerialName("completed_at") val completedAt: String? = null)

@Serializable
data class Answer(val value: kotlinx.serialization.json.JsonElement = kotlinx.serialization.json.JsonNull,
                  val by: String = "", val at: String = "")

@Serializable
data class ChecklistRun(
    val id: String,
    @SerialName("item_id") val itemId: String,
    val name: String,
    @SerialName("template_version") val templateVersion: Int = 1,
    val blocks: kotlinx.serialization.json.JsonArray,
    val answers: Map<String, Answer> = emptyMap(),
    val status: String = "open",
    val item: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
)

@Serializable
data class DeviceLogin(val id: String, val label: String, val username: String = "", val address: String = "",
                       val note: String = "", @SerialName("has_secret") val hasSecret: Boolean = false,
                       val secret: String? = null)

@Serializable
data class ItemDocument(val id: String, val title: String, val filename: String = "",
                        @SerialName("content_type") val contentType: String = "", val size: Long = 0,
                        val shared: Boolean = false, @SerialName("from_other_item") val fromOtherItem: Boolean = false) {
    val isPdf get() = contentType == "application/pdf"
}

// Time ------------------------------------------------------------------------------------------

@Serializable
data class TimeEntry(
    val id: String,
    @SerialName("user_id") val userId: String = "",
    val user: String = "",
    @SerialName("ticket_id") val ticketId: String? = null,
    @SerialName("ticket_number") val ticketNumber: String? = null,
    @SerialName("ticket_title") val ticketTitle: String? = null,
    @SerialName("site_id") val siteId: String? = null,
    val site: String? = null,
    @SerialName("started_at") val startedAt: String,
    @SerialName("ended_at") val endedAt: String? = null,
    val minutes: Int = 0,
    val running: Boolean = false,
    val note: String = "",
    val source: String = "manual",
)

@Serializable
data class TimerState(val running: TimeEntry? = null)

@Serializable
data class SuggestionTicket(val id: String, val number: String, val title: String)

@Serializable
data class TimeSuggestion(
    @SerialName("site_id") val siteId: String,
    val site: String,
    val start: String,
    val end: String,
    val minutes: Int,
    @SerialName("still_there") val stillThere: Boolean = false,
    val tickets: List<SuggestionTicket> = emptyList(),
)

@Serializable
data class ReportGroup(val key: String, val label: String, val minutes: Int, val entries: Int)

@Serializable
data class TimeReport(val group: String, val groups: List<ReportGroup> = emptyList(),
                      @SerialName("total_minutes") val totalMinutes: Int = 0)

@Serializable
data class Visit(val id: String, @SerialName("site_id") val siteId: String, val site: String? = null,
                 @SerialName("entered_at") val enteredAt: String, @SerialName("left_at") val leftAt: String? = null,
                 val user: String = "")

@Serializable
data class PrefsResponse(val prefs: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
                         @SerialName("default_look") val defaultLook: kotlinx.serialization.json.JsonObject =
                             kotlinx.serialization.json.JsonObject(emptyMap()))

@Serializable
data class SiteUsage(val tickets: Int = 0, val items: Int = 0, @SerialName("time_entries") val timeEntries: Int = 0,
                     val photos: Int = 0)

// Plan ------------------------------------------------------------------------------------------

@Serializable
data class Todo(
    val id: String,
    val title: String,
    val note: String = "",
    val day: String? = null,
    @SerialName("start_time") val startTime: String? = null,
    @SerialName("duration_min") val durationMin: Int? = null,
    val position: Int = 0,
    @SerialName("site_id") val siteId: String? = null,
    val site: String? = null,
    @SerialName("ticket_id") val ticketId: String? = null,
    @SerialName("ticket_number") val ticketNumber: String? = null,
    @SerialName("ticket_title") val ticketTitle: String? = null,
    val done: Boolean = false,
)

@Serializable
data class DueTicket(val id: String, val number: String, val title: String, @SerialName("due_date") val dueDate: String,
                     @SerialName("due_time") val dueTime: String? = null, val site: String? = null,
                     val status: String = "", val overdue: Boolean = false)

@Serializable
data class CalendarData(val todos: List<Todo> = emptyList(), val due: List<DueTicket> = emptyList())

@Serializable
data class TicketSummary(
    val number: String, val title: String, val status: String, val closed: Boolean = false,
    val assignee: String? = null, val overdue: Boolean = false, val done: List<String> = emptyList(),
    val todo: List<String> = emptyList(), @SerialName("time_minutes") val timeMinutes: Int = 0,
    @SerialName("worked_by") val workedBy: List<String> = emptyList(), val notes: Int = 0, val photos: Int = 0,
    @SerialName("last_note") val lastNote: kotlinx.serialization.json.JsonObject? = null,
    @SerialName("last_change") val lastChange: kotlinx.serialization.json.JsonObject? = null,
)

// Job card ---------------------------------------------------------------------------------------

@Serializable
data class JobCard(
    val title: String = "", val description: String = "", val summary: String = "", val recommendations: String = "",
    val show: Map<String, Boolean> = emptyMap(),
    @SerialName("hidden_notes") val hiddenNotes: List<String> = emptyList(),
    @SerialName("note_text") val noteText: Map<String, String> = emptyMap(),
    val photos: List<String>? = null,
    @SerialName("hidden_parts") val hiddenParts: List<String> = emptyList(),
)

@Serializable
data class JobCardNote(val id: String, val author: String = "", @SerialName("created_at") val createdAt: String = "",
                       val body: String = "")

@Serializable
data class JobCardPhoto(val id: String, val rev: Long = 0)

@Serializable
data class JobCardPart(val id: String, val label: String)

@Serializable
data class JobCardData(val card: JobCard, val edited: Boolean = false, val filename: String = "",
                       val notes: List<JobCardNote> = emptyList(), val photos: List<JobCardPhoto> = emptyList(),
                       val parts: List<JobCardPart> = emptyList())
