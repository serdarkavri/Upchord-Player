package com.serdarkavri.upchord.data.settings

import org.json.JSONObject

/**
 * Everything that decides which Dynamic Island is used, how it looks and where
 * it sits, as one value.
 *
 * The setup screen edits a copy of this and only writes it back when the
 * listener saves, and the listener's own defaults are stored as one of these, so
 * "back to my defaults" is a single assignment rather than a dozen.
 */
data class IslandConfig(
    val mode: Int = MODE_UPCHORD,
    val layout: Int = LAYOUT_CAMERA,
    /** Where the classic capsule sits: 0 left, 1 centre, 2 right. */
    val align: Int = 1,
    val offsetY: Int = 0,
    val offsetX: Int = 0,
    val style: Int = STYLE_BLACK,
    val colorMode: Int = COLOR_STYLE,
    val color: Int = DEFAULT_COLOR,
    val artShape: Int = SHAPE_CIRCLE,
    val scale: Int = 100,
    val textScale: Int = 100,
    val iconScale: Int = 100,
    val speed: Int = 120,
    val capsule: Int = 100,
    val radius: Int = 32,
    val autoExpand: Boolean = false,
    /** How many seconds the expanded island stays open before returning to its capsule (1..10). */
    val autoCollapseSec: Int = 3,
    /** The open island's outline: one of the WINDOW_ shapes. */
    val window: Int = WINDOW_OVAL,
    /** Side micro-animation on the closed capsule: one of the BAR_ANIM_ styles. */
    val barAnimStyle: Int = BAR_ANIM_IOS_WAVE,
) {
    fun toJson(): String = JSONObject()
        .put("mode", mode)
        .put("layout", layout)
        .put("align", align)
        .put("offsetY", offsetY)
        .put("offsetX", offsetX)
        .put("style", style)
        .put("colorMode", colorMode)
        .put("color", color)
        .put("artShape", artShape)
        .put("scale", scale)
        .put("textScale", textScale)
        .put("iconScale", iconScale)
        .put("speed", speed)
        .put("capsule", capsule)
        .put("radius", radius)
        .put("autoExpand", autoExpand)
        .put("autoCollapseSec", autoCollapseSec)
        .put("window", window)
        .put("barAnimStyle", barAnimStyle)
        .toString()

    companion object {
        /** UpChord draws the island itself, over other apps. */
        const val MODE_UPCHORD = 0

        /** The phone's own island: an Android 16+ Live Update, shown as a status bar chip. */
        const val MODE_SYSTEM = 1

        /** A capsule wrapped around the front camera. */
        const val LAYOUT_CAMERA = 0

        /** The free-standing capsule of the first version, at the top of the screen. */
        const val LAYOUT_CLASSIC = 1

        /** A small playback window in the bottom-right corner. */
        const val LAYOUT_CORNER = 2

        /** Liquid: a translucent glass body with a bright rim. */
        const val STYLE_GLASS = 0

        /** Expressive: Material 3 Expressive's tonal containers, the wallpaper's accent. */
        const val STYLE_EXPRESSIVE = 1

        /** Retired Expressive+, read as [STYLE_EXPRESSIVE], which took its look. */
        const val STYLE_EXPRESSIVE_PLUS = 2

        /** General: black like the camera, the artwork behind the open card. */
        const val STYLE_BLACK = 3

        /** Plain: black and flat, no artwork behind the card, no wave. */
        const val STYLE_PLAIN = 4

        /** A stored style as one of the four offered; the retired Expressive+ becomes Expressive. */
        fun normalizeStyle(style: Int): Int = when (style) {
            STYLE_EXPRESSIVE_PLUS -> STYLE_EXPRESSIVE
            in STYLE_GLASS..STYLE_PLAIN -> style
            else -> STYLE_BLACK
        }

        /** Rounded corners at the chosen radius, straight sides. */
        const val WINDOW_ROUNDED = 0

        /** Continuous (squircle) corners that flow into the sides. */
        const val WINDOW_SQUIRCLE = 1

        /** Soft corners and sides that bow gently outwards. */
        const val WINDOW_OVAL = 2

        /** Fully round ends, like the closed capsule. */
        const val WINDOW_CAPSULE = 3

        /** Painted with the style's own colours. */
        const val COLOR_STYLE = 0

        /** Painted with a colour taken from the artwork. */
        const val COLOR_ALBUM = 1

        /** Painted with [color]. */
        const val COLOR_CUSTOM = 2

        const val SHAPE_CIRCLE = 0
        const val SHAPE_ROUNDED = 1
        const val SHAPE_SQUIRCLE = 2
        const val SHAPE_COOKIE = 3
        const val SHAPE_FLOWER = 4

        /** Centered 6-bar iOS waveform (•|‖|••). */
        const val BAR_ANIM_IOS_WAVE = 0
        /** Classic 3 bottom-aligned equalizer bars. */
        const val BAR_ANIM_CLASSIC_3 = 1
        /** Four pulsing rhythm dots. */
        const val BAR_ANIM_PULSE_DOTS = 2
        /** Rotating segmented audio halo ring. */
        const val BAR_ANIM_ORBIT_RING = 3

        const val DEFAULT_COLOR = 0xFF000000.toInt()

        /** What the app ships with, for a listener who has not saved defaults of their own. */
        val FACTORY = IslandConfig()

        fun fromJson(text: String): IslandConfig? = runCatching {
            val json = JSONObject(text)
            val base = FACTORY
            IslandConfig(
                mode = json.optInt("mode", base.mode),
                layout = json.optInt("layout", base.layout),
                align = json.optInt("align", base.align),
                offsetY = json.optInt("offsetY", base.offsetY),
                offsetX = json.optInt("offsetX", base.offsetX),
                style = normalizeStyle(json.optInt("style", base.style)),
                colorMode = json.optInt("colorMode", base.colorMode),
                color = json.optInt("color", base.color),
                artShape = json.optInt("artShape", base.artShape),
                scale = json.optInt("scale", base.scale),
                textScale = json.optInt("textScale", base.textScale),
                iconScale = json.optInt("iconScale", base.iconScale),
                speed = json.optInt("speed", base.speed),
                capsule = json.optInt("capsule", base.capsule),
                radius = json.optInt("radius", base.radius),
                autoExpand = json.optBoolean("autoExpand", base.autoExpand),
                autoCollapseSec = json.optInt("autoCollapseSec", base.autoCollapseSec).coerceIn(1, 10),
                window = json.optInt("window", base.window).coerceIn(WINDOW_ROUNDED, WINDOW_CAPSULE),
                barAnimStyle = json.optInt("barAnimStyle", base.barAnimStyle).coerceIn(BAR_ANIM_IOS_WAVE, BAR_ANIM_ORBIT_RING),
            )
        }.getOrNull()
    }
}
