package io.github.justinmarxgit.wiretrack.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the server is and who is signed in on this phone. */
class Session(context: Context) {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val secure = SecureStore(context)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<State> = _state.asStateFlow()

    data class State(
        val serverUrl: String? = null,
        val signedIn: Boolean = false,
        val restrictions: List<String> = emptyList(),
        /** Why the last session ended, shown on the sign-in screen once. */
        val endedBecause: String? = null,
    )

    private fun load() = State(
        serverUrl = prefs.getString("server", null),
        signedIn = secure.get("refresh") != null,
        restrictions = prefs.getString("restrictions", "")!!.split(",").filter { it.isNotBlank() },
    )

    val serverUrl get() = _state.value.serverUrl
    val accessToken get() = secure.get("access")
    val refreshToken get() = secure.get("refresh")

    fun setServer(url: String?) {
        prefs.edit().putString("server", url).apply()
        _state.value = _state.value.copy(serverUrl = url)
    }

    fun signedIn(result: LoginResult) {
        secure.put("access", result.accessToken)
        secure.put("refresh", result.refreshToken)
        setRestrictions(result.restrictions)
        _state.value = _state.value.copy(signedIn = true, restrictions = result.restrictions, endedBecause = null)
    }

    fun tokensRefreshed(access: String, refresh: String, restrictions: List<String>) {
        secure.put("access", access)
        secure.put("refresh", refresh)
        setRestrictions(restrictions)
    }

    fun setRestrictions(restrictions: List<String>) {
        prefs.edit().putString("restrictions", restrictions.joinToString(",")).apply()
        if (_state.value.restrictions != restrictions) _state.value = _state.value.copy(restrictions = restrictions)
    }

    /** Set by the app: removes what's kept for offline use (wipe: the outbox too). */
    var onSignOut: ((wipe: Boolean) -> Unit)? = null

    /** wipe: the admin asked for this phone's WireTrack data to be removed. */
    fun signOut(reason: String? = null, wipe: Boolean = false) {
        onSignOut?.invoke(wipe)
        secure.put("access", null)
        secure.put("refresh", null)
        prefs.edit().remove("restrictions").apply()
        if (wipe) {
            secure.clear()
        }
        _state.value = _state.value.copy(signedIn = false, restrictions = emptyList(), endedBecause = reason)
    }

    // Single sign-on in progress (kept on disk: Android may close the app while the browser is open)
    fun saveSso(verifier: String, state: String) =
        prefs.edit().putString("sso_verifier", verifier).putString("sso_state", state).apply()

    fun takeSso(): Pair<String, String>? {
        val v = prefs.getString("sso_verifier", null) ?: return null
        val s = prefs.getString("sso_state", null) ?: return null
        prefs.edit().remove("sso_verifier").remove("sso_state").apply()
        return v to s
    }
}
