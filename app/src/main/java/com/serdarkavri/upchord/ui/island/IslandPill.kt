package com.serdarkavri.upchord.ui.island

import android.content.Context
import android.content.Intent
import android.media.MediaRouter2
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.serdarkavri.upchord.MainActivity
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.settings.AppSettings
import com.serdarkavri.upchord.data.settings.IslandConfig
import com.serdarkavri.upchord.playback.PlayerDeepLink
import com.serdarkavri.upchord.widget.MediaWidgetSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/** Line height as a share of the font size, so text blocks can be sized before they are laid out. */
private const val LINE = 1.3f

/** Height of the progress bar's touch row, where the wave swings. */
private const val WAVE_ROW_DP = 20f

/** Time for the overlay window to grow before the island starts to, in milliseconds. */
internal const val WINDOW_SETTLE_MS = 48L

/** How long a tapped-open island stays open without being touched again. */
private const val DEFAULT_OPEN_SEC = 3

/** Gap between the open island and the screen's sides. */
private const val OPEN_SIDE_MARGIN_DP = 13f

/** One part's place inside the island, in dp from its top-left corner. */
internal class Slot(val x: Float, val y: Float, val w: Float, val h: Float)

/** The island's parts, so the layout can tell its children apart. */
private enum class Part { BACKDROP, ART, BARS, PLAY, PREV, NEXT, SHUFFLE, CAPTION, DEVICE, TEXT, PROGRESS }

/**
 * The size and place of everything in the island, closed and open, in dp.
 *
 * Closed it is a capsule in a dynamic island's proportions: the artwork at one
 * end, bars at the other. Open it is a now-playing card laid out as the phone's
 * own media player is: the artwork filling the card behind a scrim, where it is
 * playing at the top, the title under it, a wave for the progress with the
 * times beneath, and four round buttons. The artwork grows from its place in
 * the capsule into the card's background.
 */
internal class IslandMetrics(
    val layout: Int,
    val compactW: Float,
    val compactH: Float,
    val expandedW: Float,
    val expandedH: Float,
    /** How far down the open island moves, to hang below the status bar. */
    val drop: Float,
    val compactRadius: Float,
    val expandedRadius: Float,
    /**
     * The open outline's corner exponent: 2 is a circular corner, higher a
     * continuous (squircle) one that flows into the sides.
     */
    val expandedSmooth: Float,
    val backdrop: Pair<Slot, Slot>,
    val art: Slot,
    val bars: Slot?,
    val play: Pair<Slot, Slot>,
    val prev: Slot,
    val next: Slot,
    val shuffle: Slot,
    /** The title and artist of the closed corner window; the other layouts have none. */
    val caption: Slot?,
    val device: Slot,
    val text: Slot,
    val progress: Slot,
    val playWhenClosed: Boolean,
)

private fun IslandMetrics.slots(part: Part): Pair<Slot, Slot> = when (part) {
    Part.BACKDROP -> backdrop
    Part.ART -> art to art
    Part.BARS -> (bars ?: art).let { it to it }
    Part.PLAY -> play
    Part.PREV -> prev to prev
    Part.NEXT -> next to next
    Part.SHUFFLE -> shuffle to shuffle
    Part.CAPTION -> (caption ?: text) to (caption ?: text)
    Part.DEVICE -> device to device
    Part.TEXT -> text to text
    Part.PROGRESS -> progress to progress
}

/**
 * Works out every size from the settings and the camera.
 *
 * Everything scales together from one size setting, with text and buttons on
 * their own settings on top of it, so the parts stay in proportion.
 */
internal fun islandMetrics(config: IslandConfig, geo: IslandGeo): IslandMetrics {
    val s = config.scale / 100f
    val t = config.textScale / 100f
    val i = config.iconScale / 100f
    val layout = effectiveLayout(config, geo)
    val screenW = if (geo.screenWidthDp > 0f) geo.screenWidthDp else 400f
    val wideAnim = config.barAnimStyle == IslandConfig.BAR_ANIM_IOS_WAVE ||
        config.barAnimStyle == IslandConfig.BAR_ANIM_PULSE_DOTS
    val barsW = (if (wideAnim && layout == IslandConfig.LAYOUT_CAMERA) 22f else 15f) * s
    val barsH = (if (config.barAnimStyle == IslandConfig.BAR_ANIM_ORBIT_RING) 16f else 15f) * s

    val compactH: Float
    val compactW: Float
    val artClosed: Slot
    val barsClosed: Slot?
    val playClosed: Slot?
    val caption: Slot?
    when (layout) {
        IslandConfig.LAYOUT_CAMERA -> {
            compactH = cameraCompactDp(geo, s)
            val art = compactH - 8f
            val sideSpan = max(art, barsW)
            // A sleek capsule in proportion that hugs the camera without crowding status-bar pills.
            compactW = max(compactH * CAPSULE_RATIO, geo.holeWidthDp + 2f * (sideSpan + 10f) + 6f)
            artClosed = Slot(5f, 4f, art, art)
            // Mirrors the artwork at the other end, centered in the right wing.
            barsClosed = Slot(compactW - 7f - barsW, (compactH - barsH) / 2f, barsW, barsH)
            playClosed = null
            caption = null
        }
        IslandConfig.LAYOUT_CORNER -> {
            compactH = 64f * s
            val art = compactH - 16f
            val mini = min(40f * i, compactH - 16f)
            compactW = min(screenW * 0.62f, 232f * s)
            artClosed = Slot(8f, 8f, art, art)
            playClosed = Slot(compactW - 10f - mini, (compactH - mini) / 2f, mini, mini)
            val captionX = 8f + art + 10f
            val captionH = (13f + 11f) * t * LINE + 1f
            caption = Slot(captionX, (compactH - captionH) / 2f, max(0f, playClosed.x - 8f - captionX), captionH)
            barsClosed = null
        }
        else -> {
            // The classic capsule: artwork, bars and a play button, in proportion.
            compactH = 36f * s
            val art = compactH - 8f
            compactW = max(compactH * CAPSULE_RATIO, 4f + art + 12f + barsW + 12f + art + 4f)
            artClosed = Slot(4f, 4f, art, art)
            barsClosed = Slot((compactW - barsW) / 2f, (compactH - barsH) / 2f, barsW, barsH)
            playClosed = Slot(compactW - 4f - art, 4f, art, art)
            caption = null
        }
    }

    val expandedW = max(
        compactW,
        if (layout == IslandConfig.LAYOUT_CORNER) {
            min(screenW - 2f * CORNER_MARGIN_DP, 380f * s)
        } else {
            min(screenW - 2f * OPEN_SIDE_MARGIN_DP, 420f * s)
        },
    )
    // The capsule's round ends reach further in, so its content sits further in.
    val padX = when (config.window) {
        IslandConfig.WINDOW_CAPSULE -> 44f * s
        IslandConfig.WINDOW_OVAL -> 32f * s
        else -> 24f * s
    }
    val innerW = expandedW - 2f * padX
    // Where it plays, with the output button at the end.
    val deviceH = max(24f * i, 13f * t * LINE)
    val device = Slot(padX, 10f * s, innerW, deviceH)
    // The title, with the app's mark before it.
    val titleH = 16f * t * LINE
    val text = Slot(padX, device.y + deviceH + 1f * s, innerW, titleH)
    // The wave, and the times under it.
    val progressH = WAVE_ROW_DP * s + 12f * t * LINE
    val progress = Slot(padX, text.y + titleH + 5f * s, innerW, progressH)
    // Four round buttons, centred.
    val button = 42f * i
    val gap = 18f * i
    val controlsY = progress.y + progressH + 2f * s
    val rowX = (expandedW - (4f * button + 3f * gap)) / 2f
    fun buttonAt(n: Int) = Slot(rowX + n * (button + gap), controlsY, button, button)
    val expandedH = controlsY + button + 13f * s

    return IslandMetrics(
        layout = layout,
        compactW = compactW,
        compactH = compactH,
        expandedW = expandedW,
        expandedH = expandedH,
        drop = openDropDp(config, geo, compactH, layout),
        compactRadius = compactH / 2f * (config.capsule / 100f),
        expandedRadius = when (config.window) {
            IslandConfig.WINDOW_ROUNDED -> config.radius.toFloat()
            IslandConfig.WINDOW_SQUIRCLE -> 46f * s
            // Corners that take up most of each side, so the sides read as a curve.
            IslandConfig.WINDOW_OVAL -> expandedH * 0.45f
            // Clamped to half the height as it is drawn: round ends.
            else -> OPEN_CAPSULE_RADIUS
        },
        expandedSmooth = when (config.window) {
            IslandConfig.WINDOW_SQUIRCLE -> 4f
            IslandConfig.WINDOW_OVAL -> 2.6f
            else -> 2f
        },
        backdrop = artClosed to Slot(0f, 0f, expandedW, expandedH),
        art = artClosed,
        bars = barsClosed,
        play = (playClosed ?: buttonAt(2)) to buttonAt(2),
        prev = buttonAt(1),
        next = buttonAt(3),
        shuffle = buttonAt(0),
        caption = caption,
        device = device,
        text = text,
        progress = progress,
        playWhenClosed = playClosed != null,
    )
}

