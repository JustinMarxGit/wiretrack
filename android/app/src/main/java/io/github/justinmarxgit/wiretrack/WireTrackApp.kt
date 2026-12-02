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
import io.github.justinmarxgit.wiretrack.data.Session
import io.github.justinmarxgit.wiretrack.data.Uploads
import kotlinx.coroutines.flow.MutableSharedFlow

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
        io.github.justinmarxgit.wiretrack.data.Drafts.init(this)
        session.onSignOut = { wipe ->
            if (wipe) offline.wipe() else offline.clearCache()
            looks.forget()
            tracker.signedOut()
            alerts.signedOut()
            planAlarms.signedOut()
            uploads.clear()
            sync.clear()
            io.github.justinmarxgit.wiretrack.data.Drafts.clearAll()
            io.github.justinmarxgit.wiretrack.ui.ScreenCache.clear()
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
        offline.sync = { runCatching { sync.run() } }
        offline.watchNetwork()
        looks.onPlanChanged = { planAlarms.schedule() }
        tracker.resume()
        // Photos and videos still waiting from last time carry on
        if (session.state.value.signedIn) uploads.items
    }

    // Thumbnails and photos load through the API client, so they carry the sign-in token
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { api.client })) }
        .build()
}
