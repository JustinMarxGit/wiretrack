package io.github.justinmarxgit.wiretrack.ui

import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import io.github.justinmarxgit.wiretrack.WireTrackApp

/**
 * Plays a ticket's video inside WireTrack. It streams through the signed-in API client (so the
 * token goes along) and starts playing before the whole file has arrived: the server answers
 * range requests, so seeking jumps straight to that part of the file.
 */
@OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(app: WireTrackApp, mediaId: String, modifier: Modifier = Modifier, fullscreen: Boolean = false,
                onFullscreen: (Boolean) -> Unit = {}, playing: Boolean = true) {
    val context = LocalContext.current
    val player = remember(mediaId) {
        val source = DefaultMediaSourceFactory(context).setDataSourceFactory(OkHttpDataSource.Factory(app.api.client))
        ExoPlayer.Builder(context).setMediaSourceFactory(source).build().apply {
            setMediaItem(MediaItem.fromUri(app.api.fileUrl(mediaId)))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    // Another app or the lock screen in front: it stops, and waits there
    androidx.lifecycle.compose.LifecycleStartEffect(player) { onStopOrDispose { player.pause() } }
    // Swiped away to another photo or video: it stops
    LaunchedEffect(player, playing) { if (playing) player.playWhenReady = true else player.pause() }
    AndroidView(
        factory = {
            PlayerView(it).apply {
                this.player = player
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setShowNextButton(false)
                setShowPreviousButton(false)
                setFullscreenButtonClickListener { full -> onFullscreen(full) }
            }
        },
        update = { it.setFullscreenButtonState(fullscreen) },
        modifier = modifier,
    )
    // Fullscreen turns the phone sideways; leaving it gives the rotation back
    DisposableEffect(fullscreen) {
        val activity = context as? android.app.Activity
        activity?.requestedOrientation = if (fullscreen) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose { activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
}