private fun mix(a: Float, b: Float, f: Float): Float = a + (b - a) * f

/** 0 until [f] reaches [start], 1 from [end] on, and a straight line between. */
private fun fade(f: Float, start: Float, end: Float = 1f): Float = ((f - start) / (end - start)).coerceIn(0f, 1f)

/**
 * Scales a part from its closed size to its open one, and fades it. Done in the
 * draw phase, from [open], so a frame of the animation does not recompose
 * anything; the part itself is always laid out at its open size.
 */
private fun Modifier.morph(
    open: State<Float>,
    slots: Pair<Slot, Slot>,
    rise: Boolean = false,
    alpha: (Float) -> Float = { 1f },
): Modifier = graphicsLayer {
    val f = open.value
    val (from, to) = slots
    scaleX = if (to.w > 0f) mix(from.w / to.w, 1f, f).coerceAtLeast(0.01f) else 1f
    scaleY = if (to.h > 0f) mix(from.h / to.h, 1f, f).coerceAtLeast(0.01f) else 1f
    transformOrigin = TransformOrigin(0f, 0f)
    val shown = alpha(f).coerceIn(0f, 1f)
    this.alpha = shown
    if (rise) translationY = (1f - shown) * 8.dp.toPx()
}

/**
 * The island's outline: the closed capsule, opening into the chosen window
 * shape. Corner size and corner exponent both follow the opening, so a
 * squircle or oval window grows out of the capsule without a jump.
 */
private class MorphShape(private val open: State<Float>, private val metrics: IslandMetrics) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val f = open.value.coerceIn(0f, 1f)
        val radius = mix(metrics.compactRadius, metrics.expandedRadius, f) * density.density
        val r = radius.coerceIn(0f, min(size.width, size.height) / 2f)
        val n = mix(2f, metrics.expandedSmooth, f)
        if (n <= 2.01f) return Outline.Rounded(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r, r)))
        return Outline.Generic(smoothRect(size.width, size.height, r, n))
    }
}

/**
 * A rectangle whose corners are superellipse quarters of radius [r] and
 * exponent [n]: n = 2 is a circular corner, larger values the continuous
 * corner that eases into the straight side instead of meeting it at a seam.
 */
