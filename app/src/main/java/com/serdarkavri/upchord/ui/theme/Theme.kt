package com.serdarkavri.upchord.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.settings.AppFont
import com.serdarkavri.upchord.data.settings.AppSettings

// Apple Music's signature red. No longer the primary accent, but kept for the
// spots (Replay's rank badge) that want that specific red regardless of theme.
val AccentRed = Color(0xFFFA2D48)

private val DarkColors = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color(0xFF0D0D0F),
    onSurface = Color.White,
    surfaceVariant = Color(0xFF1C1C1E),
    onSurfaceVariant = Color(0xFF8E8E93),
    outline = Color(0xFF2C2C2E),
)

private val LightColors = lightColorScheme(
    primary = Color.Black,
    onPrimary = Color.White,
    background = Color.White,
    onBackground = Color.Black,
    surface = Color(0xFFF7F7F9),
    onSurface = Color.Black,
    surfaceVariant = Color(0xFFF2F2F7),
    onSurfaceVariant = Color(0xFF6E6E73),
    outline = Color(0xFFE5E5EA),
)

/**
 * SF Pro Display, the face Apple Music itself is set in, drawn one weight
 * lighter than it is asked for.
 *
 * Measured against Apple Music's own screens, every weight here came out a
 * cut heavier than the same text there: its titles are Semibold where these
 * asked for Bold, its metadata Medium where these asked for Semibold. The
 * shift is made once, in the family, so it reaches the type scale and every
 * weight set in place alike and keeps the steps between them: Heavy draws
 * Bold, Bold draws Semibold, Semibold draws Medium, Medium draws Regular.
 * Regular stays Regular — no lighter cut is bundled, and Apple's body text is
 * Regular too. A FontWeight in this app therefore names the step it sits at in
 * the scale, not the cut it draws.
 *
 * Compose synthesises nothing, so a weight outside these falls back to the
 * nearest one listed.
 */
val SFProDisplay = FontFamily(
    Font(R.font.sf_pro_display_regular, FontWeight.W400),
    Font(R.font.sf_pro_display_regular, FontWeight.W500),
    Font(R.font.sf_pro_display_medium, FontWeight.W600),
    Font(R.font.sf_pro_display_semibold, FontWeight.W700),
    Font(R.font.sf_pro_display_bold, FontWeight.W800),
)

/*
 * Letter spacing measured off Apple Music's own screens: the spacing the
 * bundled Display cut needs, at the weight it draws, to set a line to the
 * width Apple sets it. Apple sets text under 20pt in SF Pro Text, which is
 * spaced looser than Display, so the small sizes open up — about +0.25 to
 * +0.4 at 12 to 14 — and the spacing closes as the size grows, to just under
 * nothing for semibold titles at 18 to 24. The large titles had nothing to
 * measure against and follow the same trend.
 */
private val UpChordTypography = Typography(
    displayLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 34.sp, letterSpacing = (-0.5).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 30.sp, letterSpacing = (-0.4).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.W700, fontSize = 22.sp, letterSpacing = (-0.25).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.W700, fontSize = 20.sp, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 16.sp, letterSpacing = 0.05.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.W400, fontSize = 16.sp, letterSpacing = 0.2.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.W400, fontSize = 14.sp, letterSpacing = 0.3.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 12.sp, letterSpacing = 0.25.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.W600, fontSize = 11.sp, letterSpacing = 0.3.sp),
).withFamily(SFProDisplay)

/**
 * SF Pro Display as the app first shipped it, before [SFProDisplay] moved every
 * weight a cut lighter: each weight draws its own cut, Heavy included. Kept for
 * [AppFont.LEGACY].
 */
val SFProDisplayLegacy = FontFamily(
    Font(R.font.sf_pro_display_regular, FontWeight.W400),
    Font(R.font.sf_pro_display_medium, FontWeight.W500),
    Font(R.font.sf_pro_display_semibold, FontWeight.W600),
    Font(R.font.sf_pro_display_bold, FontWeight.W700),
    Font(R.font.sf_pro_display_heavy, FontWeight.W800),
)

// Heavy, tight typography — the original scale [AppFont.LEGACY] restores.
private val LegacyTypography = Typography(
    displayLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 34.sp, letterSpacing = (-0.8).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 30.sp, letterSpacing = (-0.7).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.W700, fontSize = 22.sp, letterSpacing = (-0.4).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.W700, fontSize = 20.sp, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 16.sp, letterSpacing = (-0.2).sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.W400, fontSize = 16.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.W400, fontSize = 14.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 12.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.W600, fontSize = 11.sp),
).withFamily(SFProDisplayLegacy)

