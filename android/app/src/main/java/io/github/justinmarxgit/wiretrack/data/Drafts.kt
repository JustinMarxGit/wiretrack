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
 * Passwords never go in here. Everyone who signs in on this phone has their own.
 */
object Drafts {
    private var prefs: SharedPreferences? = null

    private lateinit var app: Context

    /** [account]: whose drafts; null while that isn't known. What was typed before it was known becomes theirs. */
    fun use(context: Context, account: String?) {
        app = context.applicationContext
        val unowned = app.getSharedPreferences("drafts", Context.MODE_PRIVATE)
        prefs = if (account == null) unowned else app.getSharedPreferences("drafts-$account", Context.MODE_PRIVATE).also { own ->
            if (unowned.all.isNotEmpty()) {
                own.edit().apply { unowned.all.forEach { (k, v) -> if (v is String) putString(k, v) } }.commit()
                unowned.edit().clear().commit()
            }
        }
    }

    fun get(key: String): String? = prefs?.getString(key, null)
    fun put(key: String, value: String) = prefs?.edit()?.putString(key, value)?.apply()
    fun clear(vararg keys: String) = prefs?.edit()?.apply { keys.forEach { remove(it) } }?.apply()

    /** Signed out on purpose: this person's drafts go. */
    fun clearAll() = prefs?.edit()?.clear()?.apply()

    /** A wiped phone keeps nobody's. */
    fun clearEveryone() {
        java.io.File(app.dataDir, "shared_prefs").list()?.filter { it.startsWith("drafts") && it.endsWith(".xml") }
            ?.forEach { app.getSharedPreferences(it.removeSuffix(".xml"), Context.MODE_PRIVATE).edit().clear().commit() }
    }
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
