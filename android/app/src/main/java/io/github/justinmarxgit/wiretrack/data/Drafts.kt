package io.github.justinmarxgit.wiretrack.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.drop

/**
 * Typed but not saved yet: kept on the phone as you type, and back the next time the same thing is opened
 * (a note on that ticket, a new ticket, that configuration…), even after the app was closed. Saving clears it.
 * Passwords never go in here.
 */
object Drafts {
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        prefs = context.getSharedPreferences("drafts", Context.MODE_PRIVATE)
    }

    fun get(key: String): String? = prefs?.getString(key, null)
    fun put(key: String, value: String) = prefs?.edit()?.putString(key, value)?.apply()
    fun clear(vararg keys: String) = prefs?.edit()?.apply { keys.forEach { remove(it) } }?.apply()

    /** Someone else signs in on this phone: they don't get the last person's drafts. */
    fun clearAll() = prefs?.edit()?.clear()?.apply()
}

/** Text that survives closing: starts from the saved draft (or [initial]) and keeps the draft up to date. */
@Composable
fun rememberDraft(key: String, initial: String = ""): MutableState<String> {
    val state = remember(key) { mutableStateOf(Drafts.get(key)?.takeIf { it.isNotBlank() } ?: initial) }
    LaunchedEffect(key) {
        snapshotFlow { state.value }.drop(1).collect { v ->
            if (v.isBlank() || v == initial) Drafts.clear(key) else Drafts.put(key, v)
        }
    }
    return state
}

/** True when any of these had unsaved text waiting when the form opened (so the form can say so). */
@Composable
fun hadDraft(vararg keys: String): Boolean = remember(*keys) { keys.any { !Drafts.get(it).isNullOrBlank() } }