internal fun smoothRect(w: Float, h: Float, r: Float, n: Float): Path {
    val path = Path()
    val e = 2f / n
    fun corner(cx: Float, cy: Float, startDeg: Float, first: Boolean) {
        for (i in 0..CORNER_STEPS) {
            val a = Math.toRadians((startDeg + 90f * i / CORNER_STEPS).toDouble())
            val c = cos(a).toFloat()
            val sn = sin(a).toFloat()
            val x = cx + r * sign(c) * abs(c).pow(e)
            val y = cy + r * sign(sn) * abs(sn).pow(e)
            if (first && i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
    }
    corner(r, r, 180f, first = true)
    corner(w - r, r, 270f, first = false)
    corner(w - r, h - r, 0f, first = false)
    corner(r, h - r, 90f, first = false)
    path.close()
    return path
}

private const val CORNER_STEPS = 14

/** Larger than any island is tall: drawn, it is clamped to half the height, which makes round ends. */
private const val OPEN_CAPSULE_RADIUS = 10_000f

/**
 * The island, closed or open.
 *
 * Width, height, corner radius, the drop below the status bar and the place and
 * size of every part follow one spring, so they arrive together and the capsule
 * morphs instead of stretching in steps. Tapping opens or closes it, holding it
 * opens the player in the app.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun IslandPill(
    track: MediaWidgetSnapshot,
    config: IslandConfig,
    metrics: IslandMetrics,
    expanded: Boolean,
    controls: IslandControls,
    onToggle: () -> Unit,
    onLongPress: () -> Unit,
    onInteract: () -> Unit,
    collapsedShiftX: Float = 0f,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val k = config.speed / 100f
    // Style sets how lively the spring is; the speed setting sets how stiff.
    val damping = when (config.style) {
        IslandConfig.STYLE_EXPRESSIVE -> 0.62f
        IslandConfig.STYLE_GLASS -> 0.72f
        IslandConfig.STYLE_PLAIN -> 0.95f
        else -> 0.82f
    }
    val plain = config.style == IslandConfig.STYLE_PLAIN
    val open = animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(dampingRatio = damping, stiffness = 520f * k),
        label = "island",
    )
    // The artwork's colour paints the wave whatever the island's own colours are.
    val artColor = rememberArtColor(track.artworkUrl, enabled = true)
    val colors = islandColors(config, artColor.takeIf { config.colorMode == IslandConfig.COLOR_ALBUM }, context)
    // Plain has no colour of its own: its line is the text's.
    val wave = if (config.style == IslandConfig.STYLE_PLAIN) colors.content else artColor?.let(::vivid) ?: colors.accent
    val shape = remember(metrics) { MorphShape(open, metrics) }
    val t = config.textScale / 100f
    fun sp(dp: Float): TextUnit = with(density) { dp.dp.toSp() }

    // The buttons answer only once the island has settled where it is going.
    // While it opens or closes they sweep across the card — the play button
    // from its closed corner through the middle — and a second tap meant to
    // close the island landed on whichever passed under the finger: tapping
    // to close it started or stopped the music.
    var armed by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) {
        armed = false
        delay(ARM_MS)
        armed = true
    }
    val live = expanded && armed

    // Drawn from the player itself; the snapshot only when the player is not reachable.
    val livePlaying by controls.playing.collectAsState()
    val playing = livePlaying ?: track.isPlaying
    var shuffle by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(expanded) {
        while (expanded) {
            shuffle = controls.shuffleOn()
            delay(1_000L)
        }
    }

    Layout(
        modifier = Modifier
            // The spring's overshoot, as a slight swell of the whole card from
            // its top centre, inside the room the window leaves for it.
            .graphicsLayer {
                val over = open.value - 1f
                val swell = 1f + (over * OVERSHOOT_SCALE).coerceIn(0f, MAX_SWELL)
                scaleX = swell
                scaleY = swell
                translationX = mix(collapsedShiftX, 0f, open.value.coerceIn(0f, 1f)).dp.toPx()
                transformOrigin = TransformOrigin(0.5f, 0f)
            }
            // Open, the island hangs below the status bar: it moves down as it grows.
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val drop = (metrics.drop * open.value.coerceAtLeast(0f)).dp.roundToPx()
                layout(placeable.width, placeable.height + drop) { placeable.place(0, drop) }
            }
            .clip(shape)
            .background(colors.fill)
            .then(colors.sheen?.let { Modifier.background(it) } ?: Modifier)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onToggle,
                onLongClick = onLongPress,
            )
            // The rim last, so it is drawn over the artwork too.
            .then(colors.rim?.let { Modifier.border(BorderStroke(1.dp, it), shape) } ?: Modifier),
        content = {
            // Laid out at the card's own size on every frame and only faded:
            // scaled from the artwork's slot it stretched, and left a strip of
            // bare card beside it while the outline caught up.
            val showIslandArt by com.serdarkavri.upchord.data.settings.AppSettings.dynamicIslandShowArt.collectAsState()
            Box(Modifier.layoutId(Part.BACKDROP).graphicsLayer { alpha = fade(open.value, 0.1f, 0.6f) }) {
                if (!plain && showIslandArt) IslandBackdrop(track.artworkUrl, colors.scrim)
            }
            Box(Modifier.layoutId(Part.ART).morph(open, metrics.art to metrics.art) { f -> 1f - fade(f, 0.05f, 0.45f) }) {
                if (showIslandArt) {
                    IslandArt(
                        url = track.artworkUrl,
                        shapeKind = config.artShape,
                        spinning = config.style == IslandConfig.STYLE_EXPRESSIVE &&
                            playing &&
                            config.artShape >= IslandConfig.SHAPE_COOKIE,
                    )
                }
            }
            Box(
                Modifier.layoutId(Part.BARS).morph(open, metrics.slots(Part.BARS)) { f ->
                    if (metrics.bars == null) 0f else 1f - fade(f, 0f, 0.4f)
                },
            ) {
                EqualizerBars(playing, colors.bars, config.barAnimStyle)
            }
            Box(
                Modifier.layoutId(Part.DEVICE).morph(open, metrics.device to metrics.device, rise = true) { f -> fade(f, 0.62f, 0.96f) },
            ) {
                DeviceRow(colors.content, t, enabled = live, onClick = {
                    onInteract()
                    showOutputSwitcher(context)
                })
            }
            Box(Modifier.layoutId(Part.TEXT).morph(open, metrics.text to metrics.text, rise = true) { f -> fade(f, 0.62f, 0.96f) }) {
                TitleRow(track, colors, t, expanded)
            }
            Box(Modifier.layoutId(Part.PROGRESS).morph(open, metrics.progress to metrics.progress) { f -> fade(f, 0.65f, 0.98f) }) {
                IslandProgress(
                    controls,
                    track,
                    expanded,
                    colors,
                    wave,
                    t,
                    onInteract,
                    interactive = live,
                    playing = playing,
                    flat = plain,
                )
            }
            Box(Modifier.layoutId(Part.SHUFFLE).morph(open, metrics.shuffle to metrics.shuffle) { f -> fade(f, 0.74f, 0.98f) }) {
                IslandButton(
                    icon = Icons.Rounded.Shuffle,
                    label = stringResource(R.string.shuffle),
                    enabled = live,
                    active = true,
                    tint = if (shuffle == true) wave else colors.content.copy(alpha = 0.6f),
                    container = colors.content.copy(alpha = if (shuffle == true) 0.22f else 0.12f),
                ) {
                    onInteract()
                    controls.toggleShuffle()
                    shuffle = shuffle?.not()
                }
            }
            Box(Modifier.layoutId(Part.PREV).morph(open, metrics.prev to metrics.prev) { f -> fade(f, 0.74f, 0.98f) }) {
                IslandButton(
                    icon = Icons.Rounded.SkipPrevious,
                    label = stringResource(R.string.island_previous),
                    enabled = live,
                    active = track.hasPrevious,
                    tint = colors.content,
                    container = colors.content.copy(alpha = 0.12f),
                ) {
                    onInteract()
                    controls.previous()
                }
            }
            Box(
                Modifier.layoutId(Part.PLAY).morph(open, metrics.play) { f ->
                    if (metrics.playWhenClosed) 1f else fade(f, 0.74f, 0.98f)
                },
            ) {
                PlayButton(
                    playing = playing,
                    open = open,
                    colors = colors,
                    enabled = live || (!expanded && armed && metrics.playWhenClosed),
                ) {
                    onInteract()
                    // What the button shows is what it does.
                    if (playing) controls.pause() else controls.play()
                }
            }
            Box(Modifier.layoutId(Part.NEXT).morph(open, metrics.next to metrics.next) { f -> fade(f, 0.74f, 0.98f) }) {
                IslandButton(
                    icon = Icons.Rounded.SkipNext,
                    label = stringResource(R.string.island_next_track),
                    enabled = live,
                    active = track.hasNext,
                    tint = colors.content,
                    container = colors.content.copy(alpha = 0.12f),
                ) {
                    onInteract()
                    controls.next()
                }
            }
            metrics.caption?.let { caption ->
                Box(Modifier.layoutId(Part.CAPTION).morph(open, caption to caption) { f -> 1f - fade(f, 0f, 0.5f) }) {
                    androidx.compose.foundation.layout.Column {
                        Text(
                            text = track.title,
                            color = colors.content,
                            fontSize = sp(13f * t),
                            lineHeight = sp(13f * t * LINE),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = track.artist,
                            color = colors.secondary,
                            fontSize = sp(11f * t),
                            lineHeight = sp(11f * t * LINE),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
    ) { measurables, _ ->
        // Read here, in layout, so a frame of the spring only moves things.
        // The size stops at its ends; the spring's overshoot is the whole
        // card's scale (see above). Past them, parts laid out for the open
        // card were pushed out past its edge and clipped.
        val f = open.value.coerceIn(0f, 1f)
        val widthDp = mix(metrics.compactW, metrics.expandedW, f)
        val heightDp = mix(metrics.compactH, metrics.expandedH, f)
        val width = widthDp.dp.roundToPx()
        val height = heightDp.dp.roundToPx()
        // Both sets of positions are kept centred in the card as it grows:
        // the card grows from its middle, and parts held to its left edge
        // slid sideways under the outline and were cut off on the right.
        val closedShift = (widthDp - metrics.compactW) / 2f
        val openShift = (widthDp - metrics.expandedW) / 2f
        // Bottom controls ride with the growing bottom edge so they are never sliced in half.
        val openShiftY = heightDp - metrics.expandedH
        val placed = measurables.map { measurable ->
            val part = measurable.layoutId as Part
            val slots = metrics.slots(part)
            val to = slots.second
            val placeable = if (part == Part.BACKDROP) {
                measurable.measure(Constraints.fixed(width, height))
            } else {
                measurable.measure(
                    Constraints.fixed(to.w.dp.roundToPx().coerceAtLeast(0), to.h.dp.roundToPx().coerceAtLeast(0)),
                )
            }
            Triple(placeable, slots, part)
        }
        layout(width, height) {
            placed.forEach { (placeable, slots, part) ->
                if (part == Part.BACKDROP) {
                    placeable.place(0, 0)
                } else {
                    val (from, to) = slots
                    val bottomAnchored = part == Part.PROGRESS ||
                        part == Part.SHUFFLE ||
                        part == Part.PREV ||
                        part == Part.NEXT ||
                        (part == Part.PLAY && !metrics.playWhenClosed)
                    val yDp = if (bottomAnchored) to.y + openShiftY else mix(from.y, to.y, f)
                    placeable.place(
                        mix(from.x + closedShift, to.x + openShift, f).dp.roundToPx(),
                        yDp.dp.roundToPx(),
                    )
                }
            }
        }
    }
}

/**
 * The island as the overlay window shows it: it opens on a tap, closes by itself
 * after a while without a touch, and keeps its window steady while it moves.
 *
 * The window is made big enough for the open island the moment it starts
 * opening and shrinks back once it has closed. A window that followed the
 * animation would be re-laid-out by the system on every frame, which is what
 * made the first versions flicker.
 */
@Composable
internal fun OverlayIsland(
    track: MediaWidgetSnapshot,
    geo: IslandGeo,
    belowStatusBar: Boolean = false,
    onWindowExpandedChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val config = rememberIslandConfig()
    val metrics = remember(config, geo) { islandMetrics(config, geo) }
    val (rawX, clampedX) = remember(config, geo, metrics) {
        islandHorizontalOffsets(config, geo, metrics.expandedW, metrics.layout)
    }
    var expanded by remember { mutableStateOf(false) }
    var windowBig by remember { mutableStateOf(false) }
    var touches by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val k = config.speed / 100f
    LaunchedEffect(windowBig) {
        onWindowExpandedChange(windowBig)
    }
    fun open() {
        if (expanded) return
        scope.launch {
            // The window grows first and the island a few frames later, so the
            // first frames of the opening are not cut off by a window that has
            // not caught up yet.
            windowBig = true
            delay(WINDOW_SETTLE_MS)
            expanded = true
        }
    }
    val appForeground by DynamicIsland.inForeground.collectAsState()
    LaunchedEffect(track.mediaId) {
        if (config.autoExpand && track.hasTrack && !appForeground) open()
    }
    LaunchedEffect(expanded, touches) {
        if (expanded) {
            delay(config.autoCollapseSec.coerceIn(1, 10) * 1_000L)
            expanded = false
        } else {
            delay((700f / k).toLong())
            windowBig = false
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (!expanded && belowStatusBar) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {
                            touches++
                            open()
                        },
                    )
                } else {
                    Modifier
                },
            ),
        contentAlignment = anchorOf(metrics.layout, config.align),
    ) {
        IslandPill(
            track = track,
            config = config,
            metrics = metrics,
            expanded = expanded,
            controls = IslandPlayer,
            onToggle = {
                touches++
                if (expanded) {
                    expanded = false
                } else {
                    open()
                }
            },
            onLongPress = { openPlayer(context) },
            onInteract = { touches++ },
            collapsedShiftX = if (windowBig) rawX - clampedX else 0f,
        )
    }
}

