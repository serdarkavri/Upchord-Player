package com.serdarkavri.upchord.ui.island

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serdarkavri.upchord.data.settings.ThemeMode
import com.serdarkavri.upchord.ui.components.LocalAppBackdrop
import com.serdarkavri.upchord.ui.components.LocalLiquidGlassEnabled
import com.serdarkavri.upchord.ui.components.backdrop.backdrops.LayerBackdrop
import com.serdarkavri.upchord.ui.components.backdrop.backdrops.layerBackdrop
import com.serdarkavri.upchord.ui.components.backdrop.backdrops.rememberLayerBackdrop
import com.serdarkavri.upchord.ui.components.isGlassSupported
import com.serdarkavri.upchord.ui.components.liquidGlass
import com.serdarkavri.upchord.ui.components.liquidGlassRim
import com.serdarkavri.upchord.ui.theme.SystemBarIcons
import com.serdarkavri.upchord.ui.theme.UpChordTheme
import com.serdarkavri.upchord.ui.theme.expressiveStyleOf
import com.serdarkavri.upchord.ui.theme.isEffectivelyDark
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.settings.AppSettings
import com.serdarkavri.upchord.data.settings.IslandConfig
import com.serdarkavri.upchord.widget.MediaWidgetSnapshot
import kotlin.math.max
import kotlin.math.roundToInt

/** The system island's mock-up stays a phone's own status bar: white on dark, whatever the theme. */
private val Paper = Color(0xFFFFFFFF)
private val Ink = Color(0xFF0B0B0C)
private val Fog = Color(0xFFD9D9DC)
private val Coal = Color(0xFF1E1E21)

/**
 * The colours of the setup screen, from the app's own Material 3 theme: the
 * accent for what is chosen, tonal surfaces for what is not, laid over the
 * liquid glass sheet.
 */
private object Setup {
    val text: Color @Composable get() = MaterialTheme.colorScheme.onSurface
    val muted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val accent: Color @Composable get() = MaterialTheme.colorScheme.primary
    val onAccent: Color @Composable get() = MaterialTheme.colorScheme.onPrimary
    val chosen: Color @Composable get() = MaterialTheme.colorScheme.primaryContainer
    val onChosen: Color @Composable get() = MaterialTheme.colorScheme.onPrimaryContainer
    val tile: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.62f)
    val line: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
}

private val SwatchColors: List<Int> = listOf(
    0xFF000000, 0xFF2C2C30, 0xFFF4F4F5, 0xFFD32F2F, 0xFFF57C00, 0xFFFFB300, 0xFF2E7D32,
    0xFF00897B, 0xFF1E5EFF, 0xFF3949AB, 0xFF7B1FA2, 0xFFD81B60, 0xFF6D4C41, 0xFF546E7A,
).map { it.toInt() }

private enum class Step { TYPE, LAYOUT, LOOK, SIZE, PERMISSIONS, DONE }

/** Changes the draft from what it is at the moment of the change, never from a stale copy. */
private typealias Update = ((IslandConfig) -> IslandConfig) -> Unit

/**
 * Where the Dynamic Island is set up: which island, where it sits and how it
 * looks, step by step, with the island itself shown at the top, where it really
 * goes, changing as the settings do.
 *
 * Nothing is written until the listener saves. What they save can also become
 * their own defaults, which "back to my defaults" returns to later.
 */
class IslandSetupActivity : ComponentActivity() {
    private val resumes = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // The preview is drawn where the island really goes: around the camera.
        if (Build.VERSION.SDK_INT >= 30) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val geo = readIslandGeo(this, windowManager)
        setContent {
            SetupTheme {
                IslandSetupScreen(geo = geo, resumes = resumes.intValue, onClose = { finish() })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The preview's buttons control real playback when something is playing.
        IslandPlayer.acquire(this)
        // The preview stands where the island would: the real one steps aside.
        DynamicIsland.onSetupVisible(true)
    }

    override fun onStop() {
        DynamicIsland.onSetupVisible(false)
        IslandPlayer.release()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Coming back from a system settings screen: permissions may have changed.
        resumes.intValue++
    }
}

/**
 * The app's theme, as the listener set it in the app: light or dark, the
 * Material 3 Expressive colours and font, with liquid glass for the sheet.
 */
@Composable
private fun SetupTheme(content: @Composable () -> Unit) {
    val theme by AppSettings.themeMode.collectAsStateWithLifecycle()
    val appFont by AppSettings.appFont.collectAsStateWithLifecycle()
    val materialExpressive by AppSettings.materialExpressive.collectAsStateWithLifecycle()
    val expressiveBackground by AppSettings.expressiveBackground.collectAsStateWithLifecycle()
    val expressiveAccent by AppSettings.expressiveAccent.collectAsStateWithLifecycle()
    val expressive = remember(materialExpressive, expressiveBackground, expressiveAccent) {
        expressiveStyleOf(materialExpressive, expressiveBackground, expressiveAccent)
    }
    val dark = isEffectivelyDark(
        themeDark = when (theme) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        },
        style = expressive,
    )
    UpChordTheme(darkTheme = dark, font = appFont, expressive = expressive) {
        SystemBarIcons(dark = !dark)
        val backdrop = rememberLayerBackdrop()
        CompositionLocalProvider(
            LocalLiquidGlassEnabled provides isGlassSupported(),
            LocalAppBackdrop provides backdrop,
            content = content,
        )
    }
}

