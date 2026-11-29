package io.github.justinmarxgit.wiretrack

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import io.github.justinmarxgit.wiretrack.data.Api
import io.github.justinmarxgit.wiretrack.data.AppUpdates
import io.github.justinmarxgit.wiretrack.data.Session
import io.github.justinmarxgit.wiretrack.data.Uploads
import kotlinx.coroutines.flow.MutableSharedFlow

class WireTrackApp : Application(), SingletonImageLoader.Factory {
    val session by lazy { Session(this) }
    val api by lazy { Api(session) }
    val uploads by lazy { Uploads(this, api) }
    val appUpdates by lazy { AppUpdates(this) }

    /** wiretrack://auth/callback links from the browser after single sign-on */
    val ssoReturns = MutableSharedFlow<android.net.Uri>(replay = 1, extraBufferCapacity = 1)

    /** Text shared to WireTrack from a maps app, waiting to become a site */
    val sharedPlace = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    // Thumbnails and photos load through the API client, so they carry the sign-in token
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { api.client })) }
        .build()
}
