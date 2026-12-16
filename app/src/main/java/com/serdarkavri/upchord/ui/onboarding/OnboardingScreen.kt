package com.serdarkavri.upchord.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.settings.AppSettings
import com.serdarkavri.upchord.data.settings.ThemeMode
import com.serdarkavri.upchord.sharedui.resources.Res
import com.serdarkavri.upchord.sharedui.resources.ic_google_g
import com.serdarkavri.upchord.sharedui.resources.ic_logo
import com.serdarkavri.upchord.ui.icons.UpChordIcons
import com.serdarkavri.upchord.ui.player.MESH_CYCLE_MILLIS
import com.serdarkavri.upchord.ui.player.MeshGradientBackground
import com.serdarkavri.upchord.ui.player.MeshPalette
import com.serdarkavri.upchord.ui.player.WelcomeMeshPalettes
import com.serdarkavri.upchord.ui.player.cyclingMeshPalette
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.painterResource

/**
 * The three setup pages: greeting, mandatory Google/YouTube sign-in, and quick
 * preferences. Once finished, the caller opens [InAppTourOverlay] over the
 * live app so the listener gets a brief guided tour they can cancel within 5s.
 *
 * Always drawn dark, whatever the theme, for the same reason Replay is: the
 * mesh is colour, and white type is what sits on colour.
 */
@Composable
fun OnboardingScreen(
    signedIn: Boolean,
    /** Opens the Google sign-in WebView. Once signed in, setup advances to settings. */
    onSignIn: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var page by rememberSaveable { mutableIntStateOf(PAGE_WELCOME) }
    val focusManager = LocalFocusManager.current

    BackHandler(enabled = page > PAGE_WELCOME) {
        page = when (page) {
            PAGE_SETTINGS -> if (signedIn) PAGE_WELCOME else PAGE_CONNECT
            else -> PAGE_WELCOME
        }
    }
    // "Sign in with Google" goes through the app's own sign-in WebView, raised
    // over this page; once signed in, advance straight into quick settings.
    LaunchedEffect(signedIn, page) {
        if (signedIn && page == PAGE_CONNECT) page = PAGE_SETTINGS
    }

    val palette = cyclingMeshPalette(
        when (page) {
            PAGE_CONNECT -> ConnectPalettes
            PAGE_SETTINGS -> SettingsPalettes
            else -> WelcomeMeshPalettes
        },
    )

    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } },
    ) {
        MeshGradientBackground(
            palette = palette,
            trackKey = page,
            continuous = true,
            driftMillis = 6_000,
            colorFadeMillis = MESH_CYCLE_MILLIS,
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.08f),
                        0.5f to Color.Black.copy(alpha = 0.14f),
                        1f to Color.Black.copy(alpha = 0.55f),
                    ),
                ),
        )

        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val forward = targetState > initialState
                val slide = tween<IntOffset>(420)
                (slideInHorizontally(slide) { if (forward) it / 3 else -it / 3 } + fadeIn(tween(320, 100)))
                    .togetherWith(
                        slideOutHorizontally(slide) { if (forward) -it / 3 else it / 3 } + fadeOut(tween(200)),
                    )
            },
            label = "onboardingPage",
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding(),
        ) { shown ->
            OnboardingPage {
                when (shown) {
                    PAGE_WELCOME -> WelcomePage(
                        onNext = { page = if (signedIn) PAGE_SETTINGS else PAGE_CONNECT },
                    )
                    PAGE_CONNECT -> ConnectPage(
                        onBack = { page = PAGE_WELCOME },
                        onSignIn = onSignIn,
                    )
                    else -> SettingsPage(
                        onBack = { page = PAGE_WELCOME },
                        onFinish = onFinish,
                    )
                }
            }
        }
    }
}

/** The column every page is laid out in, capped so a tablet doesn't stretch it. */
@Composable
private fun OnboardingPage(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .fillMaxSize()
                .widthIn(max = 520.dp)
                .padding(horizontal = 28.dp),
            content = content,
        )
    }
}