/**
 * What the glass samples: the page colour with the theme's accents pooled in
 * it, and the playing track's artwork blurred over them, so the sheet has
 * colour to bend.
 */
@Composable
private fun SetupBackdrop(modifier: Modifier) {
    val live by DynamicIsland.currentTrack.collectAsState()
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier
            .background(scheme.background)
            .drawBehind {
                drawCircle(
                    Brush.radialGradient(
                        listOf(scheme.primary.copy(alpha = 0.55f), Color.Transparent),
                        center = Offset(size.width * 0.12f, size.height * 0.16f),
                        radius = size.width * 0.75f,
                    ),
                    radius = size.width * 0.75f,
                    center = Offset(size.width * 0.12f, size.height * 0.16f),
                )
                drawCircle(
                    Brush.radialGradient(
                        listOf(scheme.tertiary.copy(alpha = 0.45f), Color.Transparent),
                        center = Offset(size.width * 0.92f, size.height * 0.3f),
                        radius = size.width * 0.7f,
                    ),
                    radius = size.width * 0.7f,
                    center = Offset(size.width * 0.92f, size.height * 0.3f),
                )
                drawCircle(
                    Brush.radialGradient(
                        listOf(scheme.secondary.copy(alpha = 0.35f), Color.Transparent),
                        center = Offset(size.width * 0.4f, size.height * 0.72f),
                        radius = size.width * 0.8f,
                    ),
                    radius = size.width * 0.8f,
                    center = Offset(size.width * 0.4f, size.height * 0.72f),
                )
            },
    ) {
        if (live.hasTrack && live.artworkUrl != null) {
            AsyncImage(
                model = live.artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.55f)
                    .blur(48.dp)
                    .alpha(0.55f),
            )
        }
    }
}