/** Applies [family] to every style in the scale, so nothing is left on Roboto. */
private fun Typography.withFamily(family: FontFamily) = Typography(
    displayLarge = displayLarge.copy(fontFamily = family),
    displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family),
    headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family),
    headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family),
    titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family),
    bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family),
    bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family),
    labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
)

/**
 * The Material 3 Expressive look, when it is switched on: the colours the
 * listener picked, or null for each one left to the theme.
 *
 * Built on the Material 3 theme the rest of the app already reads — every page
 * takes its background, text and accent from [MaterialTheme.colorScheme], so a
 * scheme is all it takes to recolour them. Material's own `MaterialExpressiveTheme`
 * needs a newer Material 3 than this build can take; see the change that added
 * this for why.
 */
class ExpressiveStyle(
    val background: Color?,
    val accent: Color?,
    /** The accent from the wallpaper. Ignored before Android 12, which has none to give. */
    val wallpaperAccent: Boolean,
)

/**
 * The [ExpressiveStyle] the settings describe, or null while the look is off.
 *
 * A colour that does not parse is treated as unset rather than failing: the
 * setting is free text on disk, and a bad value must not cost the app its theme.
 */
fun expressiveStyleOf(enabled: Boolean, background: String, accent: String): ExpressiveStyle? {
    if (!enabled) return null
    return ExpressiveStyle(
        background = parseThemeColor(background),
        accent = parseThemeColor(accent),
        wallpaperAccent = accent == AppSettings.THEME_COLOR_WALLPAPER,
    )
}

/** `#RRGGBB` as a colour, or null for anything else, the two named values included. */
fun parseThemeColor(value: String): Color? {
    if (value.length != 7 || value[0] != '#') return null
    val rgb = value.substring(1).toLongOrNull(16) ?: return null
    return Color(0xFF000000 or rgb)
}

/**
 * Whether the app should be drawn dark: what the theme setting says, unless an
 * Expressive background was picked, which then decides by itself. A white
 * background chosen under the dark theme would otherwise carry white text and
 * white status-bar icons.
 */
fun isEffectivelyDark(themeDark: Boolean, style: ExpressiveStyle?): Boolean =
    style?.background?.let { it.luminance() < 0.5f } ?: themeDark

// Tonal defaults for the Expressive look, after the warm dark rose of its
// reference screens: a plum-black page, raised surfaces a step lighter, and a
// soft coral accent.
private val ExpressiveDarkColors = darkColorScheme(
    primary = Color(0xFFFFB3AE),
    onPrimary = Color(0xFF571D1C),
    primaryContainer = Color(0xFF733331),
    onPrimaryContainer = Color(0xFFFFDAD7),
    secondary = Color(0xFFE7BDBA),
    onSecondary = Color(0xFF442928),
    secondaryContainer = Color(0xFF5D3F3D),
    onSecondaryContainer = Color(0xFFFFDAD7),
    tertiary = Color(0xFFE2C28C),
    onTertiary = Color(0xFF3F2D04),
    background = Color(0xFF1C1416),
    onBackground = Color(0xFFF1DEDD),
    surface = Color(0xFF211A1C),
    onSurface = Color(0xFFF1DEDD),
    surfaceVariant = Color(0xFF2F2527),
    onSurfaceVariant = Color(0xFFD8C2C0),
    outline = Color(0xFF4A3D3E),
    outlineVariant = Color(0xFF3A2F30),
    surfaceContainerLowest = Color(0xFF170F11),
    surfaceContainerLow = Color(0xFF241C1E),
    surfaceContainer = Color(0xFF292022),
    surfaceContainerHigh = Color(0xFF332A2C),
    surfaceContainerHighest = Color(0xFF3E3436),
)

