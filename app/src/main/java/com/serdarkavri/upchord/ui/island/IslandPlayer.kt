package com.serdarkavri.upchord.ui.island

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.serdarkavri.upchord.playback.PlaybackService
import com.serdarkavri.upchord.widget.MediaWidgetActions
import com.serdarkavri.upchord.widget.runWidgetAction

/** What the island's buttons and progress bar act on. */
internal interface IslandControls {
    fun toggle()

    /** Starts playback; the button showing Play calls this, never [toggle]. */
    fun play() = toggle()

    /** Pauses playback; the button showing Pause calls this, never [toggle]. */
    fun pause() = toggle()

    /**
     * Whether playback is set to play, straight from the player, or null when
     * not known. What the play button draws: the widget snapshot it used to
     * draw lags the player, and a button drawn from a stale state toggled the
     * other way to the one it showed.
     */
    val playing: StateFlow<Boolean?> get() = UNKNOWN
    fun next()
    fun previous()
    fun seekTo(positionMs: Long)

    /** Where playback is, in milliseconds, or null when it is not known. */
    fun position(): Long?

    /** How long the track is, in milliseconds, or null when it is not known (or a live stream). */
    fun duration(): Long?

    /** Whether shuffle is on, or null when it is not known. */
    fun shuffleOn(): Boolean? = null

    fun toggleShuffle() = Unit
}

/**
 * One media controller, held for as long as something on screen needs it: the
 * overlay island, the system island or the setup screen's preview.
 *
 * The island's buttons used to go through the home-screen widget's broadcast,
 * which binds a brand-new controller for every tap, waits for its handshake and
 * then lets it go. That is right for a widget, which has no process of its own to
 * keep anything in, but it is what made skipping from the island stutter: every
 * press paid for a connection. Held here, a press is a method call.
 */
private val UNKNOWN: StateFlow<Boolean?> = MutableStateFlow(null)

internal object IslandPlayer : IslandControls {
    private const val TAG = "IslandPlayer"

    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var holders = 0
    private var appContext: Context? = null
    private val playWhenReady = MutableStateFlow<Boolean?>(null)

    override val playing: StateFlow<Boolean?> = playWhenReady.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            val state = controller?.playbackState
            this@IslandPlayer.playWhenReady.value = playWhenReady &&
                state != Player.STATE_ENDED &&
                state != Player.STATE_IDLE
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val active = (controller?.playWhenReady == true) &&
                playbackState != Player.STATE_ENDED &&
                playbackState != Player.STATE_IDLE
            this@IslandPlayer.playWhenReady.value = active
            if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                DynamicIsland.onPlaybackEnded()
            }
        }
    }

    /** Starts the connection if this is the first holder. Pair every call with [release]. */
    fun acquire(context: Context) {
        holders++
        val app = context.applicationContext
        appContext = app
        if (future != null) return
        connect(app)
    }

    /**
     * Connects again when the connection was lost: the playback service can be
     * stopped and started again while the island stays up, and a controller of
     * the old one answers nothing. Cheap to call when all is well.
     */
    fun refresh() {
        val app = appContext ?: return
        val pending = future ?: return
        if (holders == 0 || !pending.isDone || controller?.isConnected == true) return
        controller?.removeListener(listener)
        MediaController.releaseFuture(pending)
        future = null
        controller = null
        playWhenReady.value = null
        connect(app)
    }

    private fun connect(app: Context) {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val pending = MediaController.Builder(app, token).buildAsync()
        future = pending
        pending.addListener(
            {
                // Released, or replaced, while it was connecting.
                if (future !== pending) return@addListener
                controller = runCatching { pending.get() }
                    .onFailure { Log.w(TAG, "Could not connect to playback", it) }
                    .getOrNull()
                    ?.also { connected ->
                        connected.addListener(listener)
                        playWhenReady.value = connected.playWhenReady
                    }
            },
            ContextCompat.getMainExecutor(app),
        )
    }

    /** Drops the connection once the last holder has let go. */
    fun release() {
        if (holders == 0) return
        holders--
        if (holders > 0) return
        controller?.removeListener(listener)
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
        playWhenReady.value = null
    }

    /** The connected controller, when there is one. */
    fun current(): MediaController? = controller?.takeIf { it.isConnected }

    private fun send(action: String) {
        val connected = current()
        if (connected != null) {
            connected.runWidgetAction(action)
            return
        }
        // Not connected (yet): the widget's own path still works, just slower.
        val context = appContext ?: return
        runCatching { MediaWidgetActions.pendingIntent(context, action).send() }
    }

    override fun toggle() = send(MediaWidgetActions.ACTION_TOGGLE)

    override fun play() {
        val connected = current() ?: return toggle()
        if (connected.mediaItemCount == 0) return
        if (connected.playbackState == Player.STATE_ENDED) connected.seekTo(0L)
        if (connected.playbackState == Player.STATE_IDLE) connected.prepare()
        connected.play()
    }

    override fun pause() {
        val connected = current() ?: return toggle()
        connected.pause()
    }

    override fun next() = send(MediaWidgetActions.ACTION_NEXT)

    override fun previous() = send(MediaWidgetActions.ACTION_PREVIOUS)

    override fun seekTo(positionMs: Long) {
        current()?.seekTo(positionMs.coerceAtLeast(0L))
    }

    override fun position(): Long? = current()?.currentPosition

    override fun duration(): Long? = current()?.duration?.takeIf { it != C.TIME_UNSET && it > 0L }

    override fun shuffleOn(): Boolean? = current()?.shuffleModeEnabled

    override fun toggleShuffle() {
        val connected = current() ?: return
        connected.shuffleModeEnabled = !connected.shuffleModeEnabled
    }
}