@Composable
private fun IslandSetupScreen(geo: IslandGeo, resumes: Int, onClose: () -> Unit) {
    var draft by remember { mutableStateOf(AppSettings.islandConfig()) }
    var stepIndex by rememberSaveable { mutableIntStateOf(0) }
    var saveAsDefaults by remember { mutableStateOf(true) }
    var previewOpen by remember { mutableStateOf(true) }
    val update: Update = { change -> draft = change(draft) }
    val steps = if (draft.mode == IslandConfig.MODE_SYSTEM) {
        listOf(Step.TYPE, Step.PERMISSIONS, Step.DONE)
    } else {
        listOf(Step.TYPE, Step.LAYOUT, Step.LOOK, Step.SIZE, Step.PERMISSIONS, Step.DONE)
    }
    val index = stepIndex.coerceIn(0, steps.lastIndex)
    val step = steps[index]
    val last = index == steps.lastIndex
    BackHandler(enabled = index > 0) { stepIndex = index - 1 }

    fun save() {
        AppSettings.applyIslandConfig(draft)
        if (saveAsDefaults) AppSettings.saveIslandDefaults(draft)
        AppSettings.setDynamicIslandSetupDone(true)
        AppSettings.setDynamicIsland(true)
        onClose()
    }

    val metrics = remember(draft, geo) { islandMetrics(draft, geo) }
    val stageTarget = when {
        draft.mode == IslandConfig.MODE_SYSTEM -> 230f
        metrics.layout == IslandConfig.LAYOUT_CORNER -> metrics.expandedH + 2f * CORNER_MARGIN_DP + 96f
        else -> islandTopDp(draft, geo, metrics.compactH, metrics.layout) + metrics.drop + metrics.expandedH + 56f
    }
    val stageHeight by animateDpAsState(
        targetValue = stageTarget.coerceIn(200f, 400f).dp,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 300f),
        label = "stage",
    )

    val sheetShape = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp)
    Box(Modifier.fillMaxSize()) {
        SetupBackdrop(
            Modifier
                .fillMaxSize()
                .then(if (isGlassSupported()) Modifier.layerBackdrop(LocalAppBackdrop.current as LayerBackdrop) else Modifier),
        )
        Column(Modifier.fillMaxSize()) {
            PreviewStage(
                geo = geo,
                config = draft,
                metrics = metrics,
                open = previewOpen,
                onToggle = { previewOpen = !previewOpen },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(stageHeight),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .glassSheet(sheetShape)
                    .navigationBarsPadding(),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 8.dp, top = 16.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StepDots(count = steps.size, current = index)
                    Spacer(Modifier.weight(1f))
                    SmallPill(label = stringResource(R.string.island_restore_defaults_short), filled = false) {
                        draft = AppSettings.islandDefaults()
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.island_close), tint = Setup.text)
                    }
                }
                AnimatedContent(
                    targetState = step,
                    transitionSpec = {
                        val forward = targetState.ordinal > initialState.ordinal
                        val enter = slideInHorizontally(spring(dampingRatio = 0.86f, stiffness = 380f)) { width ->
                            if (forward) width / 3 else -width / 3
                        } + fadeIn()
                        val exit = slideOutHorizontally(spring(dampingRatio = 0.86f, stiffness = 380f)) { width ->
                            if (forward) -width / 3 else width / 3
                        } + fadeOut()
                        enter togetherWith exit
                    },
                    modifier = Modifier.weight(1f),
                    label = "step",
                ) { current ->
                    StepPage(
                        step = current,
                        draft = draft,
                        update = update,
                        resumes = resumes,
                        saveAsDefaults = saveAsDefaults,
                        onSaveAsDefaults = { saveAsDefaults = it },
                    )
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (index > 0) {
                        PillButton(
                            label = stringResource(R.string.island_back),
                            filled = false,
                            modifier = Modifier.weight(1f),
                        ) {
                            stepIndex = index - 1
                        }
                    }
                    PillButton(
                        label = stringResource(if (last) R.string.island_save else R.string.island_next),
                        filled = true,
                        modifier = Modifier.weight(1.6f),
                    ) {
                        if (last) {
                            save()
                        } else {
                            stepIndex = index + 1
                        }
                    }
                }
            }
        }
    }
}

/**
 * The sheet the steps sit on: liquid glass over the coloured backdrop, a solid
 * tonal surface where the phone cannot draw glass.
 */
@Composable
private fun Modifier.glassSheet(shape: RoundedCornerShape): Modifier =
    if (isGlassSupported()) {
        clip(shape).liquidGlass(shape, surfaceTint = MaterialTheme.colorScheme.surface.copy(alpha = 0.58f))
    } else {
        clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)
    }

/** A translucent tonal card with a glass rim, for the rows on the sheet. */
@Composable
private fun Modifier.glassCard(shape: RoundedCornerShape, fill: Color): Modifier =
    clip(shape).background(fill).liquidGlassRim(shape)

