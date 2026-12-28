package io.github.justinmarxgit.wiretrack

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import io.github.justinmarxgit.wiretrack.data.Api
import io.github.justinmarxgit.wiretrack.data.AppUpdates
import io.github.justinmarxgit.wiretrack.data.Looks
import io.github.justinmarxgit.wiretrack.data.Offline
import io.github.justinmarxgit.wiretrack.data.SiteTracker
import io.github.justinmarxgit.wiretrack.data.Drafts
import io.github.justinmarxgit.wiretrack.data.Session
import io.github.justinmarxgit.wiretrack.data.SignedOut
import io.github.justinmarxgit.wiretrack.data.Uploads
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class WireTrackApp : Application(), SingletonImageLoader.Factory {
    val session by lazy { Session(this) }
    val offline by lazy { Offline(this) }
    val api by lazy { Api(session, offline) }
    val uploads by lazy { Uploads(this, api) }
    val localStore by lazy { io.github.justinmarxgit.wiretrack.data.LocalStore(this) }
    val sync by lazy { io.github.justinmarxgit.wiretrack.data.Sync(api, localStore) }
    val looks by lazy { Looks(this) { api } }
    val tracker by lazy { SiteTracker(this) }
    val alerts by lazy { io.github.justinmarxgit.wiretrack.data.Alerts(this) }
    val planAlarms by lazy { io.github.justinmarxgit.wiretrack.data.PlanAlarms(this) }

    /** Open the Plan tab (a tapped plan notification) */
    val openPlan = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** A ticket to open, from a tapped phone notification */
    val openTicket = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val appUpdates by lazy { AppUpdates(this) }

    /** wiretrack://auth/callback links from the browser after single sign-on */
    val ssoReturns = MutableSharedFlow<android.net.Uri>(replay = 1, extraBufferCapacity = 1)

    /** Text shared to WireTrack from a maps app, waiting to become a site */
    val sharedPlace = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    override fun onCreate() {
        super.onCreate()
        io.github.justinmarxgit.wiretrack.data.Drafts.use(this, session.account)
        offline.account = { api.account }
        session.onAccount = { account, other ->
            Drafts.use(this, account)
            if (account != null) { offline.claim(account); tracker.claim(account) }
            if (other) { tracker.handOver(); clearFiles() }  // someone else's phone now
        }
        // Updated from 0.13 with work still waiting: it belongs to who is signed in now, also if that session turns out
        // to have ended. The saved copy of "who am I" knows, without needing signal
        if (session.state.value.signedIn && session.account == null) offline.saved("/api/me")?.let { me ->
            runCatching { session.setAccount(api.json.decodeFromString<io.github.justinmarxgit.wiretrack.data.Me>(me).id) }
        }
        offline.publish()
        session.onSignOut = { how ->
            // The copy of what's on the server goes every time. What isn't there yet (changes, photos, visits, drafts)
            // only goes when the person says so, or the phone is wiped
            when (how) {
                SignedOut.ENDED -> { offline.clearCache(); uploads.pause(); tracker.pause() }
                SignedOut.LEFT -> { offline.forget(); uploads.clear(); tracker.forget() }
                SignedOut.WIPED -> { offline.wipe(); uploads.clear(everyone = true); tracker.forget(everyone = true); Drafts.clearEveryone() }
            }
            if (how != SignedOut.ENDED) {
                Drafts.clearAll()
                clearFiles()
            }
            looks.forget()
            alerts.signedOut()
            planAlarms.signedOut()
            sync.clear()
            io.github.justinmarxgit.wiretrack.ui.ScreenCache.clear()
        }
        // Signed in (again): their own waiting work shows and goes out
        kotlinx.coroutines.MainScope().launch {
            session.state.map { api.account }.distinctUntilChanged().collect { account ->
                offline.publish()
                if (account != null) { uploads.resume(); offline.flush(api) }
            }
        }
        // Back online: send what waited, retry uploads, refresh the offline copy
        offline.onReconnect = {
            if (session.state.value.signedIn) {
                offline.flush(api)
                uploads.retryFailed()
                tracker.flush()
            }
        }
        offline.answers = io.github.justinmarxgit.wiretrack.data.LocalAnswers(localStore, api.json)
        offline.sync = { sync.run() }
        offline.onSent = { uploads.retryFailed() }
        offline.watchNetwork()
        looks.onPlanChanged = { planAlarms.schedule() }
        tracker.resume()
    }

    /** Opened photos and PDFs. The camera's own folder is left alone: a picture may be on its way there. */
    private fun clearFiles() {
        cacheDir.listFiles()?.filter { it.name in setOf("media", "drawn", "upload") || it.name.startsWith("signature-") }
            ?.forEach { it.deleteRecursively() }
        SingletonImageLoader.get(this).run { memoryCache?.clear(); diskCache?.clear() }
    }

    // Thumbnails and photos load through the API client, so they carry the sign-in token
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { api.client })) }
        .build()
}
