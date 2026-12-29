package io.github.justinmarxgit.wiretrack.data

import android.content.Context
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/** How the app looks for one person. Saved on their account, so every phone they sign in on looks the same. */
@Serializable
data class Look(
    /** auto (follow the phone), light or dark */
    val theme: String = "auto",
    /** earth, amber, ocean, forest, slate, berry, contrast, phone (Material You colours) or custom */
    val palette: String = "earth",
    /** #RRGGBB, used with palette = custom */
    val primary: String = "#0B6B46",
    /** next (Atkinson Hyperlegible Next, as on the desktop), system, atkinson, lexend, mono or serif */
    val font: String = "next",
    /** Text size: 0.85 to 1.5 */
    val textScale: Float = 1f,
    val boldText: Boolean = false,
    /** compact, comfortable, or large (gloves: everything bigger and easier to hit) */
    val size: String = "comfortable",
    /** Corner roundness in dp */
    val corners: Int = 6,
    /** Bottom tabs in order; ones left out are hidden. "more" in older looks is the account button now. */
    val tabs: List<String> = DEFAULT_TABS,
    val startTab: String = "tickets",
    val photosInLists: Boolean = true,
    val ticketCardSite: Boolean = true,
    val ticketCardAssignee: Boolean = true,
    /** The PDF scroll bar on the left instead of the right (handy for left-handed use) */
    val scrollbarLeft: Boolean = false,
) {
    companion object {
        val DEFAULT_TABS = listOf("tickets", "plan", "sites", "inventory", "time")
    }
}

/** Plan reminders, per person: a morning summary at a time, and a reminder some minutes before a timed to-do. */
@Serializable
data class PlanSettings(val morning: String? = null, val beforeMinutes: Int? = null)

@Serializable
data class SavedFilter(val name: String, val filters: Map<String, String> = emptyMap())