@Composable
private fun StepPage(
    step: Step,
    draft: IslandConfig,
    update: Update,
    resumes: Int,
    saveAsDefaults: Boolean,
    onSaveAsDefaults: (Boolean) -> Unit,
) {
    val (title, subtitle) = when (step) {
        Step.TYPE -> stringResource(R.string.island_step_type_title) to stringResource(R.string.island_step_type_subtitle)
        Step.LAYOUT -> stringResource(R.string.island_step_layout_title) to stringResource(R.string.island_step_layout_subtitle)
        Step.LOOK -> stringResource(R.string.island_step_look_title) to stringResource(R.string.island_step_look_subtitle)
        Step.SIZE -> stringResource(R.string.island_step_size_title) to stringResource(R.string.island_step_size_subtitle)
        Step.PERMISSIONS -> stringResource(R.string.island_step_permissions_title) to
            stringResource(R.string.island_step_permissions_subtitle)
        Step.DONE -> stringResource(R.string.island_step_done_title) to stringResource(R.string.island_step_done_subtitle)
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Text(title, color = Setup.text, fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, color = Setup.muted, fontSize = 15.sp, lineHeight = 21.sp)
        Spacer(Modifier.height(20.dp))
        when (step) {
            Step.TYPE -> TypeStep(draft, update)
            Step.LAYOUT -> LayoutStep(draft, update)
            Step.LOOK -> LookStep(draft, update)
            Step.SIZE -> SizeStep(draft, update)
            Step.PERMISSIONS -> PermissionsStep(draft, resumes)
            Step.DONE -> SetupSwitch(
                title = stringResource(R.string.island_save_as_defaults),
                body = stringResource(R.string.island_save_as_defaults_desc),
                checked = saveAsDefaults,
                onChange = onSaveAsDefaults,
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun TypeStep(draft: IslandConfig, update: Update) {
    val systemSupported = IslandLiveUpdate.supported
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OptionCard(
            selected = draft.mode == IslandConfig.MODE_UPCHORD,
            title = stringResource(R.string.island_type_upchord),
            body = stringResource(R.string.island_type_upchord_desc),
            onClick = { update { it.copy(mode = IslandConfig.MODE_UPCHORD) } },
        ) { tint -> CapsuleGlyph(tint) }
        OptionCard(
            selected = draft.mode == IslandConfig.MODE_SYSTEM,
            title = stringResource(R.string.island_type_system),
            body = stringResource(
                if (systemSupported) R.string.island_type_system_desc else R.string.island_type_system_unsupported,
            ),
            enabled = systemSupported,
            onClick = { update { it.copy(mode = IslandConfig.MODE_SYSTEM) } },
        ) { tint -> ChipGlyph(tint) }
    }
}

@Composable
private fun LayoutStep(draft: IslandConfig, update: Update) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(
            Triple(IslandConfig.LAYOUT_CAMERA, R.string.island_layout_camera, R.string.island_layout_camera_desc),
            Triple(IslandConfig.LAYOUT_CLASSIC, R.string.island_layout_classic, R.string.island_layout_classic_desc),
            Triple(IslandConfig.LAYOUT_CORNER, R.string.island_layout_corner, R.string.island_layout_corner_desc),
        ).forEach { (layout, title, body) ->
            OptionCard(
                selected = draft.layout == layout,
                title = stringResource(title),
                body = stringResource(body),
                onClick = { update { it.copy(layout = layout) } },
            ) { tint -> LayoutGlyph(layout, tint) }
        }
        if (draft.layout == IslandConfig.LAYOUT_CLASSIC) {
            SectionLabel(stringResource(R.string.dynamic_island_align))
            ChoiceGrid(
                options = listOf(
                    stringResource(R.string.dynamic_island_align_start),
                    stringResource(R.string.dynamic_island_align_center),
                    stringResource(R.string.dynamic_island_align_end),
                ),
                selected = draft.align,
                columns = 3,
            ) { choice -> update { it.copy(align = choice) } }
        }
        SetupSlider(stringResource(R.string.dynamic_island_offset), draft.offsetY, -60..160, " dp") { value ->
            update { it.copy(offsetY = value) }
        }
        SetupSlider(stringResource(R.string.dynamic_island_offset_x), draft.offsetX, -120..120, " dp") { value ->
            update { it.copy(offsetX = value) }
        }
    }
}

@Composable
private fun LookStep(draft: IslandConfig, update: Update) {
    // General first: it is the default, black like the camera.
    val styleOrder = listOf(
        IslandConfig.STYLE_BLACK,
        IslandConfig.STYLE_PLAIN,
        IslandConfig.STYLE_EXPRESSIVE,
        IslandConfig.STYLE_GLASS,
    )
    val windowOrder = listOf(
        IslandConfig.WINDOW_ROUNDED,
        IslandConfig.WINDOW_SQUIRCLE,
        IslandConfig.WINDOW_OVAL,
        IslandConfig.WINDOW_CAPSULE,
    )
    Column {
        SectionLabel(stringResource(R.string.island_theme))
        ChoiceGrid(
            options = listOf(
                stringResource(R.string.island_theme_general),
                stringResource(R.string.island_theme_plain),
                stringResource(R.string.dynamic_island_style_expressive),
                stringResource(R.string.island_theme_liquid),
            ),
            selected = styleOrder.indexOf(IslandConfig.normalizeStyle(draft.style)).coerceAtLeast(0),
            columns = 2,
        ) { choice -> update { it.copy(style = styleOrder[choice]) } }
        Spacer(Modifier.height(18.dp))
        SectionLabel(stringResource(R.string.island_window))
        ChoiceGrid(
            options = listOf(
                stringResource(R.string.island_window_rounded),
                stringResource(R.string.island_window_squircle),
                stringResource(R.string.island_window_oval),
                stringResource(R.string.island_window_capsule),
            ),
            selected = windowOrder.indexOf(draft.window).coerceAtLeast(0),
            columns = 2,
        ) { choice -> update { it.copy(window = windowOrder[choice]) } }
        Spacer(Modifier.height(18.dp))
        SectionLabel(stringResource(R.string.island_color))
        ColorPicker(draft, update)
        Spacer(Modifier.height(18.dp))
        SectionLabel(stringResource(R.string.island_art_shape))
        ShapePicker(draft.artShape) { kind -> update { it.copy(artShape = kind) } }
        Spacer(Modifier.height(18.dp))
        SectionLabel(stringResource(R.string.dynamic_island_bar_anim))
        ChoiceGrid(
            options = listOf(
                stringResource(R.string.dynamic_island_bar_anim_ios),
                stringResource(R.string.dynamic_island_bar_anim_classic),
                stringResource(R.string.dynamic_island_bar_anim_dots),
                stringResource(R.string.dynamic_island_bar_anim_ring),
            ),
            selected = draft.barAnimStyle.coerceIn(IslandConfig.BAR_ANIM_IOS_WAVE, IslandConfig.BAR_ANIM_ORBIT_RING),
            columns = 2,
        ) { choice -> update { it.copy(barAnimStyle = choice) } }
        Spacer(Modifier.height(10.dp))
        SetupSlider(stringResource(R.string.dynamic_island_capsule), draft.capsule, 0..100, "%") { value ->
            update { it.copy(capsule = value) }
        }
        // The radius is the rounded window's own; the other windows set their corners themselves.
        if (draft.window == IslandConfig.WINDOW_ROUNDED) {
            SetupSlider(stringResource(R.string.dynamic_island_radius), draft.radius, 8..44, " dp") { value ->
                update { it.copy(radius = value) }
            }
        }
    }
}

@Composable
private fun SizeStep(draft: IslandConfig, update: Update) {
    Column {
        SetupSlider(stringResource(R.string.dynamic_island_size), draft.scale, 70..160, "%") { value ->
            update { it.copy(scale = value) }
        }
        SetupSlider(stringResource(R.string.dynamic_island_text_size), draft.textScale, 70..150, "%") { value ->
            update { it.copy(textScale = value) }
        }
        SetupSlider(stringResource(R.string.dynamic_island_icon_size), draft.iconScale, 70..150, "%") { value ->
            update { it.copy(iconScale = value) }
        }
        SetupSlider(stringResource(R.string.dynamic_island_speed), draft.speed, 50..250, "%") { value ->
            update { it.copy(speed = value) }
        }
        SetupSlider(stringResource(R.string.dynamic_island_auto_collapse), draft.autoCollapseSec, 1..10, "s") { value ->
            update { it.copy(autoCollapseSec = value) }
        }
        Spacer(Modifier.height(10.dp))
        SetupSwitch(
            title = stringResource(R.string.dynamic_island_auto_expand),
            body = stringResource(R.string.dynamic_island_auto_expand_subtitle),
            checked = draft.autoExpand,
        ) { on -> update { it.copy(autoExpand = on) } }
    }
}

@Composable
private fun PermissionsStep(draft: IslandConfig, resumes: Int) {
    val context = LocalContext.current
    var asked by remember { mutableIntStateOf(0) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        asked++
    }
    val above by DynamicIsland.accessibilityConnected.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (draft.mode == IslandConfig.MODE_SYSTEM) {
            val notificationsOn = remember(resumes, asked) { IslandLiveUpdate.notificationsEnabled(context) }
            val liveUpdateEnabled by AppSettings.dynamicIslandLiveUpdate.collectAsState()
            PermissionRow(
                title = stringResource(R.string.island_permission_notifications),
                body = stringResource(R.string.island_permission_notifications_desc),
                granted = notificationsOn,
            ) {
                if (Build.VERSION.SDK_INT >= 33 && asked == 0) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                    )
                }
            }
            SetupSwitch(
                title = stringResource(R.string.island_live_update_toggle),
                body = stringResource(R.string.island_live_update_toggle_desc),
                checked = liveUpdateEnabled,
                onChange = AppSettings::setDynamicIslandLiveUpdate,
            )
            if (liveUpdateEnabled) {
                val liveOn = remember(resumes, asked) { IslandLiveUpdate.allowed(context) }
                PermissionRow(
                    title = stringResource(R.string.island_permission_live),
                    body = stringResource(R.string.island_permission_live_desc),
                    granted = liveOn,
                ) {
                    context.startActivity(IslandLiveUpdate.promotionSettingsIntent(context))
                }
            }
        } else {
            val overlayOn = remember(resumes) { Settings.canDrawOverlays(context) }
            PermissionRow(
                title = stringResource(R.string.island_permission_overlay),
                body = stringResource(R.string.island_permission_overlay_desc),
                granted = overlayOn,
            ) {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                )
            }
            PermissionRow(
                title = stringResource(R.string.dynamic_island_above),
                body = stringResource(if (above) R.string.dynamic_island_above_on else R.string.dynamic_island_above_off),
                granted = above,
            ) {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
    }
}