/**
 * Resting compact capsule inside its dedicated fixed-size compact window.
 * Because this window never resizes when the island opens or closes, Android's
 * WindowManager/SurfaceFlinger can never flash it at the left edge during a shrink.
 */
@Composable
internal fun OverlayIslandCompact(
    track: MediaWidgetSnapshot,
    geo: IslandGeo,
    belowStatusBar: Boolean = false,
    onRequestExpand: () -> Unit,
) {
    val context = LocalContext.current
    val config = rememberIslandConfig()
    val metrics = remember(config, geo) { islandMetrics(config, geo) }
    val appForeground by DynamicIsland.inForeground.collectAsState()
    LaunchedEffect(track.mediaId) {
        if (config.autoExpand && track.hasTrack && !appForeground) onRequestExpand()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (belowStatusBar) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onRequestExpand,
                    )
                } else {
                    Modifier
                },
            ),
        contentAlignment = anchorOf(metrics.layout, config.align),
    ) {
        IslandPill(
            track = track,
            config = config,
            metrics = metrics,
            expanded = false,
            controls = IslandPlayer,
            onToggle = onRequestExpand,
            onLongPress = { openPlayer(context) },
            onInteract = {},
            collapsedShiftX = 0f,
        )
    }
}

/**
 * Expanding/collapsing island inside its dedicated fixed-size expanded window.
 * Starts at `open = 0f` pixel-aligned over the compact window, notifies [onSurfaceReady]
 * so the compact window can hide, animates open, and after collapsing back to `0f`
 * invokes [onCollapseSettled] so the compact window reappears seamlessly underneath.
 */
