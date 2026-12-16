package com.serdarkavri.upchord.ui.island

import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.serdarkavri.upchord.data.settings.AppSettings
import com.serdarkavri.upchord.data.settings.IslandConfig
import com.serdarkavri.upchord.widget.MediaWidgetSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "DynamicIsland"

/**
 * What is playing, at the top of the screen (or in its corner), over other apps
 * and over UpChord itself, its player included.
 *
 * There are two islands to choose from. UpChord's own is an overlay window it
 * draws itself, around the front camera, as the classic capsule, or as a small
 * playback window in the bottom-right corner. The system's is an Android 16+
 * Live Update: a notification the system shows as a chip in the status bar,
 * looking however the phone makes it look.
 *
 * Whether either should be up is decided in one place, [reconcile], from
 * everything that bears on it: the setting, whether the island's setup screen
 * is showing, the track the playback service last reported, the orientation and
 * the lock screen. That is re-run on every change and on a heartbeat while the
 * island is wanted, so a window the system took away, a permission that arrived
 * late or an attach that failed is put right within a couple of seconds.
 */
object DynamicIsland {
    /** How long a paused island stays up so playback can be resumed from it. */
    private const val LINGER_MS = 6_000L

    /** How often a wanted island is checked and put back if it is gone. */
    private const val HEARTBEAT_MS = 2_500L
    private const val LIVE_EQ_HEARTBEAT_MS = 1_100L

    /**
     * How long the island waits out a moment with no track. Between two tracks,
     * or while a new queue is put in, the service can report none for an
     * instant; closing the window for that and opening it again is what made a
     * skip from the island jump.
     */
    private const val GAP_MS = 2_500L

    private enum class Mode { SHOW, LINGER, GAP, HIDE }

    private class Inputs(
        val track: MediaWidgetSnapshot,
        /** The island's setup screen is up, with its own preview where the island would be. */
        val setupOpen: Boolean,
        val playbackEnded: Boolean,
        val enabled: Boolean,
        val mode: Int,
        val liveUpdate: Boolean,
        val liveOptions: IslandLiveUpdate.Options,
    )

    private class Target(val context: Context, val type: Int)

