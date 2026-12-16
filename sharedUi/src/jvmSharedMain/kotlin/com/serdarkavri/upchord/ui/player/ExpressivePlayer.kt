package com.serdarkavri.upchord.ui.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.serdarkavri.upchord.sharedui.resources.*
import com.serdarkavri.upchord.ui.haptics.Haptic
import com.serdarkavri.upchord.ui.haptics.rememberHaptics
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.PI
import kotlin.math.sin

/**
 * True while Settings → Appearance has Material 3 Expressive+ on: the player,
 * the tab bar and the mini player are drawn in the Expressive style as well as
 * the pages. Provided by the app around everything it draws.
 */
val LocalExpressivePlus = compositionLocalOf { false }

/** The sleeve's corner as a card under Expressive+: Material 3 Expressive's extra-large shape. */
internal val EXPRESSIVE_SLEEVE_CORNER = 28.dp

/**
 * The player's page under Expressive+: the theme's background where it is
 * dark, and otherwise a near-black lifted by the accent.
 *
 * The player's text and glyphs are drawn in white over whatever is behind
 * them, so a light page — a white or cream background picked for the rest of
 * the app — would wash them out; the player keeps a dark page of the same hue.
 */
@Composable
internal fun expressivePlayerBackground(): Color {
    val scheme = MaterialTheme.colorScheme
    return if (scheme.background.luminance() < 0.5f) {
        scheme.background
    } else {
        lerp(Color(0xFF141214), scheme.primary, 0.14f)
    }
}

/**
 * The accent the player's filled controls are drawn in: the theme's own, unless
 * it is too dark to show on the player's dark page, where white stands in.
 */
@Composable
internal fun expressivePlayerAccent(): Color {
    val accent = MaterialTheme.colorScheme.primary
    return if (accent.luminance() < 0.08f) Color.White else accent
}

/** Black or white, whichever reads on [color]. */
private fun inkOn(color: Color): Color = if (color.luminance() > 0.45f) Color.Black else Color.White

/**
 * Material 3 Expressive's wavy seek bar: the played part a travelling sine
 * wave, the rest a flat line, with a round handle between them.
 *
 * The wave settles flat while playback is paused, while the bar is held and
 * while a version switch is being waited for, as Material's own wavy
 * indicator does when it has no progress to show off. Material's
 * `LinearWavyProgressIndicator` is not used: it needs a newer Material 3 than
 * this build takes, and it is an indicator, not something a finger can drag.
 *
 * Its touch target is the height [ThinSlider]'s is, so the times
 * [PlayerScrubber] lifts up under the bar land where they always have.
 */