@Composable
internal fun OverlayIslandExpanded(
    track: MediaWidgetSnapshot,
    geo: IslandGeo,
    onSurfaceReady: () -> Unit,
    onCollapseSettled: () -> Unit,
) {
    val context = LocalContext.current
    val config = rememberIslandConfig()
    val metrics = remember(config, geo) { islandMetrics(config, geo) }
    val (rawX, clampedX) = remember(config, geo, metrics) {
        islandHorizontalOffsets(config, geo, metrics.expandedW, metrics.layout)
    }
    var expanded by remember { mutableStateOf(false) }
    var everOpened by remember { mutableStateOf(false) }
    var touches by remember { mutableIntStateOf(0) }
    val k = config.speed / 100f

    LaunchedEffect(Unit) {
        delay(WINDOW_SETTLE_MS)
        onSurfaceReady()
        everOpened = true
        expanded = true
    }

    LaunchedEffect(expanded, touches, everOpened) {
        if (!everOpened) return@LaunchedEffect
        if (expanded) {
            delay(config.autoCollapseSec.coerceIn(1, 10) * 1_000L)
            expanded = false
        } else {
            delay((700f / k).toLong())
            onCollapseSettled()
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = anchorOf(metrics.layout, config.align),
    ) {
        IslandPill(
            track = track,
            config = config,
            metrics = metrics,
            expanded = expanded,
            controls = IslandPlayer,
            onToggle = {
                touches++
                expanded = !expanded
            },
            onLongPress = { openPlayer(context) },
            onInteract = { touches++ },
            collapsedShiftX = rawX - clampedX,
        )
    }
}

/** The overlay window's size while the island is open, with room for the spring's overshoot. */
internal fun islandWindowWidth(metrics: IslandMetrics): Float = metrics.expandedW + 24f

internal fun islandWindowHeight(metrics: IslandMetrics): Float = metrics.expandedH + metrics.drop + 16f

/** The island settings as they stand, recomposing whatever reads them when one changes. */
@Composable
internal fun rememberIslandConfig(): IslandConfig {
    val mode by AppSettings.dynamicIslandMode.collectAsState()
    val layout by AppSettings.dynamicIslandLayout.collectAsState()
    val align by AppSettings.dynamicIslandAlign.collectAsState()
    val offsetY by AppSettings.dynamicIslandOffset.collectAsState()
    val offsetX by AppSettings.dynamicIslandOffsetX.collectAsState()
    val style by AppSettings.dynamicIslandStyle.collectAsState()
    val colorMode by AppSettings.dynamicIslandColorMode.collectAsState()
    val color by AppSettings.dynamicIslandColor.collectAsState()
    val artShape by AppSettings.dynamicIslandArtShape.collectAsState()
    val scale by AppSettings.dynamicIslandScale.collectAsState()
    val textScale by AppSettings.dynamicIslandTextScale.collectAsState()
    val iconScale by AppSettings.dynamicIslandIconScale.collectAsState()
    val speed by AppSettings.dynamicIslandSpeed.collectAsState()
    val capsule by AppSettings.dynamicIslandCapsule.collectAsState()
    val radius by AppSettings.dynamicIslandRadius.collectAsState()
    val autoExpand by AppSettings.dynamicIslandAutoExpand.collectAsState()
    val autoCollapseSec by AppSettings.dynamicIslandAutoCollapseSec.collectAsState()
    val window by AppSettings.dynamicIslandWindow.collectAsState()
    val barAnimStyle by AppSettings.dynamicIslandBarAnim.collectAsState()
    return IslandConfig(
        mode = mode,
        layout = layout,
        align = align,
        offsetY = offsetY,
        offsetX = offsetX,
        style = style,
        colorMode = colorMode,
        color = color,
        artShape = artShape,
        scale = scale,
        textScale = textScale,
        iconScale = iconScale,
        speed = speed,
        capsule = capsule,
        radius = radius,
        autoExpand = autoExpand,
        autoCollapseSec = autoCollapseSec,
        window = window,
        barAnimStyle = barAnimStyle,
    )
}

/** Brings the app forward on its player, as the widget's artwork does. */
internal fun openPlayer(context: Context) {
    val intent = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(PlayerDeepLink.EXTRA_OPEN_PLAYER, true)
    runCatching { context.startActivity(intent) }
}

/**
 * The system's picker for where the music plays (this phone, headphones, a
 * speaker), as the media player in the notification shade opens it. Before
 * Android 14 there is no public way in, so the app's player opens instead.
 */
private fun showOutputSwitcher(context: Context) {
    val shown = Build.VERSION.SDK_INT >= 34 &&
        runCatching { MediaRouter2.getInstance(context).showSystemOutputSwitcher() }.getOrDefault(false)
    if (!shown) openPlayer(context)
}

private val ArtPlaceholder = ColorPainter(Color(0x33FFFFFF))

/**
 * The artwork. Until the next track's artwork has loaded the last one stays up,
 * so a skip never leaves an empty frame. In Expressive+ a scalloped or flower
 * frame turns slowly while music plays.
 */
@Composable
private fun IslandArt(url: String?, shapeKind: Int, spinning: Boolean) {
    val frame = remember(shapeKind) { artShape(shapeKind) }
    var last by remember { mutableStateOf<Painter?>(null) }
    val angle: State<Float>? = if (spinning) {
        rememberInfiniteTransition(label = "turn").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(14_000, easing = LinearEasing), RepeatMode.Restart),
            label = "angle",
        )
    } else {
        null
    }
    AsyncImage(
        model = url,
        contentDescription = null,
        placeholder = last ?: ArtPlaceholder,
        error = last ?: ArtPlaceholder,
        fallback = ArtPlaceholder,
        onSuccess = { last = it.painter },
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { rotationZ = angle?.value ?: 0f }
            .clip(frame)
            .background(Color.White.copy(alpha = 0.12f)),
    )
}

/** The open island's background: the artwork, filling the card, under a scrim that keeps the text readable. */
@Composable
private fun IslandBackdrop(url: String?, scrim: Color) {
    var last by remember { mutableStateOf<Painter?>(null) }
    Box(Modifier.fillMaxSize()) {
        AsyncImage(
            model = url,
            contentDescription = null,
            placeholder = last,
            error = last,
            onSuccess = { last = it.painter },
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // Crop out baked-in 16:9 YouTube thumbnail sidebars so artwork fills edge-to-edge.
                    scaleX = 1.24f
                    scaleY = 1.24f
                },
        )
        Spacer(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(scrim.copy(alpha = scrim.alpha * 0.9f), scrim, scrim.copy(alpha = min(1f, scrim.alpha * 1.25f))),
                    ),
                ),
        )
    }
}

