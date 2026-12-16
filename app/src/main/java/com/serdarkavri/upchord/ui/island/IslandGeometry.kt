package com.serdarkavri.upchord.ui.island

import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.ui.Alignment
import com.serdarkavri.upchord.data.settings.IslandConfig
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A capsule around the camera is never thinner than this, whatever the hole measures. */
private const val MIN_COMPACT_DP = 30f

/** Room above and below the camera hole inside the resting capsule. */
private const val HOLE_MARGIN_DP = 4.5f

/**
 * Width over height of the closed capsule: sleek proportions that hug the
 * camera hole without colliding with status-bar pills on the left.
 */
internal const val CAPSULE_RATIO = 3.05f

/** Gap between the open island and the status bar above it. */
internal const val BELOW_STATUS_DP = 6f

/** How far below the top edge the classic capsule sits. */
private const val CLASSIC_TOP_DP = 8f

/** Gap between the classic capsule and the side of the screen it is aligned to. */
internal const val SIDE_MARGIN_DP = 12f

/** Gap between the corner window and the screen's edges. */
internal const val CORNER_MARGIN_DP = 16f

/**
 * What the screen says about the front camera, and the room around it, in dp.
 * A screen without a camera hole has a hole size of 0.
 */
internal data class IslandGeo(
    val holeWidthDp: Float,
    val holeHeightDp: Float,
    val holeCenterXDp: Float,
    val holeCenterYDp: Float,
    val screenWidthDp: Float,
    val navBarDp: Float,
    /** The status bar's height; the open island sits just under it. */
    val statusBarDp: Float = 0f,
) {
    val hasHole: Boolean get() = holeHeightDp > 0f
}

/** The camera layout needs a camera: without one the classic capsule stands in. */
internal fun effectiveLayout(config: IslandConfig, geo: IslandGeo): Int =
    if (config.layout == IslandConfig.LAYOUT_CAMERA && !geo.hasHole) IslandConfig.LAYOUT_CLASSIC else config.layout

/**
 * The capsule's height around the camera: the hole and a little, so the hole sits
 * in its middle without the capsule standing out past it. Never taller than twice
 * the hole's centre, which would push it off the top of the screen.
 */
internal fun cameraCompactDp(geo: IslandGeo, scale: Float): Float {
    if (!geo.hasHole) return MIN_COMPACT_DP * scale
    val natural = max(geo.holeHeightDp + 2f * HOLE_MARGIN_DP, MIN_COMPACT_DP) * scale
    return min(natural, 2f * geo.holeCenterYDp).coerceAtLeast(geo.holeHeightDp)
}

/** Where the top of the island is, from the top of the screen, for the layouts anchored there. */
internal fun islandTopDp(config: IslandConfig, geo: IslandGeo, compactH: Float, layout: Int): Float = when (layout) {
    IslandConfig.LAYOUT_CAMERA -> max(0f, geo.holeCenterYDp - compactH / 2f + config.offsetY)
    IslandConfig.LAYOUT_CLASSIC -> max(0f, CLASSIC_TOP_DP + config.offsetY)
    else -> 0f
}

/**
 * How far the open island moves down from where the closed one sits, so that,
 * open, it hangs just below the status bar instead of covering it. The corner
 * window grows up from the bottom and never moves.
 */
internal fun openDropDp(config: IslandConfig, geo: IslandGeo, compactH: Float, layout: Int): Float =
    if (layout == IslandConfig.LAYOUT_CORNER) {
        0f
    } else {
        max(0f, geo.statusBarDp + BELOW_STATUS_DP - islandTopDp(config, geo, compactH, layout))
    }

/**
 * Horizontal window center offset when closed (`first`) vs. clamped when open
 * (`second`), in dp. Sharing this between the window and Compose lets the
 * capsule stay anchored at its exact resting X when the window widens.
 */