/**
 * The top of the screen, black, with the island drawn where it really sits:
 * around the camera, at the top, or in the corner. Tapping it opens and closes
 * it; while something plays its buttons control the music.
 */
@Composable
private fun PreviewStage(
    geo: IslandGeo,
    config: IslandConfig,
    metrics: IslandMetrics,
    open: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier,
) {
    val live by DynamicIsland.currentTrack.collectAsState()
    var demoPlaying by remember { mutableStateOf(true) }
    val demo = MediaWidgetSnapshot(
        mediaId = "island-preview",
        title = stringResource(R.string.island_demo_title),
        artist = stringResource(R.string.island_demo_artist),
        artworkUrl = null,
        isPlaying = demoPlaying,
        hasPrevious = true,
        hasNext = true,
    )
    val demoControls = remember { DemoControls { demoPlaying = !demoPlaying } }
    val track = if (live.hasTrack) live else demo
    val controls: IslandControls = if (live.hasTrack) IslandPlayer else demoControls
    Box(modifier) {
        if (config.mode == IslandConfig.MODE_SYSTEM) {
            SystemPreview(track, Modifier.fillMaxSize())
        } else {
            val layout = metrics.layout
            val top = islandTopDp(config, geo, metrics.compactH, layout)
            // The same box the overlay window is while the island is open,
            // anchored the same way, so what is seen here is what appears.
            val window = Modifier.size(islandWindowWidth(metrics).dp, islandWindowHeight(metrics).dp)
            val placed = when (layout) {
                IslandConfig.LAYOUT_CAMERA -> Modifier
                    .align(Alignment.TopCenter)
                    .offset(x = (geo.holeCenterXDp - geo.screenWidthDp / 2f + config.offsetX).dp, y = top.dp)
                IslandConfig.LAYOUT_CORNER -> Modifier
                    .align(Alignment.BottomEnd)
                    .offset(
                        x = -max(0f, CORNER_MARGIN_DP - config.offsetX).dp,
                        y = -max(0f, CORNER_MARGIN_DP - config.offsetY).dp,
                    )
                else -> when (config.align) {
                    0 -> Modifier.align(Alignment.TopStart).offset(x = (SIDE_MARGIN_DP + config.offsetX).dp, y = top.dp)
                    2 -> Modifier.align(Alignment.TopEnd).offset(x = -(SIDE_MARGIN_DP - config.offsetX).dp, y = top.dp)
                    else -> Modifier.align(Alignment.TopCenter).offset(x = config.offsetX.dp, y = top.dp)
                }
            }
            Box(placed.then(window), contentAlignment = anchorOf(layout, config.align)) {
                IslandPill(
                    track = track,
                    config = config,
                    metrics = metrics,
                    expanded = open,
                    controls = controls,
                    onToggle = onToggle,
                    onLongPress = {},
                    onInteract = {},
                )
            }
            val corner = layout == IslandConfig.LAYOUT_CORNER
            StageToggle(
                open = open,
                onToggle = onToggle,
                modifier = if (corner) {
                    Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(start = 16.dp, top = 12.dp)
                } else {
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp, bottom = 14.dp)
                },
            )
        }
    }
}

