package io.github.justinmarxgit.wiretrack.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How a session ended, which decides what stays on the phone. */
enum class SignedOut {
    /** The server ended it, or it ran out: unsent work stays for when the same person signs in again */
    ENDED,
    /** The person signed out here: everything of theirs goes */
    LEFT,
    /** An admin asked for this phone to be cleared: everything goes */
    WIPED,
}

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
        val account: String? = null,
    )

    private fun load() = State(
        serverUrl = prefs.getString("server", null),
        signedIn = secure.get("refresh") != null,
        restrictions = prefs.getString("restrictions", "")!!.split(",").filter { it.isNotBlank() },
        account = prefs.getString("account", null),
    )

    val serverUrl get() = _state.value.serverUrl
    val accessToken get() = secure.get("access")
    val refreshToken get() = secure.get("refresh")

    fun setServer(url: String?) {
        prefs.edit().putString("server", url).apply()
        _state.value = _state.value.copy(serverUrl = url)
    }

    /**
     * Whose work is on this phone: the person's id (never the same on two servers, and it stays the same when a server
     * gets another address). It stays after a session ended by itself, so work
     * that wasn't sent yet goes out when the same person is back, and never under someone else's name.
     */
    val account: String? get() = prefs.getString("account", null)

    /** Set by the app: who it is, or null while an older server hasn't said yet. [other]: someone else than last time. */
    var onAccount: ((account: String?, other: Boolean) -> Unit)? = null

    fun setAccount(userId: String) {
        val now = userId
        if (now == account) return
        val last = account ?: prefs.getString("last_account", null)
        prefs.edit().putString("account", now).remove("last_account").commit()
        onAccount?.invoke(now, last != null && last != now)
        _state.value = _state.value.copy(account = now)
    }

    fun signedIn(result: LoginResult) {
        // Servers before 0.14 don't say who signed in; until /api/me does, nothing that was waiting is sent
        if (result.userId != null) setAccount(result.userId)
        else account?.let {
            prefs.edit().putString("last_account", it).remove("account").commit()
            onAccount?.invoke(null, false)
            _state.value = _state.value.copy(account = null)
        }
        secure.putAll("access" to result.accessToken, "refresh" to result.refreshToken)
        setRestrictions(result.restrictions)
        _state.value = _state.value.copy(signedIn = true, restrictions = result.restrictions, endedBecause = null)
    }

    fun tokensRefreshed(access: String, refresh: String, restrictions: List<String>) {
        // Written before going on: the old refresh token is used up, so losing this one means signing in again
        secure.putAll("access" to access, "refresh" to refresh)
        setRestrictions(restrictions)
    }

    fun setRestrictions(restrictions: List<String>) {
        prefs.edit().putString("restrictions", restrictions.joinToString(",")).apply()
        if (_state.value.restrictions != restrictions) _state.value = _state.value.copy(restrictions = restrictions)
    }

    /** Set by the app: removes what shouldn't stay on the phone. */
    var onSignOut: ((SignedOut) -> Unit)? = null

    fun signOut(reason: String? = null, how: SignedOut = SignedOut.ENDED) {
        secure.putAll("access" to null, "refresh" to null)
        onSignOut?.invoke(how)
        prefs.edit().remove("restrictions").apply {
            if (how != SignedOut.ENDED) { remove("account"); remove("last_account") }
        }.apply()
        if (how == SignedOut.WIPED) secure.clear()
        _state.value = _state.value.copy(signedIn = false, restrictions = emptyList(), endedBecause = reason,
            account = account)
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