/** "This phone" and the button that picks where the music plays. */
@Composable
private fun DeviceRow(color: Color, textScale: Float, enabled: Boolean, onClick: () -> Unit) {
    val density = LocalDensity.current
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.drive_this_phone),
            color = color.copy(alpha = 0.92f),
            fontSize = with(density) { (13f * textScale).dp.toSp() },
            lineHeight = with(density) { (13f * textScale * LINE).dp.toSp() },
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier
                .fillMaxHeight()
                .aspectRatioSquare()
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = stringResource(R.string.pipeline_output_device),
                tint = color,
                modifier = Modifier.fillMaxSize(0.82f),
            )
        }
    }
}

private fun Modifier.aspectRatioSquare(): Modifier = layout { measurable, constraints ->
    val side = constraints.maxHeight
    val placeable = measurable.measure(Constraints.fixed(side, side))
    layout(side, side) { placeable.place(0, 0) }
}

/** The app's mark, then the title and the artist on one line, as the phone's media player shows them. */
@Composable
private fun TitleRow(track: MediaWidgetSnapshot, colors: IslandColors, textScale: Float, expanded: Boolean) {
    val density = LocalDensity.current
    val size = with(density) { (16f * textScale).dp.toSp() }
    val line = with(density) { (16f * textScale * LINE).dp.toSp() }
    val text = buildAnnotatedString {
        append(track.title)
        if (track.artist.isNotBlank()) {
            withStyle(SpanStyle(color = colors.secondary, fontWeight = FontWeight.Medium)) {
                append(" - ")
                append(track.artist)
            }
        }
    }
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painter = painterResource(R.drawable.ic_notification_logo),
            contentDescription = null,
            tint = colors.content,
            modifier = Modifier.size((15f * textScale).dp),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = text,
            color = colors.content,
            fontSize = size,
            lineHeight = line,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .then(if (expanded) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier),
        )
    }
}

/** The frame the artwork is cut to. */
internal fun artShape(kind: Int): Shape = when (kind) {
    IslandConfig.SHAPE_ROUNDED -> RoundedCornerShape(percent = 24)
    IslandConfig.SHAPE_SQUIRCLE -> SquircleShape
    IslandConfig.SHAPE_COOKIE -> CookieShape
    IslandConfig.SHAPE_FLOWER -> FlowerShape
    else -> CircleShape
}

/** A circle with scalloped edges. */
private class ScallopShape(private val lobes: Int, private val depth: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = Path()
        val cx = size.width / 2f
        val cy = size.height / 2f
        val radius = min(cx, cy) / (1f + depth)
        val steps = 144
        for (n in 0..steps) {
            val angle = 2.0 * PI * n / steps
            val r = radius * (1f + depth * cos(lobes * angle).toFloat())
            val x = cx + (r * cos(angle)).toFloat()
            val y = cy + (r * sin(angle)).toFloat()
            if (n == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }
}

private val CookieShape: Shape = ScallopShape(lobes = 9, depth = 0.07f)
private val FlowerShape: Shape = ScallopShape(lobes = 6, depth = 0.16f)

/** A superellipse: flatter sides than a circle, softer corners than a square. */
private object SquircleShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = Path()
        val a = size.width / 2f
        val b = size.height / 2f
        val steps = 120
        for (n in 0..steps) {
            val angle = 2.0 * PI * n / steps
            val c = cos(angle)
            val s = sin(angle)
            val x = a + a * (sign(c) * abs(c).pow(0.5)).toFloat()
            val y = b + b * (sign(s) * abs(s).pow(0.5)).toFloat()
            if (n == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }
}

/**
 * Play and pause. Closed, in the capsules that show it, it is the accent-filled
 * button at the end; open it is one of the four round buttons, the same as the
 * others. The colours follow the opening.
 */
@Composable
private fun PlayButton(
    playing: Boolean,
    open: State<Float>,
    colors: IslandColors,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val f = fade(open.value, 0.2f, 0.8f)
    val container = lerp(colors.accent, colors.content.copy(alpha = 0.12f), f)
    val tint = lerp(colors.onAccent, colors.content, f)
    Box(
        Modifier
            .fillMaxSize()
            .clip(CircleShape)
            .drawBehind { drawCircle(container) }
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = stringResource(if (playing) R.string.island_pause else R.string.island_play),
            tint = tint,
            modifier = Modifier.fillMaxSize(0.58f),
        )
    }
}

@Composable
private fun IslandButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    active: Boolean,
    tint: Color,
    container: Color,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .clip(CircleShape)
            .background(container)
            .clickable(enabled = enabled && active, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint.copy(alpha = if (active) tint.alpha else 0.35f),
            modifier = Modifier.fillMaxSize(0.52f),
        )
    }
}