/** What the system island looks like, roughly: a chip in the status bar and the notification. */
@Composable
private fun SystemPreview(track: MediaWidgetSnapshot, modifier: Modifier) {
    Column(
        modifier
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("12:45", color = Setup.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Row(
                Modifier
                    .clip(CircleShape)
                    .background(Paper)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = Ink, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(4.dp))
                Text(track.title.take(10), color = Ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Coal)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = track.artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x33FFFFFF)),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, color = Paper, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, color = Fog, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Rounded.SkipPrevious, contentDescription = null, tint = Paper, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(6.dp))
            Icon(
                if (track.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Paper,
                modifier = Modifier.size(26.dp),
            )
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Rounded.SkipNext, contentDescription = null, tint = Paper, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.island_system_preview_note), color = Setup.muted, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

/** Stands in for playback when nothing is playing, so the preview's buttons still answer. */
private class DemoControls(private val onToggle: () -> Unit) : IslandControls {
    override fun toggle() = onToggle()

    override fun next() = Unit

    override fun previous() = Unit

    override fun seekTo(positionMs: Long) = Unit

    override fun position(): Long = 72_000L

    override fun duration(): Long = 214_000L
}

@Composable
private fun StageToggle(open: Boolean, onToggle: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier
            .height(34.dp)
            .glassCard(shape, MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(if (open) R.string.island_preview_closed else R.string.island_preview_open),
            color = Setup.text,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun StepDots(count: Int, current: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { index ->
            val width by animateDpAsState(
                targetValue = if (index == current) 28.dp else 8.dp,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 500f),
                label = "dot",
            )
            val color by animateColorAsState(if (index <= current) Setup.accent else Setup.line, label = "dotColor")
            Box(
                Modifier
                    .height(8.dp)
                    .width(width)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        color = Setup.accent,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.4.sp,
        modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
    )
}

/**
 * A choice that is a card: it turns black, and its corners round out, when it
 * is chosen. The glyph is drawn in the card's ink colour.
 */
@Composable
private fun OptionCard(
    selected: Boolean,
    title: String,
    body: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    glyph: @Composable (Color) -> Unit,
) {
    val corner by animateDpAsState(
        targetValue = if (selected) 34.dp else 22.dp,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 420f),
        label = "corner",
    )
    val fill by animateColorAsState(if (selected) Setup.chosen else Setup.tile, label = "fill")
    val ink by animateColorAsState(if (selected) Setup.onChosen else Setup.text, label = "ink")
    val tile by animateColorAsState(
        if (selected) Setup.accent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
        label = "tile",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .glassCard(RoundedCornerShape(corner), fill)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(tile),
            contentAlignment = Alignment.Center,
        ) {
            glyph(ink)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            Text(body, color = ink.copy(alpha = 0.72f), fontSize = 14.sp, lineHeight = 19.sp)
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Rounded.Check, contentDescription = null, tint = ink)
        }
    }
}