private val ExpressiveLightColors = lightColorScheme(
    primary = Color(0xFF904A47),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDAD7),
    onPrimaryContainer = Color(0xFF3B0909),
    secondary = Color(0xFF775654),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDAD7),
    onSecondaryContainer = Color(0xFF2C1514),
    tertiary = Color(0xFF725B2E),
    onTertiary = Color.White,
    background = Color(0xFFFFF8F7),
    onBackground = Color(0xFF231919),
    surface = Color(0xFFFFF8F7),
    onSurface = Color(0xFF231919),
    surfaceVariant = Color(0xFFF5DDDB),
    onSurfaceVariant = Color(0xFF534342),
    outline = Color(0xFFD8C2C0),
    outlineVariant = Color(0xFFE7D6D4),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFF0EF),
    surfaceContainer = Color(0xFFFCEAE9),
    surfaceContainerHigh = Color(0xFFF6E4E3),
    surfaceContainerHighest = Color(0xFFF1DEDD),
)

/** Material 3 Expressive's rounder corners, one step up the scale from the baseline at every size. */
private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/** Black or white, whichever reads on [color]. */
private fun contentOn(color: Color): Color = if (color.luminance() > 0.45f) Color.Black else Color.White

@Composable
private fun expressiveColors(dark: Boolean, style: ExpressiveStyle): ColorScheme {
    val context = LocalContext.current
    var scheme = when {
        style.wallpaperAccent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> ExpressiveDarkColors
        else -> ExpressiveLightColors
    }
    style.background?.let { scheme = scheme.onBackgroundOf(it) }
    style.accent?.let { scheme = scheme.withAccent(it) }
    return scheme
}

/**
 * [background] as the page, with every surface and text colour derived from it.
 *
 * The raised surfaces step from the page towards its text colour, a few
 * percent at a time, which is how Material's own tonal surfaces are built and
 * what keeps cards visible on pure black and pure white alike.
 */
private fun ColorScheme.onBackgroundOf(background: Color): ColorScheme {
    val content = contentOn(background)
    fun step(fraction: Float) = lerp(background, content, fraction)
    return copy(
        background = background,
        onBackground = content,
        surface = step(0.03f),
        onSurface = content,
        surfaceVariant = step(0.10f),
        onSurfaceVariant = lerp(content, background, 0.35f),
        outline = step(0.18f),
        outlineVariant = step(0.12f),
        inverseSurface = content,
        inverseOnSurface = background,
        surfaceTint = content,
        surfaceDim = background,
        surfaceBright = step(0.14f),
        surfaceContainerLowest = background,
        surfaceContainerLow = step(0.04f),
        surfaceContainer = step(0.06f),
        surfaceContainerHigh = step(0.09f),
        surfaceContainerHighest = step(0.12f),
    )
}

/** [accent] on every button, toggle and highlight, with readable content on it. */
private fun ColorScheme.withAccent(accent: Color): ColorScheme {
    val on = contentOn(accent)
    val container = lerp(background, accent, 0.35f)
    return copy(
        primary = accent,
        onPrimary = on,
        primaryContainer = container,
        onPrimaryContainer = contentOn(container),
        inversePrimary = accent,
        secondary = lerp(accent, onBackground, 0.25f),
        onSecondary = on,
        secondaryContainer = container,
        onSecondaryContainer = contentOn(container),
        tertiary = lerp(accent, onBackground, 0.45f),
    )
}

@Composable
fun UpChordTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    font: AppFont = AppFont.DEFAULT,
    expressive: ExpressiveStyle? = null,
    content: @Composable () -> Unit,
) {
    val typography = when (font) {
        AppFont.DEFAULT -> UpChordTypography
        AppFont.LEGACY -> LegacyTypography
    }
    if (expressive == null) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColors else LightColors,
            typography = typography,
            content = content,
        )
    } else {
        MaterialTheme(
            colorScheme = expressiveColors(darkTheme, expressive),
            shapes = ExpressiveShapes,
            typography = typography,
            content = content,
        )
    }
}

/**
 * Draws the status and navigation bar glyphs dark or light.
 *
 * `enableEdgeToEdge()` decides this from the *system* dark-mode setting, which
 * is the wrong input the moment the in-app theme disagrees with it: Light theme
 * on a phone in dark mode left white icons on a white bar, invisible. The bars
 * have to follow the content the app is actually painting. The player supplies
 * its own stable light-icon value and paints contrast behind it; every other
 * surface follows the theme. Hence a parameter rather than reading it here.
 */
@Composable
fun SystemBarIcons(dark: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    val window = findWindow(view) ?: return
    SideEffect {
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = dark
            isAppearanceLightNavigationBars = dark
        }
    }
}