/** Side micro-animation on the closed capsule (iOS 6-bar wave, classic 3-bar, pulse dots, or orbit ring). */
@Composable
private fun EqualizerBars(playing: Boolean, color: Color, animStyle: Int = IslandConfig.BAR_ANIM_IOS_WAVE) {
    val liveSpectrum by com.serdarkavri.upchord.data.settings.AppSettings.rustLiveSpectrum.collectAsState()
    val liveBars3 by com.serdarkavri.upchord.playback.audio.RustSpectrumFeed.islandBars3.collectAsState()
    val liveBands16 by com.serdarkavri.upchord.playback.audio.RustSpectrumFeed.bands.collectAsState()
    val bassPulse by com.serdarkavri.upchord.playback.audio.RustSpectrumFeed.bassPulse.collectAsState()

    val transition = if (playing) rememberInfiniteTransition(label = "island-anim") else null
    val wavePhase = transition?.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(1_350, easing = LinearEasing), RepeatMode.Restart),
        label = "wave-phase",
    )
    val classicLevels: List<State<Float>>? = if (playing && !liveSpectrum && animStyle == IslandConfig.BAR_ANIM_CLASSIC_3) {
        listOf(380, 520, 440).map { period ->
            transition!!.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(period, easing = LinearEasing), RepeatMode.Reverse),
                label = "bar",
            )
        }
    } else {
        null
    }

    Spacer(
        Modifier
            .fillMaxSize()
            .drawBehind {
                when (animStyle) {
                    IslandConfig.BAR_ANIM_CLASSIC_3 -> {
                        val barWidth = size.width * 3f / 13f
                        val gap = (size.width - 3f * barWidth) / 2f
                        for (index in 0 until 3) {
                            val level = when {
                                playing && liveSpectrum -> liveBars3.getOrElse(index) { 0.25f }
                                else -> classicLevels?.get(index)?.value ?: 0.25f
                            }
                            val barHeight = size.height * level
                            drawRoundRect(
                                color = color,
                                topLeft = Offset(index * (barWidth + gap), size.height - barHeight),
                                size = Size(barWidth, barHeight),
                                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                            )
                        }
                    }

                    IslandConfig.BAR_ANIM_PULSE_DOTS -> {
                        val count = 4
                        val step = size.width / count
                        val maxR = min(step * 0.34f, size.height * 0.28f)
                        val cy = size.height / 2f
                        val phase = wavePhase?.value ?: 0f
                        for (i in 0 until count) {
                            val energy = when {
                                playing && liveSpectrum -> {
                                    val idx = (i * 4).coerceAtMost(liveBands16.lastIndex)
                                    (0.35f + liveBands16.getOrElse(idx) { 0f } * 0.65f).coerceIn(0.35f, 1f)
                                }
                                playing -> {
                                    (0.45f + 0.55f * (0.5f + 0.5f * sin(phase + i * 1.15f))).coerceIn(0.35f, 1f)
                                }
                                else -> 0.42f
                            }
                            val r = maxR * energy
                            val yOffset = if (playing) sin(phase + i * 1.15f) * (size.height * 0.14f) else 0f
                            drawCircle(
                                color = color.copy(alpha = 0.55f + 0.45f * energy),
                                radius = r,
                                center = Offset(step * (i + 0.5f), cy + yOffset),
                            )
                        }
                    }

                    IslandConfig.BAR_ANIM_ORBIT_RING -> {
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val pulse = if (playing && liveSpectrum) bassPulse else 0f
                        val radius = min(cx, cy) * (0.76f + 0.12f * pulse)
                        val strokeW = max(1.6f, radius * 0.24f)
                        val sweepDeg = 72f
                        val baseDeg = if (playing) ((wavePhase?.value ?: 0f) * (180f / PI.toFloat())) else 0f
                        val arcSize = Size(radius * 2f, radius * 2f)
                        val topLeft = Offset(cx - radius, cy - radius)
                        for (seg in 0 until 3) {
                            drawArc(
                                color = color.copy(alpha = if (playing) 0.92f else 0.52f),
                                startAngle = baseDeg + seg * 120f,
                                sweepAngle = sweepDeg,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round),
                            )
                        }
                        val coreR = radius * (if (playing) 0.28f + 0.12f * abs(sin(wavePhase?.value ?: 0f)) else 0.22f)
                        drawCircle(color = color, radius = coreR, center = Offset(cx, cy))
                    }

                    else -> {
                        // iOS-style centered 6-bar waveform (•|‖|••)
                        val count = 6
                        val barWidth = (size.width * 0.115f).coerceAtLeast(1.8f)
                        val gap = (size.width - count * barWidth) / (count - 1)
                        val cy = size.height / 2f
                        val phase = wavePhase?.value ?: 0f
                        // Natural bell-shaped envelope so inner bars rise taller and outer bars stay compact like iOS.
                        val envelope = floatArrayOf(0.44f, 0.78f, 1.0f, 0.86f, 0.56f, 0.36f)
                        val resting = floatArrayOf(0.24f, 0.42f, 0.62f, 0.34f, 0.22f, 0.20f)
                        for (index in 0 until count) {
                            val level = when {
                                playing && liveSpectrum -> {
                                    val b0 = liveBands16.getOrElse(index * 2) { 0f }
                                    val b1 = liveBands16.getOrElse((index * 2 + 1).coerceAtMost(liveBands16.lastIndex)) { 0f }
                                    val raw = ((b0 + b1) * 0.5f).coerceIn(0f, 1f)
                                    (0.18f + raw * 0.82f * envelope[index]).coerceIn(0.18f, 1f)
                                }
                                playing -> {
                                    val wave1 = 0.5f + 0.5f * sin(phase * 1.4f + index * 0.95f)
                                    val wave2 = 0.5f + 0.5f * cos(phase * 2.1f - index * 0.65f)
                                    val combined = (wave1 * 0.65f + wave2 * 0.35f)
                                    (0.20f + combined * 0.80f * envelope[index]).coerceIn(0.20f, 1f)
                                }
                                else -> resting[index]
                            }
                            val barHeight = max(barWidth, size.height * level)
                            drawRoundRect(
                                color = color.copy(alpha = if (playing) 0.94f else 0.72f),
                                topLeft = Offset(index * (barWidth + gap), cy - barHeight / 2f),
                                size = Size(barWidth, barHeight),
                                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                            )
                        }
                    }
                }
            },
    )
}

/**
 * Where the track is: a wave up to the thumb, which swings while music plays
 * and lies flat when it does not, and a plain line after it. Tap or drag to
 * seek. The time played is under its start, the track's length under its end.
 */
@Composable
private fun IslandProgress(
    controls: IslandControls,
    track: MediaWidgetSnapshot,
    expanded: Boolean,
    colors: IslandColors,
    wave: Color,
    textScale: Float,
    onInteract: () -> Unit,
    interactive: Boolean = expanded,
    playing: Boolean = track.isPlaying,
    /** Plain: a still line rather than a wave. */
    flat: Boolean = false,
) {
    val density = LocalDensity.current
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(expanded, track.mediaId, track.isPlaying) {
        if (!expanded) return@LaunchedEffect
        while (true) {
            if (dragging == null) {
                position = controls.position() ?: 0L
                duration = controls.duration() ?: 0L
            }
            delay(if (track.isPlaying) 500L else 1_000L)
        }
    }
    val swinging = expanded && playing && !flat && dragging == null
    val amplitude by animateFloatAsState(if (swinging) 1f else 0f, tween(400), label = "amplitude")
    val phase: State<Float>? = if (swinging) {
        rememberInfiniteTransition(label = "wave").animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(1_600, easing = LinearEasing), RepeatMode.Restart),
            label = "phase",
        )
    } else {
        null
    }
    val known = duration > 0L
    val fraction = dragging ?: if (known) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val shownPosition = if (dragging != null) (fraction * duration).toLong() else position
    val timeSize = with(density) { (12f * textScale).dp.toSp() }
    val timeLine = with(density) { (12f * textScale * LINE).dp.toSp() }
    val rest = colors.content.copy(alpha = 0.32f)
    androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .then(
                    if (interactive && known) {
                        Modifier
                            .pointerInput(duration) {
                                detectTapGestures { offset ->
                                    onInteract()
                                    val target = ((offset.x / size.width).coerceIn(0f, 1f) * duration).toLong()
                                    controls.seekTo(target)
                                    position = target
                                }
                            }
                            .pointerInput(duration) {
                                detectHorizontalDragGestures(
                                    onDragStart = { offset ->
                                        onInteract()
                                        dragging = (offset.x / size.width).coerceIn(0f, 1f)
                                    },
                                    onDragEnd = {
                                        dragging?.let { done ->
                                            val target = (done * duration).toLong()
                                            controls.seekTo(target)
                                            position = target
                                        }
                                        dragging = null
                                    },
                                    onDragCancel = { dragging = null },
                                ) { change, _ ->
                                    change.consume()
                                    onInteract()
                                    dragging = (change.position.x / size.width).coerceIn(0f, 1f)
                                }
                            }
                    } else {
                        Modifier
                    },
                )
                .drawBehind {
                    val stroke = 4.dp.toPx()
                    val thumb = 8.dp.toPx()
                    val cy = size.height / 2f
                    val start = thumb
                    val end = size.width - stroke / 2f
                    val x = start + (end - start) * fraction
                    // The rest of the track, flat.
                    if (end > x + thumb) {
                        drawLine(rest, Offset(x + thumb, cy), Offset(end, cy), stroke, StrokeCap.Round)
                    }
                    // What has played, as a wave.
                    val amp = 3.dp.toPx() * amplitude
                    val length = 24.dp.toPx()
                    val shift = phase?.value ?: 0f
                    if (x > stroke) {
                        val path = Path()
                        var px = stroke / 2f
                        path.moveTo(px, cy + amp * sin(px / length * 2f * PI.toFloat() - shift))
                        while (px < x) {
                            px = min(x, px + 2f)
                            path.lineTo(px, cy + amp * sin(px / length * 2f * PI.toFloat() - shift))
                        }
                        drawPath(path, wave, style = Stroke(width = stroke, cap = StrokeCap.Round))
                    }
                    // The thumb: the wave's colour in a white ring.
                    drawCircle(Color.White, radius = thumb, center = Offset(x, cy))
                    drawCircle(wave, radius = thumb - 2.5.dp.toPx(), center = Offset(x, cy))
                },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(
                text = if (known) formatTime(shownPosition) else "",
                color = colors.secondary,
                fontSize = timeSize,
                lineHeight = timeLine,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (known) formatTime(duration) else "",
                color = colors.secondary,
                fontSize = timeSize,
                lineHeight = timeLine,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

private fun formatTime(ms: Long): String {
    val seconds = (ms / 1000L).coerceAtLeast(0L)
    return "%d:%02d".format(seconds / 60L, seconds % 60L)
}

/** [color] made bright and saturated enough to read as a line on the dark open island. */
private fun vivid(color: Color): Color = when {
    color.luminance() < 0.12f -> lerp(color, Color.White, 0.45f)
    color.luminance() < 0.22f -> lerp(color, Color.White, 0.25f)
    else -> color
}

/** What an island is painted with. */
internal class IslandColors(
    val fill: Brush,
    val sheen: Brush?,
    val rim: Brush?,
    val content: Color,
    val secondary: Color,
    val accent: Color,
    val onAccent: Color,
    val bars: Color,
    /** Laid over the artwork behind the open island. */
    val scrim: Color,
)

private val GlassTop = Color(0xCC26262B)
private val GlassBottom = Color(0xE60C0C0F)
private val GlassSheen = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.16f), Color.Transparent), endY = 90f)
private val GlassRim = Brush.linearGradient(
    listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.06f), Color.White.copy(alpha = 0.28f)),
)