@Composable
private fun ColumnScope.WelcomePage(onNext: () -> Unit) {
    Spacer(Modifier.height(56.dp))
    Image(
        painter = painterResource(Res.drawable.ic_logo),
        contentDescription = null,
        modifier = Modifier.size(width = 54.dp, height = 56.dp),
    )
    Spacer(Modifier.height(24.dp))
    Title(stringResource(R.string.onboarding_title))

    Spacer(Modifier.weight(1f))

    PillButton(
        label = stringResource(R.string.onboarding_next),
        onClick = onNext,
        primary = true,
    )
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun ColumnScope.ConnectPage(
    onBack: () -> Unit,
    onSignIn: () -> Unit,
) {
    Spacer(Modifier.height(16.dp))
    BackButton(onBack)
    Spacer(Modifier.height(20.dp))
    Title(stringResource(R.string.onboarding_connect_title))
    Spacer(Modifier.height(14.dp))
    Text(
        text = stringResource(R.string.onboarding_connect_body),
        style = MaterialTheme.typography.bodyLarge,
        fontSize = 17.sp,
        lineHeight = 23.sp,
        color = Color.White.copy(alpha = 0.78f),
    )
    Spacer(Modifier.height(12.dp))
    Text(
        text = stringResource(R.string.onboarding_sign_in_required_note),
        style = MaterialTheme.typography.bodyMedium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = Color.White.copy(alpha = 0.62f),
    )

    Spacer(Modifier.weight(1f))

    PillButton(
        label = stringResource(R.string.onboarding_sign_in_google),
        onClick = onSignIn,
        primary = true,
        leading = {
            Image(
                painter = painterResource(Res.drawable.ic_google_g),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        },
    )
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun ColumnScope.SettingsPage(
    onBack: () -> Unit,
    onFinish: () -> Unit,
) {
    val themeMode by AppSettings.themeMode.collectAsStateWithLifecycle()
    val materialExpressive by AppSettings.materialExpressive.collectAsStateWithLifecycle()
    val dynamicIsland by AppSettings.dynamicIsland.collectAsStateWithLifecycle()
    val sponsorBlock by AppSettings.sponsorBlockEnabled.collectAsStateWithLifecycle()
    val skipSilence by AppSettings.skipSilence.collectAsStateWithLifecycle()

    Spacer(Modifier.height(16.dp))
    BackButton(onBack)
    Spacer(Modifier.height(16.dp))
    Title(stringResource(R.string.onboarding_settings_title))
    Spacer(Modifier.height(8.dp))
    Text(
        text = stringResource(R.string.onboarding_settings_body),
        style = MaterialTheme.typography.bodyLarge,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        color = Color.White.copy(alpha = 0.74f),
    )
    Spacer(Modifier.height(18.dp))

    Column(
        modifier = Modifier
            .weight(1f)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Theme selector
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color.White.copy(alpha = 0.12f))
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
                .padding(14.dp),
        ) {
            Text(
                text = stringResource(R.string.theme),
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val modes = listOf(
                    ThemeMode.SYSTEM to stringResource(R.string.onboarding_theme_system),
                    ThemeMode.DARK to stringResource(R.string.onboarding_theme_dark),
                    ThemeMode.LIGHT to stringResource(R.string.onboarding_theme_light),
                )
                modes.forEach { (mode, label) ->
                    val selected = themeMode == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(if (selected) Color.White else Color.White.copy(alpha = 0.12f))
                            .clickable { AppSettings.setThemeMode(mode) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) Color.Black else Color.White,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        SetupToggleRow(
            title = stringResource(R.string.onboarding_setting_expressive),
            subtitle = stringResource(R.string.onboarding_setting_expressive_desc),
            checked = materialExpressive,
            onCheckedChange = AppSettings::setMaterialExpressive,
        )
        SetupToggleRow(
            title = stringResource(R.string.onboarding_setting_island),
            subtitle = stringResource(R.string.onboarding_setting_island_desc),
            checked = dynamicIsland,
            onCheckedChange = AppSettings::setDynamicIsland,
        )
        SetupToggleRow(
            title = stringResource(R.string.onboarding_setting_sponsorblock),
            subtitle = stringResource(R.string.onboarding_setting_sponsorblock_desc),
            checked = sponsorBlock,
            onCheckedChange = AppSettings::setSponsorBlockEnabled,
        )
        SetupToggleRow(
            title = stringResource(R.string.skip_silence),
            subtitle = stringResource(R.string.onboarding_setting_skip_silence_desc),
            checked = skipSilence,
            onCheckedChange = AppSettings::setSkipSilence,
        )
        Spacer(Modifier.height(8.dp))
    }

    Spacer(Modifier.height(12.dp))
    PillButton(
        label = stringResource(R.string.onboarding_finish),
        onClick = onFinish,
        primary = true,
    )
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun SetupToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.7f),
                lineHeight = 16.sp,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = Color.White,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Color.White.copy(alpha = 0.22f),
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

private data class TourStep(
    val icon: ImageVector,
    val titleRes: Int,
    val bodyRes: Int,
)

private val TOUR_STEPS = listOf(
    TourStep(Icons.Rounded.MusicNote, R.string.onboarding_tour_home_title, R.string.onboarding_tour_home_body),
    TourStep(Icons.Rounded.PlayArrow, R.string.onboarding_tour_player_title, R.string.onboarding_tour_player_body),
    TourStep(Icons.Rounded.Album, R.string.onboarding_tour_library_title, R.string.onboarding_tour_library_body),
    TourStep(Icons.Rounded.AutoAwesome, R.string.onboarding_tour_settings_title, R.string.onboarding_tour_settings_body),
)

private const val TOUR_STEP_MS = 5_000L

/**
 * In-app guided walkthrough shown over the live app right after initial setup.
 *
 * Each step advances automatically every 5 seconds with a visible countdown,
 * and the listener can cancel at any moment (including immediately within the
 * 5-second window) to jump straight into normal use.
 */
@Composable
fun InAppTourOverlay(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var stepIndex by rememberSaveable { mutableIntStateOf(0) }
    var remainingSec by remember(stepIndex) { mutableIntStateOf(5) }
    var progressTarget by remember(stepIndex) { mutableFloatStateOf(0f) }

    BackHandler(onBack = onDismiss)

    LaunchedEffect(stepIndex) {
        progressTarget = 1f
        for (sec in 5 downTo 1) {
            remainingSec = sec
            delay(1_000L)
        }
        if (stepIndex < TOUR_STEPS.lastIndex) {
            stepIndex++
        } else {
            onDismiss()
        }
    }

    val progress by animateFloatAsState(
        targetValue = progressTarget,
        animationSpec = tween(durationMillis = TOUR_STEP_MS.toInt(), easing = LinearEasing),
        label = "tourProgress",
    )

    val step = TOUR_STEPS[stepIndex]

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .pointerInput(Unit) { detectTapGestures { } }
            .systemBarsPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        // Top bar: step counter + immediate cancel button with 5s countdown
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${stepIndex + 1} / ${TOUR_STEPS.size}",
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f))
                    .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                    .clickable(onClick = onDismiss)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.onboarding_tour_cancel_countdown, remainingSec),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // Center walkthrough card
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xFF16161A).copy(alpha = 0.94f))
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(28.dp))
                .padding(24.dp),
        ) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.16f),
                strokeCap = StrokeCap.Round,
            )
            Spacer(Modifier.height(22.dp))
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = step.icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }
            Spacer(Modifier.height(18.dp))
            Text(
                text = stringResource(step.titleRes),
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(step.bodyRes),
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.78f),
                lineHeight = 22.sp,
            )
            Spacer(Modifier.height(24.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f))
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.onboarding_tour_cancel),
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                        .clickable {
                            if (stepIndex < TOUR_STEPS.lastIndex) {
                                stepIndex++
                            } else {
                                onDismiss()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(
                            if (stepIndex < TOUR_STEPS.lastIndex) R.string.onboarding_next else R.string.onboarding_tour_done,
                        ),
                        color = Color.Black,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

/** Replay's heading, scaled up: the one line each page exists to say. */
@Composable
private fun Title(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.displayLarge.copy(
            fontSize = 36.sp,
            lineHeight = 40.sp,
            letterSpacing = (-1.1).sp,
        ),
        color = Color.White,
    )
}

/**
 * A full-width capsule. Primary is white on the mesh, the way Apple Music's
 * own welcome sheet does it; secondary is the same shape in frosted white.
 */
@Composable
private fun PillButton(
    label: String,
    onClick: () -> Unit,
    primary: Boolean,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(stiffness = 900f), label = "pillScale")
    val alpha by animateFloatAsState(if (enabled) 1f else 0.4f, tween(180), label = "pillAlpha")
    Row(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                this.alpha = alpha
            }
            .clip(CircleShape)
            .background(if (primary) Color.White else Color.White.copy(alpha = 0.16f))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            fontSize = 17.sp,
            fontWeight = FontWeight.W700,
            color = if (primary) Color.Black else Color.White,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

@Composable
private fun BackButton(onClick: () -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.16f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = UpChordIcons.ChevronRight,
            contentDescription = stringResource(R.string.onboarding_back),
            tint = Color.White,
            modifier = Modifier
                .size(18.dp)
                .graphicsLayer { scaleX = -1f },
        )
    }
}

private const val PAGE_WELCOME = 0
private const val PAGE_CONNECT = 1
private const val PAGE_SETTINGS = 2

/** The account page keeps leaning into YouTube's red while it moves. */
private val ConnectPalettes = listOf(
    MeshPalette(listOf(Color(0xFFFF1E3C), Color(0xFFC2185B), Color(0xFFFF8F3D), Color(0xFF4A1C8C))),
    MeshPalette(listOf(Color(0xFFE53935), Color(0xFFFF6E40), Color(0xFFAD1457), Color(0xFF311B92))),
    MeshPalette(listOf(Color(0xFFFF3D00), Color(0xFFD81B60), Color(0xFF8E24AA), Color(0xFFB71C1C))),
    MeshPalette(listOf(Color(0xFFF50057), Color(0xFFFF9100), Color(0xFFC51162), Color(0xFF4527A0))),
)

/** Calm indigo/teal mesh for the quick settings step. */
private val SettingsPalettes = listOf(
    MeshPalette(listOf(Color(0xFF1A237E), Color(0xFF00695C), Color(0xFF283593), Color(0xFF0D47A1))),
    MeshPalette(listOf(Color(0xFF004D40), Color(0xFF311B92), Color(0xFF00838F), Color(0xFF1565C0))),
)
