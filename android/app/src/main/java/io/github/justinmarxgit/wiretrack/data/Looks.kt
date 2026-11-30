package io.github.justinmarxgit.wiretrack.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

/** How the app looks for one person. Saved on their account, so every phone they sign in on looks the same. */
@Serializable
data class Look(
    /** auto (follow the phone), light or dark */
    val theme: String = "auto",
    /** amber, ocean, forest, slate, berry, contrast, phone (Material You colours) or custom */
    val palette: String = "amber",
    /** #RRGGBB, used with palette = custom */
    val primary: String = "#8A5A00",
    /** system, atkinson, lexend, mono or serif */
    val font: String = "system",
    /** Text size: 0.85 to 1.5 */
    val textScale: Float = 1f,
    val boldText: Boolean = false,
    /** compact, comfortable, or large (gloves: everything bigger and easier to hit) */
    val size: String = "comfortable",
    /** Corner roundness in dp */
    val corners: Int = 14,
    /** Bottom tabs in order; ones left out are hidden (More always stays) */
    val tabs: List<String> = DEFAULT_TABS,
    val startTab: String = "tickets",
    val photosInLists: Boolean = true,
    val ticketCardSite: Boolean = true,
    val ticketCardAssignee: Boolean = true,
    /** The PDF scroll bar on the left instead of the right (handy for left-handed use) */
    val scrollbarLeft: Boolean = false,
) {
    companion object {
        val DEFAULT_TABS = listOf("tickets", "inventory", "sites", "plan", "time", "more")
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

    private val _plan = MutableStateFlow(planSettings())
    val plan: StateFlow<PlanSettings> = _plan.asStateFlow()

    /** Called after the plan settings change here or arrive from the server (another phone). */
    var onPlanChanged: (() -> Unit)? = null

    private fun planSettings(): PlanSettings = runCatching {
        prefs["plan"]?.let { json.decodeFromJsonElement(PlanSettings.serializer(), it) }
    }.getOrNull() ?: PlanSettings()

    fun setPlan(p: PlanSettings) {
        prefs = JsonObject(prefs + ("plan" to json.encodeToJsonElement(p)))
        publish()
        push()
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

    private fun publish() {
        store.edit().putString("prefs", prefs.toString()).putString("default", defaultLook.toString()).apply()
        _look.value = effective()
        _filters.value = savedFilters()
        val p = planSettings()
        if (p != _plan.value) { _plan.value = p; onPlanChanged?.invoke() }
    }

    /** Fetches the latest from the server (another phone may have changed it). */
    fun refresh() = scope.launch {
        // A change made without signal goes up first, so the server's older copy doesn't undo it
        if (store.getBoolean("dirty", false) && runCatching { api().savePrefs(prefs) }.isFailure) return@launch
        store.edit().putBoolean("dirty", false).apply()
        runCatching { api().prefs() }.getOrNull()?.let { r ->
            prefs = r.prefs
            defaultLook = r.defaultLook
            publish()
        }
    }

    private fun push() = scope.launch {
        val ok = runCatching { api().savePrefs(prefs) }.isSuccess
        store.edit().putBoolean("dirty", !ok).apply()
    }

    fun setLook(look: Look) {
        prefs = JsonObject(prefs + ("look" to json.encodeToJsonElement(look)))
        publish()
        push()
    }

    /** Back to the admin's default (or WireTrack's own). */
    fun resetLook() {
        prefs = JsonObject(prefs - "look")
        publish()
        push()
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
        prefs = JsonObject(prefs + ("saved_filters" to json.encodeToJsonElement(list)))
        publish()
        push()
    }

    fun deleteFilter(name: String) {
        val list = savedFilters().filterNot { it.name == name }
        prefs = JsonObject(prefs + ("saved_filters" to json.encodeToJsonElement(list)))
        publish()
        push()
    }

    /** Someone else signs in on this phone: their own look, not the last person's. */
    fun forget() {
        store.edit().putBoolean("dirty", false).apply()
        prefs = JsonObject(emptyMap())
        publish()
    }
}