/** The look and saved filters: the admin's default, the person's own on top. Kept on the phone for a fast start. */
class Looks(context: Context, private val api: () -> Api) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }
    private val store = context.getSharedPreferences("look", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var prefs: JsonObject = parse(store.getString("prefs", null))
    private var defaultLook: JsonObject = parse(store.getString("default", null))

    private val _look = MutableStateFlow(effective())
    val look: StateFlow<Look> = _look.asStateFlow()

    private val _filters = MutableStateFlow(savedFilters())
    val filters: StateFlow<List<SavedFilter>> = _filters.asStateFlow()

    /** Ticket lists people saved, here or on the desktop (it says they're in this app's list menu too). */
    private val _views = MutableStateFlow(savedViews())
    val views: StateFlow<List<SavedFilter>> = _views.asStateFlow()

    private val _plan = MutableStateFlow(planSettings())
    val plan: StateFlow<PlanSettings> = _plan.asStateFlow()

    /** Called after the plan settings change here or arrive from the server (another phone). */
    var onPlanChanged: (() -> Unit)? = null

    private fun planSettings(): PlanSettings = runCatching {
        prefs["plan"]?.let { json.decodeFromJsonElement(PlanSettings.serializer(), it) }
    }.getOrNull() ?: PlanSettings()

    fun setPlan(p: PlanSettings) {
        change("plan", json.encodeToJsonElement(p))
    }

    private fun parse(text: String?): JsonObject =
        runCatching { text?.let { json.parseToJsonElement(it).jsonObject } }.getOrNull() ?: JsonObject(emptyMap())

    private fun effective(): Look {
        val own = (prefs["look"] as? JsonObject) ?: JsonObject(emptyMap())
        return runCatching { json.decodeFromJsonElement(Look.serializer(), JsonObject(defaultLook + own)) }.getOrDefault(Look())
    }

    private fun savedFilters(): List<SavedFilter> = runCatching {
        prefs["saved_filters"]?.let { json.decodeFromJsonElement<List<SavedFilter>>(it) }
    }.getOrNull() ?: emptyList()

    private fun savedViews(): List<SavedFilter> = runCatching {
        prefs["ticket_views"]?.let { json.decodeFromJsonElement<List<SavedFilter>>(it) }
    }.getOrNull() ?: emptyList()

    fun saveView(v: SavedFilter) = change("ticket_views",
        json.encodeToJsonElement(savedViews().filterNot { it.name.equals(v.name, ignoreCase = true) } + v))

    fun deleteView(name: String) = change("ticket_views", json.encodeToJsonElement(savedViews().filterNot { it.name == name }))

    private fun publish() {
        store.edit().putString("prefs", prefs.toString()).putString("default", defaultLook.toString()).apply()
        _look.value = effective()
        _filters.value = savedFilters()
        _views.value = savedViews()
        val p = planSettings()
        if (p != _plan.value) { _plan.value = p; onPlanChanged?.invoke() }
    }

    /**
     * Fetches the latest from the server (another phone or the desktop may have changed it), with what was changed here
     * on top. The server keeps the preferences as one piece, so only the parts changed here may be written over it.
     */
    fun refresh() = scope.launch {
        turn.withLock {
            val who = api().account
            val r = runCatching { api().prefs() }.getOrNull() ?: return@launch
            val sending = prefs
            val keys = changed()
            val merged = merge(r.prefs, sending, keys)
            if (keys.isNotEmpty() && runCatching { api().savePrefs(merged) }.isFailure) return@launch
            if (api().account != who) return@launch  // someone else signed in meanwhile
            // Something changed again meanwhile stays, and goes up next time
            val again = keys.filter { prefs[it] != sending[it] } + (changed() - keys)
            prefs = merge(merged, prefs, again.toSet())
            store.edit().putStringSet("changed", again.toSet()).remove("dirty").apply()
            defaultLook = r.defaultLook
            publish()
        }
    }

    private val turn = Mutex()

    /** What was changed here and isn't on the server yet. Older versions only noted that something was. */
    private fun changed(): Set<String> =
        store.getStringSet("changed", null)?.toSet() ?: if (store.getBoolean("dirty", false)) prefs.keys else emptySet()

    private fun change(key: String, value: JsonElement?) {
        prefs = JsonObject(if (value == null) prefs - key else prefs + (key to value))
        store.edit().putStringSet("changed", changed() + key).apply()
        publish()
        refresh()
    }

    fun setLook(look: Look) {
        change("look", json.encodeToJsonElement(look))
    }

    /** Back to the admin's default (or WireTrack's own). */
    fun resetLook() {
        change("look", null)
    }

    /** Admins: everyone who hasn't picked their own look gets this one. */
    suspend fun makeDefault(look: Look) {
        val value = json.encodeToJsonElement(look).jsonObject
        api().saveDefaultLook(value)
        defaultLook = value
        publish()
    }

    fun exportLook(): String = Json { prettyPrint = true }.encodeToString(Look.serializer(), _look.value)

    fun importLook(text: String): Look = json.decodeFromString(Look.serializer(), text.trim()).also { setLook(it) }

    fun saveFilter(f: SavedFilter) {
        val list = savedFilters().filterNot { it.name.equals(f.name, ignoreCase = true) } + f
        change("saved_filters", json.encodeToJsonElement(list))
    }

    fun deleteFilter(name: String) {
        val list = savedFilters().filterNot { it.name == name }
        change("saved_filters", json.encodeToJsonElement(list))
    }

    /** Someone else signs in on this phone: their own look, not the last person's. */
    fun forget() {
        store.edit().remove("dirty").remove("changed").apply()
        prefs = JsonObject(emptyMap())
        publish()
    }
}

/** The server's preferences with only the [keys] changed here taken from [mine] (one that's gone here is removed). */
internal fun merge(server: JsonObject, mine: JsonObject, keys: Set<String>): JsonObject =
    JsonObject(server.filterKeys { it !in keys } + mine.filterKeys { it in keys })