internal fun islandHorizontalOffsets(
    config: IslandConfig,
    geo: IslandGeo,
    expandedW: Float,
    layout: Int,
): Pair<Float, Float> {
    val centered = layout == IslandConfig.LAYOUT_CAMERA ||
        (layout == IslandConfig.LAYOUT_CLASSIC && config.align == 1)
    val rawX = when {
        layout == IslandConfig.LAYOUT_CAMERA -> geo.holeCenterXDp - geo.screenWidthDp / 2f + config.offsetX
        centered -> config.offsetX.toFloat()
        else -> 0f
    }
    val clampedX = if (centered && geo.screenWidthDp > 0f) {
        val maxOffset = max(0f, (geo.screenWidthDp - expandedW) / 2f)
        rawX.coerceIn(-maxOffset, maxOffset)
    } else {
        rawX
    }
    return rawX to clampedX
}

/** The corner of its window the island grows from. */
internal fun anchorOf(layout: Int, align: Int): Alignment = when (layout) {
    IslandConfig.LAYOUT_CORNER -> Alignment.BottomEnd
    IslandConfig.LAYOUT_CLASSIC -> when (align) {
        0 -> Alignment.TopStart
        2 -> Alignment.TopEnd
        else -> Alignment.TopCenter
    }
    else -> Alignment.TopCenter
}

/** Reads the camera hole and the screen's size from [windowManager]. */
internal fun readIslandGeo(context: Context, windowManager: WindowManager): IslandGeo {
    val density = context.resources.displayMetrics.density
    val width: Int
    val height: Int
    var navBar = 0
    var statusBar = 0
    if (Build.VERSION.SDK_INT >= 30) {
        val metrics = windowManager.currentWindowMetrics
        width = metrics.bounds.width()
        height = metrics.bounds.height()
        navBar = runCatching {
            metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        }.getOrDefault(0)
        statusBar = runCatching {
            metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
        }.getOrDefault(0)
    } else {
        width = context.resources.displayMetrics.widthPixels
        height = context.resources.displayMetrics.heightPixels
    }
    if (statusBar <= 0) statusBar = statusBarFromResources(context)
    val hole = topCutout(context, windowManager, width, height)
        ?: return IslandGeo(0f, 0f, width / 2f / density, 0f, width / density, navBar / density, statusBar / density)
    // Some phones report the cut-out as a box running from the top edge down to
    // the camera; the camera itself is the circle at the bottom of that box.
    val diameter = min(hole.width(), hole.height()).toFloat()
    return IslandGeo(
        holeWidthDp = hole.width() / density,
        holeHeightDp = diameter / density,
        holeCenterXDp = hole.exactCenterX() / density,
        holeCenterYDp = (hole.bottom - diameter / 2f) / density,
        screenWidthDp = width / density,
        navBarDp = navBar / density,
        statusBarDp = statusBar / density,
    )
}

/** The status bar's height as the system theme declares it, for when the insets do not say. */
@android.annotation.SuppressLint("DiscouragedApi", "InternalInsetResource")
private fun statusBarFromResources(context: Context): Int {
    val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
    return if (id > 0) context.resources.getDimensionPixelSize(id) else 0
}

/** The camera hole in the top edge, when the phone has one. */
private fun topCutout(context: Context, windowManager: WindowManager, width: Int, height: Int): Rect? {
    if (Build.VERSION.SDK_INT < 30) return null
    val fromWindow = runCatching { windowManager.currentWindowMetrics.windowInsets.displayCutout }.getOrNull()
    val fromDisplay = runCatching {
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.cutout
    }.getOrNull()
    return (fromWindow ?: fromDisplay)?.boundingRects.orEmpty()
        // Near the top edge and narrower than half the screen: not a side notch, not a wide notch bar.
        .filter { it.width() > 0 && it.height() > 0 && it.exactCenterY() < height * 0.12f && it.width() < width * 0.5f }
        .minByOrNull { abs(it.exactCenterX() - width / 2f) }
}
