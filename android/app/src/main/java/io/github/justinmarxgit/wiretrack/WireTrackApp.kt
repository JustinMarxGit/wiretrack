package io.github.justinmarxgit.wiretrack

import android.app.Application
import io.github.justinmarxgit.wiretrack.data.Api
import io.github.justinmarxgit.wiretrack.data.Session
import kotlinx.coroutines.flow.MutableSharedFlow

class WireTrackApp : Application() {
    val session by lazy { Session(this) }
    val api by lazy { Api(session) }

    /** wiretrack://auth/callback links from the browser after single sign-on */
    val ssoReturns = MutableSharedFlow<android.net.Uri>(replay = 1, extraBufferCapacity = 1)
}