@Composable
private fun islandColors(config: IslandConfig, artColor: Color?, context: Context): IslandColors {
    val scheme: ColorScheme = remember(context) {
        if (Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(context) else darkColorScheme()
    }
    val custom = when (config.colorMode) {
        IslandConfig.COLOR_ALBUM -> artColor
        IslandConfig.COLOR_CUSTOM -> Color(config.color)
        else -> null
    }
    val glass = config.style == IslandConfig.STYLE_GLASS
    return remember(config.style, custom, scheme) {
        if (custom != null) tinted(custom, glass) else styled(config.style, scheme)
    }
}

/** A chosen colour, with text and controls in black or white, whichever reads on it. */
private fun tinted(color: Color, glass: Boolean): IslandColors {
    val light = color.luminance() > 0.45f
    val content = if (light) Color(0xFF111114) else Color.White
    return IslandColors(
        fill = if (glass) {
            Brush.verticalGradient(listOf(color.copy(alpha = 0.78f), color.copy(alpha = 0.92f)))
        } else {
            SolidColor(color)
        },
        sheen = if (glass) GlassSheen else null,
        rim = if (glass) GlassRim else null,
        content = content,
        secondary = content.copy(alpha = 0.72f),
        accent = content,
        onAccent = color.copy(alpha = 1f),
        bars = content,
        scrim = color.copy(alpha = if (light) 0.7f else 0.58f),
    )
}

private fun styled(style: Int, scheme: ColorScheme): IslandColors = when (style) {
    // Expressive: the wallpaper's container colours blended, its accent on the play button.
    IslandConfig.STYLE_EXPRESSIVE -> IslandColors(
        fill = Brush.linearGradient(listOf(scheme.primaryContainer, scheme.tertiaryContainer)),
        sheen = null,
        rim = null,
        content = scheme.onPrimaryContainer,
        secondary = scheme.onPrimaryContainer.copy(alpha = 0.72f),
        accent = scheme.primary,
        onAccent = scheme.onPrimary,
        bars = scheme.onPrimaryContainer,
        scrim = scheme.primaryContainer.copy(alpha = 0.7f),
    )
    // Plain: black and flat, nothing behind the text.
    IslandConfig.STYLE_PLAIN -> IslandColors(
        fill = SolidColor(Color.Black),
        sheen = null,
        rim = null,
        content = Color.White,
        secondary = Color.White.copy(alpha = 0.64f),
        accent = Color.White,
        onAccent = Color.Black,
        bars = Color.White,
        scrim = Color.Transparent,
    )
    // Black: the colour of the camera hole, with a hairline dark-glass rim so the pill reads cleanly on dark walls.
    IslandConfig.STYLE_BLACK -> IslandColors(
        fill = SolidColor(Color.Black),
        sheen = null,
        rim = Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.08f), Color.White.copy(alpha = 0.16f)),
        ),
        content = Color.White,
        secondary = Color.White.copy(alpha = 0.72f),
        accent = Color.White,
        onAccent = Color.Black,
        bars = Color.White,
        scrim = Color.Black.copy(alpha = 0.62f),
    )
    // Liquid glass: dark translucent body, light pooling at the top, a bright rim.
    else -> IslandColors(
        fill = Brush.verticalGradient(listOf(GlassTop, GlassBottom)),
        sheen = GlassSheen,
        rim = GlassRim,
        content = Color.White,
        secondary = Color.White.copy(alpha = 0.72f),
        accent = Color.White,
        onAccent = Color.Black,
        bars = Color.White,
        scrim = Color(0xFF0C0C0F).copy(alpha = 0.5f),
    )
}

/** The artwork's colour while [enabled]; the last one stays until the next is known. */
@Composable
private fun rememberArtColor(url: String?, enabled: Boolean): Color? {
    val context = LocalContext.current
    val color by produceState(initialValue = if (enabled) IslandArtwork.cachedColor(url) else null, url, enabled) {
        value = if (enabled && url != null) IslandArtwork.color(context, url) ?: value else null
    }
    return color
}

/** How much of the spring's overshoot past open shows as the card's swell, and the most it swells. */
private const val OVERSHOOT_SCALE = 0.35f
private const val MAX_SWELL = 0.03f

/** How long the island's buttons wait after it starts opening or closing before they answer. */
private const val ARM_MS = 450L