@Composable
internal fun WavySlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)?,
    playing: Boolean,
    loading: Boolean,
    reduceMotion: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier,
) {
    var dragging by remember { mutableStateOf(false) }
    val waving = playing && !dragging && !loading
    val amplitude by animateFloatAsState(
        targetValue = if (waving) 1f else 0f,
        animationSpec = tween(durationMillis = 450),
        label = "waveAmplitude",
    )
    val handleRadius by animateDpAsState(
        targetValue = if (dragging) 9.dp else 7.dp,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "handleRadius",
    )
    // Advanced by the frame clock and read only in the draw below, so the
    // travelling wave redraws the bar each frame without recomposing anything.
    // Still while the wave is flat: there is nothing to move then.
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(waving, reduceMotion) {
        if (!waving || reduceMotion) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                phase = ((phase + (now - last) / 1_000_000_000f * WAVE_SPEED) % (2f * PI.toFloat()))
                last = now
            }
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(WAVY_TOUCH_HEIGHT)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    dragging = true
                    onValueChange((down.position.x / size.width).coerceIn(0f, 1f))
                    while (true) {
                        val event = awaitPointerEvent()
                        val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!pointer.pressed) {
                            pointer.consume()
                            break
                        }
                        if (pointer.positionChanged()) {
                            onValueChange((pointer.position.x / size.width).coerceIn(0f, 1f))
                            pointer.consume()
                        }
                    }
                    dragging = false
                    onValueChangeFinished?.invoke()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().height(WAVY_TOUCH_HEIGHT)) {
            val stroke = WAVY_STROKE.toPx()
            val radius = handleRadius.toPx()
            val gap = WAVY_HANDLE_GAP.toPx()
            val cy = size.height / 2f
            val start = stroke / 2f
            val end = size.width - stroke / 2f
            val x = start + (end - start) * value.coerceIn(0f, 1f)
            val amp = WAVY_AMPLITUDE.toPx() * amplitude
            val k = 2f * PI.toFloat() / WAVY_WAVELENGTH.toPx()

            // The unplayed rest of the bar, and the stop at its end.
            val restStart = x + radius + gap
            if (restStart < end) {
                drawLine(
                    color = inactiveColor,
                    start = Offset(restStart, cy),
                    end = Offset(end, cy),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
            drawCircle(color = activeColor, radius = stroke / 2f, center = Offset(end, cy))

            // The played part, as a wave that runs towards the handle.
            val playedEnd = x - radius - gap
            if (playedEnd > start) {
                if (amp < 0.5f) {
                    drawLine(
                        color = activeColor,
                        start = Offset(start, cy),
                        end = Offset(playedEnd, cy),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                } else {
                    val path = Path()
                    var px = start
                    path.moveTo(px, cy + amp * sin(k * px - phase))
                    val step = 2f
                    while (px < playedEnd) {
                        px = (px + step).coerceAtMost(playedEnd)
                        path.lineTo(px, cy + amp * sin(k * px - phase))
                    }
                    drawPath(path = path, color = activeColor, style = Stroke(width = stroke, cap = StrokeCap.Round))
                }
            }

            drawCircle(color = activeColor, radius = radius, center = Offset(x, cy))
        }
    }
}

/** The touch box, the same as [ThinSlider]'s at its default 12dp held height. */
private val WAVY_TOUCH_HEIGHT = 34.dp
private val WAVY_STROKE = 4.dp
private val WAVY_AMPLITUDE = 3.dp
private val WAVY_WAVELENGTH = 34.dp
private val WAVY_HANDLE_GAP = 4.dp

/** Radians a second: about one wavelength a second. */
private const val WAVE_SPEED = 6f

/**
 * Previous, play/pause, next as Material 3 Expressive buttons: the skips in
 * tonal rounded squares, play/pause filled with the accent.
 *
 * The play button changes shape with the state it is in — round while paused,
 * a rounded square while playing — and squeezes under a finger, which is
 * Expressive's shape-morph on a button. Laid out in the same height
 * [TransportRow] takes, so nothing around it moves when the look is switched.
 */
@Composable
internal fun ExpressiveTransportRow(
    isPlaying: Boolean,
    isLoading: Boolean,
    previousEnabled: Boolean,
    nextEnabled: Boolean,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    compact: Boolean,
    rowHeight: Dp,
) {
    val accent = expressivePlayerAccent()
    val playSize = if (compact) 64.dp else 84.dp
    val skipSize = if (compact) 48.dp else 60.dp
    Row(
        modifier = Modifier.fillMaxWidth().height(rowHeight),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 20.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ExpressiveButton(
            icon = Res.drawable.ic_player_previous,
            contentDescription = stringResource(Res.string.widget_previous),
            size = skipSize,
            iconSize = skipSize * 0.46f,
            restCorner = skipSize * 0.34f,
            container = Color.White.copy(alpha = 0.12f),
            content = Color.White,
            enabled = previousEnabled,
            haptic = Haptic.SkipPrevious,
            onClick = onPrevious,
        )
        if (isLoading) {
            Box(
                modifier = Modifier
                    .size(playSize)
                    .clip(RoundedCornerShape(playSize / 2))
                    .background(accent.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    color = inkOn(accent),
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(playSize * 0.42f),
                )
            }
        } else {
            ExpressiveButton(
                icon = if (isPlaying) Res.drawable.ic_player_pause else Res.drawable.ic_player_play,
                contentDescription = stringResource(if (isPlaying) Res.string.pause else Res.string.play),
                size = playSize,
                iconSize = playSize * 0.42f,
                // Round while paused, a rounded square while playing.
                restCorner = if (isPlaying) playSize * 0.30f else playSize / 2,
                container = accent,
                content = inkOn(accent),
                enabled = true,
                haptic = if (isPlaying) Haptic.Pause else Haptic.Resume,
                onClick = onPlayPause,
            )
        }
        ExpressiveButton(
            icon = Res.drawable.ic_player_next,
            contentDescription = stringResource(Res.string.widget_next),
            size = skipSize,
            iconSize = skipSize * 0.46f,
            restCorner = skipSize * 0.34f,
            container = Color.White.copy(alpha = 0.12f),
            content = Color.White,
            enabled = nextEnabled,
            haptic = Haptic.SkipNext,
            onClick = onNext,
        )
    }
}

/**
 * One Expressive button: a filled shape whose corners spring between
 * [restCorner] and a tighter press, and which shrinks a little while held.
 */
@Composable
private fun ExpressiveButton(
    icon: DrawableResource,
    contentDescription: String,
    size: Dp,
    iconSize: Dp,
    restCorner: Dp,
    container: Color,
    content: Color,
    enabled: Boolean,
    haptic: Haptic,
    onClick: () -> Unit,
) {
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bouncy = spring<Dp>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
    val corner by animateDpAsState(
        targetValue = if (pressed) size * 0.22f else restCorner,
        animationSpec = bouncy,
        label = "expressiveCorner",
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "expressiveScale",
    )
    val alpha = if (enabled) 1f else 0.38f
    Box(
        modifier = Modifier
            .width(size)
            .height(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                this.alpha = alpha
            }
            .clip(RoundedCornerShape(corner))
            .background(container)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled) {
                haptics.play(haptic)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = contentDescription,
            tint = content,
            modifier = Modifier.size(iconSize),
        )
    }
}