@Composable
private fun CapsuleGlyph(tint: Color) {
    Box(
        Modifier
            .size(width = 38.dp, height = 15.dp)
            .clip(CircleShape)
            .background(tint),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface),
        )
    }
}

@Composable
private fun ChipGlyph(tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("9:41", color = tint, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(4.dp))
        Box(
            Modifier
                .size(width = 22.dp, height = 11.dp)
                .clip(CircleShape)
                .background(tint),
        )
    }
}

/** A phone outline with the island where the layout puts it. */
@Composable
private fun LayoutGlyph(layout: Int, tint: Color) {
    Box(
        Modifier
            .size(width = 32.dp, height = 50.dp)
            .border(2.dp, tint, RoundedCornerShape(9.dp))
            .padding(4.dp),
    ) {
        when (layout) {
            IslandConfig.LAYOUT_CAMERA -> Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .size(width = 13.dp, height = 5.dp)
                    .clip(CircleShape)
                    .background(tint),
            )
            IslandConfig.LAYOUT_CLASSIC -> Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 3.dp)
                    .size(width = 19.dp, height = 7.dp)
                    .clip(CircleShape)
                    .background(tint),
            )
            else -> Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(width = 15.dp, height = 10.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(tint),
            )
        }
    }
}

/** Options as pills in rows of [columns]; the chosen one goes black and squarer. */
@Composable
private fun ChoiceGrid(options: List<String>, selected: Int, columns: Int, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.chunked(columns).forEachIndexed { rowIndex, row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEachIndexed { columnIndex, label ->
                    val choice = rowIndex * columns + columnIndex
                    val on = choice == selected
                    val corner by animateDpAsState(
                        targetValue = if (on) 14.dp else 24.dp,
                        animationSpec = spring(dampingRatio = 0.55f, stiffness = 420f),
                        label = "chip",
                    )
                    val fill by animateColorAsState(if (on) Setup.accent else Setup.tile, label = "chipFill")
                    val ink by animateColorAsState(if (on) Setup.onAccent else Setup.text, label = "chipInk")
                    Box(
                        Modifier
                            .weight(1f)
                            .height(48.dp)
                            .glassCard(RoundedCornerShape(corner), fill)
                            .clickable { onSelect(choice) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            color = ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ColorPicker(draft: IslandConfig, update: Update) {
    // The style's own colours, the artwork's, then fixed colours.
    val entries: List<Pair<Int, Int?>> = listOf<Pair<Int, Int?>>(
        IslandConfig.COLOR_STYLE to null,
        IslandConfig.COLOR_ALBUM to null,
    ) + SwatchColors.map { IslandConfig.COLOR_CUSTOM to it }
    val styleLabel = stringResource(R.string.island_color_style)
    val albumLabel = stringResource(R.string.island_color_album)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        entries.chunked(8).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (mode, color) ->
                    val selected = draft.colorMode == mode && (color == null || draft.color == color)
                    Swatch(
                        selected = selected,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            update {
                                if (color == null) it.copy(colorMode = mode) else it.copy(colorMode = mode, color = color)
                            }
                        },
                    ) {
                        when {
                            mode == IslandConfig.COLOR_STYLE -> Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(Brush.linearGradient(listOf(Setup.accent, MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.surface))),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = styleLabel, tint = Paper, modifier = Modifier.size(16.dp))
                            }
                            mode == IslandConfig.COLOR_ALBUM -> Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.sweepGradient(
                                            listOf(
                                                Color(0xFFFF5252),
                                                Color(0xFFFFD740),
                                                Color(0xFF69F0AE),
                                                Color(0xFF448AFF),
                                                Color(0xFFE040FB),
                                                Color(0xFFFF5252),
                                            ),
                                        ),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.Album, contentDescription = albumLabel, tint = Paper, modifier = Modifier.size(16.dp))
                            }
                            color != null -> Box(
                                Modifier
                                    .fillMaxSize()
                                    .background(Color(color)),
                            )
                        }
                    }
                }
                repeat(8 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Swatch(
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val ring by animateFloatAsState(if (selected) 1f else 0f, label = "ring")
    Box(
        modifier
            .aspectRatio(1f)
            .clip(CircleShape)
            .border(3.dp, Setup.accent.copy(alpha = ring), CircleShape)
            .padding(5.dp)
            .clip(CircleShape)
            .border(1.dp, Setup.line, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

@Composable
private fun ShapePicker(selected: Int, onSelect: (Int) -> Unit) {
    val names = listOf(
        R.string.island_shape_circle,
        R.string.island_shape_rounded,
        R.string.island_shape_squircle,
        R.string.island_shape_cookie,
        R.string.island_shape_flower,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        names.forEachIndexed { kind, name ->
            val on = kind == selected
            val fill by animateColorAsState(if (on) Setup.accent else Setup.tile, label = "shapeFill")
            val mark by animateColorAsState(if (on) Setup.onAccent else Setup.text, label = "shapeMark")
            val corner by animateDpAsState(
                targetValue = if (on) 14.dp else 22.dp,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = 420f),
                label = "shapeCorner",
            )
            Column(
                Modifier
                    .weight(1f)
                    .glassCard(RoundedCornerShape(corner), fill)
                    .clickable { onSelect(kind) }
                    .padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(artShape(kind))
                        .background(mark),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(name),
                    color = mark,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SetupSlider(title: String, value: Int, range: IntRange, suffix: String, onChange: (Int) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Setup.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Text("$value$suffix", color = Setup.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = Setup.accent,
                activeTrackColor = Setup.accent,
                inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun SetupSwitch(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .glassCard(RoundedCornerShape(24.dp), Setup.tile)
            .clickable { onChange(!checked) }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Setup.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            Text(body, color = Setup.muted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Setup.onAccent,
                checkedTrackColor = Setup.accent,
            ),
        )
    }
}

@Composable
private fun PermissionRow(title: String, body: String, granted: Boolean, onGrant: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .glassCard(RoundedCornerShape(24.dp), Setup.tile)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Setup.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(2.dp))
            Text(body, color = Setup.muted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        Spacer(Modifier.width(12.dp))
        if (granted) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Setup.accent),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = stringResource(R.string.island_permission_granted),
                    tint = Setup.onAccent,
                )
            }
        } else {
            SmallPill(label = stringResource(R.string.island_permission_grant), filled = true, onClick = onGrant)
        }
    }
}

@Composable
private fun SmallPill(label: String, filled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .height(40.dp)
            .glassCard(RoundedCornerShape(percent = 50), if (filled) Setup.accent else Setup.tile)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (filled) Setup.onAccent else Setup.text,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/** The big buttons at the bottom. Pressed, their corners pull in, the Expressive way. */
@Composable
private fun PillButton(label: String, filled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateDpAsState(
        targetValue = if (pressed) 14.dp else 28.dp,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 600f),
        label = "press",
    )
    Box(
        modifier
            .height(56.dp)
            .glassCard(RoundedCornerShape(corner), if (filled) Setup.accent else Setup.tile)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (filled) Setup.onAccent else Setup.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    }
}
