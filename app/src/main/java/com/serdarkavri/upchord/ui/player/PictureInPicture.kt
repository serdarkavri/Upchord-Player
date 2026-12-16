package com.serdarkavri.upchord.ui.player

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.util.Rational
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.playback.MusicOnlyPlayback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/** Above the full player's and the mini player's surfaces, so the PiP window always gets the picture. */
private const val PIP_PRIORITY = 100

/** Android's own bounds for a PiP window's aspect ratio. */
private const val MIN_PIP_ASPECT = 0.42f
private const val MAX_PIP_ASPECT = 2.39f

private const val TAG = "PictureInPicture"

/**
 * Picture-in-Picture for a music video's picture.
 *
 * The audio stays where it always is, in [com.serdarkavri.upchord.playback.PlaybackService],
 * so leaving the app mid-video keeps playing either way. What this adds is the
 * picture: while a music video with a picture is playing, the activity hands
 * itself to the system when the listener goes home, and the PiP window shows
 * that picture alone. Android 12+ enters on its own
 * ([PictureInPictureParams.Builder.setAutoEnterEnabled]); older releases ask
 * from [Activity.onUserLeaveHint].
 *
 * Only while the video plays: a paused video, a song, or a music video shown
 * as its artwork (Prefer music-only) leaves the app the ordinary way.
 */
object PictureInPicture {

    private var activity: WeakReference<Activity>? = null

    /** Whether going home now should open a PiP window. */
    private var eligible = false

    /** The last parameters handed to the activity, so an update does not re-post them. */
    private var applied: Pair<Boolean, Rational>? = null

    private val _inPictureInPicture = MutableStateFlow(false)

    /** Whether the activity is running in a PiP window now. */
    val inPictureInPicture: StateFlow<Boolean> = _inPictureInPicture.asStateFlow()

    private val _videoId = MutableStateFlow<String?>(null)

    /** The video whose picture the PiP window should draw, or null when there is none. */
    val videoId: StateFlow<String?> = _videoId.asStateFlow()

    fun attach(activity: Activity) {
        this.activity = WeakReference(activity)
        applied = null
    }

    fun detach(activity: Activity) {
        if (this.activity?.get() !== activity) return
        this.activity = null
        eligible = false
        applied = null
        _videoId.value = null
        _inPictureInPicture.value = false
    }

    /**
     * The now-playing item and whether it is playing, reported by the
     * composition whenever either changes, or the picture's shape does.
     * Main thread.
     */
    fun update(song: Song?, playing: Boolean) {
        val picture = song?.takeIf { it.isVideo && MusicOnlyPlayback.showsPicture(it) }
        // Once in a window, keep drawing the video that opened it; a pause
        // there is the listener's to undo from the window's own controls.
        if (picture != null || !_inPictureInPicture.value) _videoId.value = picture?.videoId
        val host = activity?.get()
        eligible = picture != null && playing && host != null &&
            host.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        applyParams()
    }

    /** A leave the auto-enter switch does not cover: Android 11 and below. */
    fun onUserLeaveHint() {
        if (!eligible || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        val host = activity?.get() ?: return
        runCatching { host.enterPictureInPictureMode(params()) }
            .onFailure { Log.w(TAG, "Could not enter picture-in-picture", it) }
    }

    fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        _inPictureInPicture.value = isInPictureInPictureMode
    }

    private fun applyParams() {
        val host = activity?.get() ?: return
        if (!host.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val ratio = aspectRatio(MusicVideoEngine.aspect.value)
        val key = eligible to ratio
        if (key == applied) return
        applied = key
        // Throws on an activity that does not declare PiP support (the TV
        // build shares this code with its own manifest).
        runCatching { host.setPictureInPictureParams(params(ratio)) }
            .onFailure { Log.w(TAG, "Could not set picture-in-picture parameters", it) }
    }

    private fun params(ratio: Rational = aspectRatio(MusicVideoEngine.aspect.value)): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setAspectRatio(ratio)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(eligible).setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun aspectRatio(aspect: Float): Rational {
        val safe = aspect.coerceIn(MIN_PIP_ASPECT, MAX_PIP_ASPECT)
        return if (safe >= 1f) {
            Rational(1_000, (1_000 / safe).roundToInt().coerceAtLeast(1))
        } else {
            Rational((1_000 * safe).roundToInt().coerceAtLeast(1), 1_000)
        }
    }
}

/**
 * What the PiP window draws: the video's picture alone, on black, filling the
 * window the system sizes from the same aspect ratio. Laid over the app rather
 * than in place of it, so the pages, the open sheet and their scroll positions
 * are all where they were when the window is expanded again.
 */
@Composable
internal fun PictureInPictureVideo(videoId: String?) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (videoId != null) {
            AndroidMusicVideo(
                videoId = videoId,
                fit = true,
                onRenderedChanged = {},
                modifier = Modifier.fillMaxSize(),
                priority = PIP_PRIORITY,
                forceForeground = true,
            )
        }
    }
}