    private val snapshot = MutableStateFlow(MediaWidgetSnapshot.EMPTY)
    private val shown = MutableStateFlow(MediaWidgetSnapshot.EMPTY)
    private val setupOpen = MutableStateFlow(false)
    private val playbackEnded = MutableStateFlow(false)
    private val appForeground = MutableStateFlow(false)
    private val environment = MutableStateFlow(0)
    private val accessibility = MutableStateFlow(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var app: Application? = null
    private var host: IslandHost? = null
    private var playerHeld = false
    private var warnedNoTarget = false

    /** The track the overlay draws: the last real one, kept through a gap between tracks. */
    internal val shownTrack: StateFlow<MediaWidgetSnapshot> = shown.asStateFlow()

    /** True while [MainActivity] is resumed in the foreground. */
    internal val inForeground: StateFlow<Boolean> = appForeground.asStateFlow()

    /** The playback service's latest state, as it reported it. */
    internal val currentTrack: StateFlow<MediaWidgetSnapshot> = snapshot.asStateFlow()

    /** Whether the accessibility service that lets the island sit above the status bar is on. */
    val accessibilityConnected: StateFlow<Boolean> = accessibility.asStateFlow()

    fun init(application: Application) {
        if (app != null) return
        app = application
        // A Live Update left by a process that died with it up.
        IslandLiveUpdate.clear(application)

        ContextCompat.registerReceiver(
            application,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) = bump()
            },
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        application.registerComponentCallbacks(
            object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    host?.refresh()
                    bump()
                }

                override fun onLowMemory() = Unit
            },
        )

        scope.launch {
            val liveOptionsFlow = combine(
                combine(
                    AppSettings.dynamicIslandLiveStyle,
                    AppSettings.dynamicIslandLiveIndicator,
                    AppSettings.dynamicIslandLiveButtons,
                ) { style, indicator, buttons -> Triple(style, indicator, buttons) },
                combine(
                    AppSettings.dynamicIslandLiveColorMode,
                    AppSettings.dynamicIslandLiveColor,
                    AppSettings.dynamicIslandLiveArtStyle,
                ) { colorMode, customColor, artStyle -> Triple(colorMode, customColor, artStyle) },
            ) { a, b ->
                IslandLiveUpdate.Options(
                    style = a.first,
                    indicator = a.second,
                    buttons = a.third,
                    colorMode = b.first,
                    customColor = b.second,
                    artStyle = b.third,
                )
            }
            combine(
                combine(snapshot, setupOpen, playbackEnded, environment) { track, setup, ended, _ ->
                    arrayOf<Any>(track, setup, ended)
                },
                combine(
                    AppSettings.dynamicIsland,
                    AppSettings.dynamicIslandMode,
                    AppSettings.dynamicIslandLiveUpdate,
                    liveOptionsFlow,
                ) { on, mode, liveUpdate, liveOpts ->
                    arrayOf<Any>(on, mode, liveUpdate, liveOpts)
                },
            ) { state, cfg ->
                Inputs(
                    track = state[0] as MediaWidgetSnapshot,
                    setupOpen = state[1] as Boolean,
                    playbackEnded = state[2] as Boolean,
                    enabled = cfg[0] as Boolean,
                    mode = cfg[1] as Int,
                    liveUpdate = cfg[2] as Boolean,
                    liveOptions = cfg[3] as IslandLiveUpdate.Options,
                )
            }.collectLatest(::reconcile)
        }
    }

    /** The playback service's latest state; the same snapshot the home-screen widget draws. */
    internal fun publish(state: MediaWidgetSnapshot) {
        if (state.isPlaying) {
            playbackEnded.value = false
        }
        snapshot.value = state
    }

    /** Called when ExoPlayer reaches STATE_ENDED or STATE_IDLE so the island dismisses automatically. */
    internal fun onPlaybackEnded() {
        playbackEnded.value = true
        bump()
    }

    /**
     * The setup screen is showing (or has gone). It draws its own island where
     * the real one would sit, so the real one steps aside meanwhile.
     */
    internal fun onSetupVisible(visible: Boolean) {
        setupOpen.value = visible
    }

    internal fun onAppForegroundChanged(foreground: Boolean) {
        appForeground.value = foreground
    }

    internal fun onAccessibilityChanged(connected: Boolean) {
        accessibility.value = connected
        bump()
    }

    private fun bump() = environment.update { it + 1 }

    private fun decide(application: Application, input: Inputs): Mode = when {
        !input.enabled -> Mode.HIDE
        // Up over the app too, the player included: only the setup screen, with
        // its own preview in the island's place, sends it away.
        input.setupOpen || isLandscape(application) || isLocked(application) -> Mode.HIDE
        input.playbackEnded && !input.track.isPlaying -> Mode.HIDE
        !input.track.hasTrack -> Mode.GAP
        input.track.isPlaying -> Mode.SHOW
        else -> Mode.LINGER
    }

    /**
     * Brings the island in line with [input] and keeps it that way until the
     * inputs change (which cancels this and starts it again): the decision is
     * made again on every beat, so a screen that locked or turned sideways, or a
     * window the system dropped, is handled without waiting for the next track.
     */
    private suspend fun reconcile(input: Inputs) {
        val application = app ?: return
        if (input.track.hasTrack) shown.value = input.track
        var lingerSince = 0L
        var gapSince = 0L
        while (true) {
            val mode = decide(application, input)
            val now = SystemClock.elapsedRealtime()
            when (mode) {
                Mode.SHOW -> show(application, input)
                Mode.LINGER -> {
                    if (lingerSince == 0L) lingerSince = now
                    if (now - lingerSince >= LINGER_MS) {
                        hideAll(application)
                        return
                    }
                    show(application, input)
                }
                Mode.GAP -> {
                    if (gapSince == 0L) gapSince = now
                    if (!isShowing() || now - gapSince >= GAP_MS) {
                        hideAll(application)
                        return
                    }
                }
                Mode.HIDE -> {
                    hideAll(application)
                    return
                }
            }
            val animatedChip = input.liveOptions.indicator == IslandLiveUpdate.INDICATOR_EQUALIZER ||
                input.liveOptions.indicator == IslandLiveUpdate.INDICATOR_NOTE
            val liveEqTick = mode == Mode.SHOW &&
                input.mode == IslandConfig.MODE_SYSTEM &&
                IslandLiveUpdate.supported &&
                input.liveUpdate &&
                animatedChip &&
                input.track.isPlaying
            delay(
                when {
                    liveEqTick -> LIVE_EQ_HEARTBEAT_MS
                    mode == Mode.SHOW -> HEARTBEAT_MS
                    else -> 500L
                },
            )
        }
    }

    private suspend fun show(application: Application, input: Inputs) {
        if (!playerHeld) {
            IslandPlayer.acquire(application)
            playerHeld = true
        } else {
            IslandPlayer.refresh()
        }
        if (input.mode == IslandConfig.MODE_SYSTEM && IslandLiveUpdate.supported) {
            removeOverlay()
            if (input.liveUpdate) {
                IslandLiveUpdate.show(application, input.track, input.liveOptions)
            } else {
                IslandLiveUpdate.hide(application)
            }
        } else {
            IslandLiveUpdate.hide(application)
            ensureOverlay(application)
        }
    }

    private fun isShowing(): Boolean = host?.isShowing() == true || IslandLiveUpdate.isPosted

    private fun isLandscape(application: Application): Boolean =
        application.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun isLocked(application: Application): Boolean =
        application.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun target(application: Application): Target? {
        val service = IslandAccessibilityService.instance
        if (service != null) return Target(service, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        if (Settings.canDrawOverlays(application)) {
            return Target(application, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        }
        return null
    }

    private fun ensureOverlay(application: Application) {
        val target = target(application)
        if (target == null) {
            if (!warnedNoTarget) Log.w(TAG, "No overlay permission and no accessibility service; nothing to draw on")
            warnedNoTarget = true
            removeOverlay()
            return
        }
        warnedNoTarget = false
        val current = host
        if (current != null && current.windowType == target.type && current.isShowing()) return
        removeOverlay()
        host = try {
            IslandHost(application, target.context, target.type).also { it.attach() }
        } catch (error: Exception) {
            Log.e(TAG, "Could not show the island", error)
            null
        }
    }

    private fun removeOverlay() {
        host?.detach()
        host = null
    }

    private fun hideAll(application: Application) {
        removeOverlay()
        IslandLiveUpdate.hide(application)
        if (playerHeld) {
            IslandPlayer.release()
            playerHeld = false
        }
    }
}

/** Owns the overlay window and the lifecycle a [ComposeView] needs outside an activity. */
private class IslandHost(
    private val appContext: Context,
    private val windowContext: Context,
    val windowType: Int,
) : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    private val windowManager: WindowManager = windowContext.getSystemService(WindowManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val geo = MutableStateFlow(readIslandGeo(windowContext, windowManager))
    private var compactView: ComposeView? = null
    private var expandedView: ComposeView? = null
    private var closeHandoffJob: Job? = null
    private var attachedAt = 0L

    private fun createWindowParams(titleSuffix: String): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "UpChord Dynamic Island$titleSuffix"
            windowAnimations = 0
            // Without this the window is kept out of the camera cut-out, which is
            // exactly where the island is meant to sit.
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    // Two dedicated fixed-size windows (compact + expanded) so neither window ever
    // shrinks while visible — eliminating Android's SurfaceFlinger left-edge resize jump.
    private val compactParams = createWindowParams("")
    private val expandedParams = createWindowParams(" Expanded")

    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    init {
        savedState.performAttach()
        savedState.performRestore(null)
    }

    /**
     * Whether the window is up. A window added a moment ago has not been
     * attached by the view system yet, so a short grace keeps the heartbeat from
     * tearing down an island that is only just appearing.
     */
    fun isShowing(): Boolean {
        val current = compactView ?: return false
        return current.isAttachedToWindow || SystemClock.elapsedRealtime() - attachedAt < ATTACH_GRACE_MS
    }

    fun attach() {
        applyPlacement(compactParams, forExpanded = false)
        val compose = ComposeView(windowContext).apply {
            setViewTreeLifecycleOwner(this@IslandHost)
            setViewTreeSavedStateRegistryOwner(this@IslandHost)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val track by DynamicIsland.shownTrack.collectAsState()
                val screen by geo.collectAsState()
                OverlayIslandCompact(
                    track = track,
                    geo = screen,
                    belowStatusBar = windowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    onRequestExpand = ::openExpandedWindow,
                )
            }
        }
        registry.currentState = Lifecycle.State.RESUMED
        windowManager.addView(compose, compactParams)
        compactView = compose
        attachedAt = SystemClock.elapsedRealtime()
        // Placement and window size can change while the island is up: the setup screen saves.
        scope.launch {
            combine(
                listOf<Flow<Any>>(
                    AppSettings.dynamicIslandLayout,
                    AppSettings.dynamicIslandAlign,
                    AppSettings.dynamicIslandOffset,
                    AppSettings.dynamicIslandOffsetX,
                    AppSettings.dynamicIslandScale,
                    AppSettings.dynamicIslandTextScale,
                    AppSettings.dynamicIslandIconScale,
                    AppSettings.dynamicIslandWindow,
                    AppSettings.dynamicIslandRadius,
                    AppSettings.dynamicIslandCapsule,
                    AppSettings.dynamicIslandBarAnim,
                ),
            ) { values -> values.toList() }
                .distinctUntilChanged()
                .collect { relayout() }
        }
    }

    /** The screen changed shape (rotation, a fold, a density change): read it again. */
    fun refresh() {
        geo.value = readIslandGeo(windowContext, windowManager)
        relayout()
    }

    private fun openExpandedWindow() {
        if (compactView == null) return
        if (closeHandoffJob != null) {
            closeHandoffJob?.cancel()
            closeHandoffJob = null
            removeExpandedView()
        }
        if (expandedView != null) return
        applyPlacement(expandedParams, forExpanded = true)
        val compose = ComposeView(windowContext).apply {
            setViewTreeLifecycleOwner(this@IslandHost)
            setViewTreeSavedStateRegistryOwner(this@IslandHost)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                val track by DynamicIsland.shownTrack.collectAsState()
                val screen by geo.collectAsState()
                OverlayIslandExpanded(
                    track = track,
                    geo = screen,
                    onSurfaceReady = { compactView?.visibility = View.INVISIBLE },
                    onCollapseSettled = ::closeExpandedWindow,
                )
            }
        }
        expandedView = compose
        runCatching { windowManager.addView(compose, expandedParams) }.onFailure {
            expandedView = null
            compactView?.visibility = View.VISIBLE
        }
    }

    private fun closeExpandedWindow() {
        // Show the untouched, pre-centered compact window first, wait ~3 frames so it is
        // guaranteed composited, then remove the expanded window with zero resize flicker.
        compactView?.visibility = View.VISIBLE
        closeHandoffJob?.cancel()
        closeHandoffJob = scope.launch {
            delay(HANDOFF_SETTLE_MS)
            removeExpandedView()
        }
    }

    private fun removeExpandedView() {
        expandedView?.let { runCatching { windowManager.removeView(it) } }
        expandedView = null
    }

    fun detach() {
        closeHandoffJob?.cancel()
        closeHandoffJob = null
        scope.cancel()
        removeExpandedView()
        compactView?.let { runCatching { windowManager.removeView(it) } }
        compactView = null
        registry.currentState = Lifecycle.State.DESTROYED
    }

    private fun relayout() {
        applyPlacement(compactParams, forExpanded = false)
        compactView?.let { runCatching { windowManager.updateViewLayout(it, compactParams) } }
        if (expandedView != null) {
            applyPlacement(expandedParams, forExpanded = true)
            expandedView?.let { runCatching { windowManager.updateViewLayout(it, expandedParams) } }
        }
    }

    private fun density(): Float = windowContext.resources.displayMetrics.density

    private fun px(dp: Float): Int = (dp * density()).roundToInt()

    private fun pxCeil(dp: Float): Int = ceil(dp * density()).toInt().coerceAtLeast(1)

    /** Puts [target] where the island belongs; the island grows from the window's anchored edge. */
    private fun applyPlacement(target: WindowManager.LayoutParams, forExpanded: Boolean) {
        val config = AppSettings.islandConfig()
        val screen = geo.value
        val metrics = islandMetrics(config, screen)
        val layout = metrics.layout
        val winWidthDp = if (forExpanded) {
            if (screen.screenWidthDp > 0f) {
                min(screen.screenWidthDp, islandWindowWidth(metrics))
            } else {
                islandWindowWidth(metrics)
            }
        } else {
            metrics.compactW + COMPACT_WINDOW_PAD_DP
        }
        val belowStatusBar = windowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        val touchPadBottom = if (!forExpanded && belowStatusBar && layout != IslandConfig.LAYOUT_CORNER) {
            COMPACT_TOUCH_PAD_BOTTOM_DP
        } else {
            0f
        }
        val winHeightDp = if (forExpanded) {
            islandWindowHeight(metrics)
        } else {
            metrics.compactH + COMPACT_WINDOW_PAD_DP + touchPadBottom
        }
        target.width = pxCeil(winWidthDp)
        target.height = pxCeil(winHeightDp)
        when (layout) {
            IslandConfig.LAYOUT_CAMERA -> {
                // Centred on the hole itself, so the camera sits in the middle of the capsule.
                // While open, clamp horizontal offset; OverlayIslandExpanded compensates with
                // translationX so the closed pill never jumps horizontally.
                val (rawX, clampedX) = islandHorizontalOffsets(config, screen, metrics.expandedW, layout)
                target.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                target.x = px(if (forExpanded) clampedX else rawX)
                target.y = px(islandTopDp(config, screen, metrics.compactH, layout))
            }
            IslandConfig.LAYOUT_CORNER -> {
                // From the bottom-right corner, above the navigation bar. A positive
                // nudge moves right and down, so it takes away from the margins.
                target.gravity = Gravity.BOTTOM or Gravity.END
                target.x = px(max(0f, CORNER_MARGIN_DP - config.offsetX))
                target.y = px(max(0f, screen.navBarDp + CORNER_MARGIN_DP - config.offsetY))
            }
            else -> {
                val horizontal = when (config.align) {
                    0 -> Gravity.START
                    2 -> Gravity.END
                    else -> Gravity.CENTER_HORIZONTAL
                }
                target.gravity = Gravity.TOP or horizontal
                target.x = when (horizontal) {
                    Gravity.CENTER_HORIZONTAL -> {
                        val (rawX, clampedX) = islandHorizontalOffsets(config, screen, metrics.expandedW, layout)
                        px(if (forExpanded) clampedX else rawX)
                    }
                    // From the left edge a positive nudge moves right; from the right edge it moves left.
                    Gravity.START -> px(SIDE_MARGIN_DP + config.offsetX)
                    else -> px(SIDE_MARGIN_DP - config.offsetX)
                }
                target.y = px(islandTopDp(config, screen, 0f, layout))
            }
        }
    }

    private companion object {
        const val ATTACH_GRACE_MS = 1_500L
        /** Time to let the visible compact window composite before removing the expanded window. */
        const val HANDOFF_SETTLE_MS = 48L
        /** Extra room around the resting capsule so its glass rim and anti-aliasing never clip. */
        const val COMPACT_WINDOW_PAD_DP = 4f
        /** Extra touch strip below the status bar when running without Accessibility overlay. */
        const val COMPACT_TOUCH_PAD_BOTTOM_DP = 8f
    }
}
